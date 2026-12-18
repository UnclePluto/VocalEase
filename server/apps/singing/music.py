"""从已确认的患者录音生成独立音乐反馈。临床模拟数据不参与计算。"""
from bisect import bisect_right
from dataclasses import dataclass
import logging
from statistics import median

from django.conf import settings
from rest_framework.exceptions import ValidationError

from apps.media.contracts import max_size_for
from apps.media.models import MediaAsset
from apps.media.readers import read_verified_asset_bytes
from apps.songs.lyrics import parse_lrc
from apps.songs.models import SongReferencePitch
from apps.songs.reference_pitch import validate_pitch_document
from apps.songs.reference_pitch_audio import SAMPLE_RATE, decode_vocal, extract_pitch_notes
from apps.songs.reference_pitch_services import asset_fingerprint
from apps.songs.services import source_receipt_fingerprint

from .playback import bound_alignment, validate_playback_metadata


logger = logging.getLogger(__name__)
MAX_AUDIO_MS = 20 * 60 * 1000
MAX_PHRASES = 500
HOP_MS = 20


@dataclass(frozen=True)
class RecordingObservation:
    duration_ms: int | None = None
    feedback: dict | None = None


def anchor_duration_ms(session):
    """不信任孤立末锚点。首尾、播放速率和歌曲跨度均须能解释录制时长。"""
    if not session.playback_metadata or not (
        session.playback_source_asset_id and session.playback_accompaniment_asset_id
    ):
        return None
    try:
        anchors = validate_playback_metadata(session.playback_metadata, session=session)["anchors"]
    except ValidationError:
        return None
    if len(anchors) < 2 or anchors[0]["recording_ms"] != 0:
        return None
    end = anchors[-1]["recording_ms"]
    song_ms = session.song_snapshot["duration_seconds"] * 1000
    if not 1 <= end <= min(86_400_000, song_ms * 2 + 10_000):
        return None
    playing_ms = 0
    expected_total = 0
    for left, right in zip(anchors, anchors[1:]):
        elapsed = right["recording_ms"] - left["recording_ms"]
        advance = right["song_ms"] - left["song_ms"]
        if elapsed <= 0 or advance < 0 or right["song_ms"] > song_ms + 3000:
            return None
        expected = elapsed * left.get("speed", 1) if left["playing"] else 0
        if abs(advance - expected) > max(200, elapsed * 0.05):
            return None
        expected_total += expected
        if left["playing"] and advance > 0:
            playing_ms += elapsed
    # 密集锚点不能利用逐段容差累计偏差。
    total = anchors[-1]["song_ms"] - anchors[0]["song_ms"]
    if abs(total - expected_total) > max(250, expected_total * 0.05):
        return None
    return end if playing_ms and end - playing_ms <= min(10_000, end * 0.35) else None


