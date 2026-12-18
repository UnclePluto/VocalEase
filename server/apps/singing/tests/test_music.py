import io
import math
import struct
import wave

import pytest
from rest_framework.test import APIClient

from apps.analysis.models import AnalysisTask
from apps.analysis.services import run_analysis
from apps.media.services import (
    claim_local_upload, complete_local_asset, create_upload_grant, get_storage_backend,
    publish_local_upload,
)
from apps.patients.selectors import patient_singing_summary
from apps.singing.music import anchor_duration_ms, recorded_seconds
from apps.singing.services import create_session, submit_session
from apps.songs.alignment import verify_track_alignment
from apps.songs.reference_pitch_services import asset_fingerprint, import_reference_pitch

from .test_patient_api import doctor, patient, ready_song  # noqa: F401
from .test_playback_contract import metadata
from .test_submission_idempotency import uploaded_session


def _upload(song_id, content):
    asset, grant = create_upload_grant(
        owner_type="song", owner_id=song_id, media_type="lyrics", mime="text/plain", size=len(content),
    )
    nonce = claim_local_upload(asset=asset)
    backend = get_storage_backend()
    prepared = backend.prepare_authorized_stream(
        object_key=asset.object_key, token=grant.upload_token, stream=io.BytesIO(content),
        mime="text/plain", asset_id=asset.id,
    )
    publish_local_upload(asset_id=asset.id, nonce=nonce, prepared=prepared, backend=backend)
    return complete_local_asset(asset=asset)


def _tone(frequency):
    out = io.BytesIO()
    with wave.open(out, "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(8000)
        wav.writeframes(b"".join(
            struct.pack("<h", int(15000 * math.sin(2 * math.pi * frequency * i / 8000)))
            for i in range(16000)
        ))
    return out.getvalue()


def _attach_media(client, session, audio):
    base = f"/api/v1/patient/singing-sessions/{session.id}/"
    for media, mime, content in (("singing_audio", "audio/wav", audio), ("singing_video", "video/mp4", b"video!")):
        grant = client.post(base + "upload-grants/", {
            "media_type": media, "mime": mime, "size": len(content),
        }, format="json").json()["data"]
        assert client.put(grant["upload_url"], content, content_type=mime).status_code == 204
        result = client.post(base + "confirm-upload/", {"asset_id": grant["asset_id"]}, format="json")
        assert result.status_code == 200


@pytest.mark.django_db
@pytest.mark.parametrize("mode", [
    "tuned", "source", "silent", "unaligned", "decode_error", "stale", "automatic_draft", "clock_mismatch",
])
def test_real_recording_uses_bound_reference_and_independent_music_results(
    patient, doctor, tmp_path, settings, mode,
):
    song = ready_song(tmp_path, settings)
    song.lyrics_asset = _upload(song.id, b"[00:00.00]one\n[00:00.80]two")
    song.save(update_fields=["lyrics_asset"])
    doctor.user.must_change_password = False
    doctor.user.save(update_fields=["must_change_password"])
    origin = {"type": "annotation", "citation": "合成测试音"}
    if mode == "automatic_draft":
        origin["review_status"] = mode
    version = import_reference_pitch(
        actor=doctor.user, song_id=song.id, expected_fingerprint=song.source_receipt_fingerprint,
        document={
            "schema_version": 1, "origin": origin,
            "notes": [
                {"start_ms": 0, "end_ms": 800, "midi_note": 55, "confidence": 1},
                {"start_ms": 800, "end_ms": 1600, "midi_note": 56, "confidence": 1},
            ],
        },
    )
    if mode != "unaligned":
        verify_track_alignment(
            actor=doctor.user, song_id=song.id, source_marker_ms=0, accompaniment_marker_ms=0,
            evidence="测试曲轨起点一致", expected_source_fingerprint=asset_fingerprint(song.source_asset),
            expected_accompaniment_fingerprint=asset_fingerprint(song.accompaniment_asset),
        )
    session = create_session(patient_id=patient.id, song_id=song.id, idempotency_key="create").session
    assert str(session.reference_version_id) == str(version.id)
    song.lyrics_asset = None
    song.save(update_fields=["lyrics_asset"])
    if mode == "stale":
        song.source_asset.sha256 = "f" * 64
        song.source_asset.save(update_fields=["sha256"])

    client = APIClient()
    client.force_authenticate(patient.user)
    content = b"invalid" if mode == "decode_error" else _tone(0 if mode == "silent" else 220)
    _attach_media(client, session, content)
    data = metadata(session)
    data.update(reference_version=str(version.id), schema_version=2)
    data["anchors"][0].update(
        track="source" if mode == "source" else "accompaniment", speed=.8, pitch_semitones=2,
    )
    data["anchors"].append(dict(data["anchors"][0], recording_ms=2100, song_ms=1680, playing=False))
    if mode == "clock_mismatch":
        data["anchors"][-1].update(recording_ms=12000, song_ms=9600)
    submit_session(session_id=session.id, patient_id=patient.id, idempotency_key="sing", playback_metadata=data)
    for task in AnalysisTask.objects.filter(target_id=session.id).order_by("-task_type"):
        run_analysis(task.id)
    result = client.get(f"/api/v1/patient/singing-sessions/{session.id}/").json()["data"]
    assert result["status"] == "completed" and result["duration_seconds"] == 2
    assert result["is_mock"] is True
    assert all("music_feedback" not in row["payload"] for row in result["analysis_results"])
    feedback = result["music_feedback"]
    if mode != "tuned":
        assert feedback is None
        return
    assert feedback["version"] == 1 and feedback["source"] == "recorded_audio"
    assert feedback["duration_ms"] == 2000
    first, second = feedback["phrases"]
    assert first["within_50_cents_percent"] == 100 and abs(first["median_cents"]) <= 2
    assert second["within_50_cents_percent"] == 0 and abs(second["median_cents"] + 100) <= 2
    assert 975 < first["end_ms"] <= second["start_ms"] < 1025
    assert 900 <= second["voiced_ms"] <= 1000


@pytest.mark.django_db
def test_partial_recording_counts_its_own_time_when_verified_media_cannot_be_decoded():
    patient, session = uploaded_session()
    session.playback_source_asset = session.song.source_asset
    session.playback_accompaniment_asset = session.song.source_asset
    session.save()
    data = metadata(session)
    data["anchors"].append(dict(data["anchors"][0], recording_ms=12000, song_ms=12000, playing=False))
    submit_session(session_id=session.id, patient_id=patient.id, idempotency_key="partial", playback_metadata=data)
    for task in AnalysisTask.objects.filter(target_id=session.id).order_by("task_type"):
        run_analysis(task.id)
    session.refresh_from_db()
    assert session.duration_seconds == 12
    assert patient_singing_summary(patient=patient)["total_duration_seconds"] == 12
    data["anchors"][1]["recording_ms"] = 5000000
    session.playback_metadata = data
    assert anchor_duration_ms(session) is None
    assert recorded_seconds(session) == 60
    data["anchors"][1]["recording_ms"] = 40000
    assert anchor_duration_ms(session) is None
    assert recorded_seconds(session, measured_ms=5429) == 5
    data["anchors"] = [
        dict(data["anchors"][0], recording_ms=200 * i, song_ms=100 * i)
        for i in range(100)
    ]
    assert anchor_duration_ms(session) is None
    data["anchors"][-1]["recording_ms"] = -1
    assert recorded_seconds(session) == 60
