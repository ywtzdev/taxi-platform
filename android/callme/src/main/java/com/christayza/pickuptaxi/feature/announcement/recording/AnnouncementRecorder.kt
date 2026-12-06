package com.christayza.pickuptaxi.feature.announcement.recording

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

data class RecordedAnnouncementAudio(val file: File, val durationMs: Long)

/** CALLMETAXI_ANNOUNCEMENT_UNLIMITED_RECORDER_V1 — no app duration cap. */
class AnnouncementRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var recordingLease: Long? = null
    private var output: File? = null
    private var startedAt = 0L

    @Suppress("DEPRECATION")
    fun start(): Result<Unit> {
        if (!com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.acquireExclusive(context) {
                cancel()
            }) {
            return Result.failure(IllegalStateException("Recording unavailable: " +
                com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.lastFailureReason()))
        }
        recordingLease = com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.currentLeaseId()
        if (recordingLease == null) {
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release()
            return Result.failure(IllegalStateException("Recording lease unavailable"))
        }
        val result = runCatching {
        check(recorder == null) { "Already recording" }
        val file = File.createTempFile("callme_announcement_", ".m4a", context.cacheDir)
        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        recorder = mediaRecorder // Failure during configuration/prepare must release this exact microphone.
        output = file
        mediaRecorder.setOnErrorListener { failed, _, _ -> if (recorder === failed) cancel() }
        mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mediaRecorder.setAudioChannels(1)
        mediaRecorder.setAudioEncodingBitRate(64_000)
        mediaRecorder.setAudioSamplingRate(44_100)
        mediaRecorder.setOutputFile(file.absolutePath)
        mediaRecorder.prepare()
        mediaRecorder.start()
        output = file
        recorder = mediaRecorder
        startedAt = System.currentTimeMillis()
    
        }
        if (result.isFailure) {
            val active = recorder
            recorder = null
            runCatching { active?.release() }
            output?.let { runCatching { it.delete() } }
            output = null
            startedAt = 0L
            val failedLease = recordingLease
            recordingLease = null
            com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(failedLease)
        }
        return result
    }

    fun stop(): Result<RecordedAnnouncementAudio> {
        val result = runCatching {
        val active = checkNotNull(recorder) { "Not recording" }
        val file = checkNotNull(output)
        val duration = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
        try { active.stop() } finally { runCatching { active.release() }; recorder = null; output = null; startedAt = 0L }
        check(file.exists() && file.length() > 0L) { "Empty recording" }
        RecordedAnnouncementAudio(file, duration)
    
        }
        val lease = recordingLease
        recordingLease = null
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
        return result
    }

    fun cancel() {
        val active = recorder
        recorder = null
        runCatching { active?.stop() }
        runCatching { active?.release() }
        output?.delete()
        output = null
        startedAt = 0L
            val lease = recordingLease
        recordingLease = null
        com.christayza.pickuptaxi.utils.CallMeRecordingAudioFocus.release(lease)
}
}