def recorded_seconds(session, measured_ms=None):
    duration = measured_ms or anchor_duration_ms(session)
    if duration:
        return max(1, (duration + 500) // 1000)
    # 无音频测量和可靠锚点的历史会话，沿用原有统计口径。
    return int(session.song_snapshot["duration_seconds"])


def _reference_notes(session):
    reference = SongReferencePitch.objects.select_related("input_asset").get(
        pk=session.reference_version_id, song_id=session.song_id, status="ready",
    )
    document = validate_pitch_document(
        reference.document, duration_ms=session.song_snapshot["duration_seconds"] * 1000,
    )
    asset = reference.input_asset
    if (not asset or asset.deleted_at or asset.status != "ready"
            or asset.owner_type != "song" or asset.owner_id != session.song_id):
        return []
    origin = document["origin"]
    if origin.get("review_status") == "automatic_draft":
        # 调试草稿可以用于前台导唱，未经听审时不生成逐句评价。
        return []
    if origin["type"] == "annotation":
        if (asset.media_type != "song_source" or asset.id != session.playback_source_asset_id
                or source_receipt_fingerprint(asset) != reference.input_fingerprint):
            return []
    elif (asset.media_type != "song_vocal" or asset_fingerprint(asset) != reference.input_fingerprint
          or origin["fingerprint"] != reference.input_fingerprint):
        return []
    return document["notes"]


def _lyric_starts(session, alignment):
    # 会话创建后曲库可能更换歌词，只读取当时绑定的内容。缺失时按乐句间隙划分。
    if not alignment.get("lyrics_asset_id"):
        return []
    asset = MediaAsset.objects.filter(
        pk=alignment["lyrics_asset_id"], owner_type="song", owner_id=session.song_id,
        media_type="lyrics", deleted_at__isnull=True, status="ready",
    ).first()
    if not asset or asset_fingerprint(asset) != alignment.get("lyrics_fingerprint"):
        return []
    lines = parse_lrc(read_verified_asset_bytes(asset=asset, max_bytes=1024 * 1024))
    return sorted({line["time_ms"] for line in lines if line["text"].strip()})


def measure_phrases(frames, notes, anchors, lyric_starts):
    """每 20ms 比较一次，按录音时间输出有充分可比帧的句子。"""
    anchor_times = [a["recording_ms"] for a in anchors]
    note_times = [note["start_ms"] for note in notes]
    phrases = []
    deviations = []
    start = end = 0
    previous_key = None

    def finish():
        if len(deviations) < 8 or len(phrases) >= MAX_PHRASES:
            return
        in_tune = sum(abs(d) <= 50 for d in deviations)
        phrases.append({
            "start_ms": start, "end_ms": end, "voiced_ms": len(deviations) * HOP_MS,
            "within_50_cents_percent": round(100 * in_tune / len(deviations)),
            "median_cents": round(median(deviations)),
        })

    for frame in frames:
        # YIN 窗长 46ms，以分析窗中心定位音高。
        t = frame["start_ms"] + 23
        index = bisect_right(anchor_times, t) - 1
        if index < 0 or index + 1 >= len(anchors):
            continue
        left, right = anchors[index], anchors[index + 1]
        # 原唱可能经外放被麦克风拾入。无声、停播、跳转或低置信区间不参与评价。
        if (not left["playing"] or left["track"] != "accompaniment"
                or left["segment"] != right["segment"] or frame["confidence"] < .85):
            continue
        span = right["recording_ms"] - left["recording_ms"]
        delta = right["song_ms"] - left["song_ms"]
        if delta <= 0 or abs(delta - span * left.get("speed", 1)) > max(150, span * .05):
            continue
        song_ms = left["song_ms"] + (t - left["recording_ms"]) * delta / span
        j = bisect_right(note_times, song_ms) - 1
        if j < 0 or song_ms >= notes[j]["end_ms"] or notes[j]["confidence"] < .8:
            continue
        key = (left["segment"], bisect_right(lyric_starts, song_ms))
        if key != previous_key or t - end > 500 or t - start >= 12000:
            finish()
            deviations.clear()
            start = t - HOP_MS // 2
            previous_key = key
        end = t + HOP_MS // 2
        target = notes[j]["midi_note"] + left.get("pitch_semitones", 0)
        deviations.append((frame["midi_note"] - target) * 100)
    finish()
    return phrases


def _feedback(session, duration_ms, pcm):
    alignment = bound_alignment(session)
    if not alignment or not session.reference_version_id or not session.playback_metadata:
        return None
    for kind in ("source", "accompaniment"):
        asset = getattr(session, f"playback_{kind}_asset")
        if (not asset or asset.deleted_at or asset.status != "ready" or asset.owner_type != "song"
                or asset.owner_id != session.song_id or asset.media_type != f"song_{kind}"
                or asset_fingerprint(asset) != alignment[f"{kind}_fingerprint"]):
            return None
    metadata = validate_playback_metadata(session.playback_metadata, session=session)
    anchors = metadata["anchors"]
    if (len(anchors) < 2 or anchors[0]["recording_ms"] != 0
            or abs(anchors[-1]["recording_ms"] - duration_ms) > 250):
        return None
    notes = _reference_notes(session)
    if not notes:
        return None
    lyrics = _lyric_starts(session, alignment)
    frames = extract_pitch_notes(pcm, sample_rate=SAMPLE_RATE, duration_ms=duration_ms, merge=False)
    phrases = measure_phrases(frames, notes, anchors, lyrics)
    if not phrases:
        return None
    return {"version": 1, "source": "recorded_audio", "duration_ms": duration_ms, "phrases": phrases}


def observe_recording(session, task):
    """由持有有效租约的录音任务在事务外调用。不可用的观测留空。"""
    duration_ms = None
    try:
        asset = task.source_asset
        if (task.target_id != session.id or task.generation != session.analysis_generation
                or asset.owner_type != "patient" or asset.owner_id != session.patient_id
                or asset.patient_owner_id != session.patient_id or asset.media_type != "singing_audio"
                or task.input_snapshot["media"]["receipt_fingerprint"] != source_receipt_fingerprint(asset)
                or (asset.backend == "qiniu" and not settings.QINIU_DOMAIN)):
            return RecordingObservation()
        content = read_verified_asset_bytes(
            asset=asset, max_bytes=max_size_for("singing_audio"), label="患者录音",
        )
        # 比上限额外解码一秒，防止把截断值误认为成片的真实时长。
        pcm = decode_vocal(content, duration_ms=MAX_AUDIO_MS + 1000)
        del content
        measured = round(len(pcm) * 1000 / SAMPLE_RATE)
        if not 0 < measured <= MAX_AUDIO_MS:
            return RecordingObservation()
        duration_ms = measured
        feedback = _feedback(session, duration_ms, pcm)
        return RecordingObservation(duration_ms, feedback)
    except Exception as exc:
        # 不记录私有地址、音频内容或底层异常文本。音乐观测缺失不阻断既有任务。
        logger.warning("recording_observation_unavailable task_id=%s error=%s", task.id, type(exc).__name__)
        return RecordingObservation(duration_ms)
