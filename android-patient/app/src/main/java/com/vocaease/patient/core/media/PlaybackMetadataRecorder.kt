package com.vocaease.patient.core.media

/** 仅记录播放时钟与状态；不保存 URL 或音高帧。 */
class PlaybackMetadataRecorder(private var sampleRate:Int,private val sourceAssetId:String,private val accompanimentAssetId:String,private val referenceVersion:String?) {
    private val anchors=mutableListOf<PlaybackAnchor>();private val changes=mutableListOf<ModeChange>();private var segment=0
    private var cachedSnapshot: PlaybackMetadata? = null
    @Synchronized fun record(recordingMs:Long,songMs:Long,track:SongPlaybackMode,playing:Boolean,tuning:PlaybackTuning=PlaybackTuning()) {
        cachedSnapshot = null
        val previous=anchors.lastOrNull()
        if(previous!=null && recordingMs<previous.recordingMs) return
        // 同一毫秒（例如暂停期间）的多次调整保留最终有效参数，不丢掉更新。
        if(previous!=null && recordingMs==previous.recordingMs) {
            anchors[anchors.lastIndex]=previous.copy(songMs=songMs.coerceAtLeast(0),track=track,playing=playing,
                pitchSemitones=tuning.semitones,speed=tuning.speed)
            return
        }
        if(previous!=null && (songMs<previous.songMs || previous.pitchSemitones!=tuning.semitones || previous.speed!=tuning.speed)) segment++
        if(previous!=null && previous.track!=track) { check(changes.size<1000);changes+=ModeChange(recordingMs,track) }
        check(anchors.size<10000)
        anchors+=PlaybackAnchor(recordingMs.coerceAtLeast(0),songMs.coerceAtLeast(0),track,playing,segment,tuning.semitones,tuning.speed)
    }
    @Synchronized fun snapshot(): PlaybackMetadata = cachedSnapshot ?: PlaybackMetadata(
        schemaVersion = if (anchors.any { it.pitchSemitones != 0 || it.speed != 1f }) 2 else 1,
        sampleRate = sampleRate,
        sourceAssetId = sourceAssetId,
        accompanimentAssetId = accompanimentAssetId,
        referenceVersion = referenceVersion,
        anchors = anchors.toList(),
        modeChanges = changes.toList(),
    ).also { cachedSnapshot = it }
    @Synchronized fun finish(durationMs:Long,actualSampleRate:Int,effectiveStartOffsetMs:Long=0):PlaybackMetadata {
        cachedSnapshot = null
        sampleRate=actualSampleRate
        require(durationMs>=0 && effectiveStartOffsetMs>=0 && anchors.isNotEmpty())
        val end=effectiveStartOffsetMs+durationMs
        fun boundary(ms:Long):PlaybackAnchor {
            val index=anchors.indexOfLast { it.recordingMs<=ms }.coerceAtLeast(0)
            val prior=anchors[index];val next=anchors.getOrNull(index+1)
            if(prior.recordingMs==ms) return prior
            val rate=if(!prior.playing) 0.0 else if(next!=null && next.segment==prior.segment)
                (next.songMs-prior.songMs).toDouble()/(next.recordingMs-prior.recordingMs) else prior.speed.toDouble()
            return prior.copy(recordingMs=ms,songMs=(prior.songMs+(ms-prior.recordingMs)*rate).toLong().coerceAtLeast(0))
        }
        // 边界也属于有效时间轴，不能因最后一个停止锚点晚于成片几毫秒而丢掉整段尾音。
        val clipped=(listOf(boundary(effectiveStartOffsetMs))+anchors.filter { it.recordingMs>effectiveStartOffsetMs && it.recordingMs<end }+listOf(boundary(end)))
            .distinctBy { it.recordingMs }.map { it.copy(recordingMs=it.recordingMs-effectiveStartOffsetMs) }
        return snapshot().copy(anchors=clipped,modeChanges=changes.filter { it.recordingMs in effectiveStartOffsetMs..end }.map { it.copy(recordingMs=it.recordingMs-effectiveStartOffsetMs) })
    }
}
