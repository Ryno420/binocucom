package com.parzival.binocucom.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import com.parzival.binocucom.outbox.DropFiles
import java.io.File

interface AudioRecorder {
    /**
     * Starts recording, stopping by itself near [maxBytes] or after 30 minutes ([onLimit] is then
     * called; the caller still calls [stop]). @return false if the microphone couldn't be started.
     */
    fun start(maxBytes: Long, onLimit: () -> Unit): Boolean

    /** @return the finished .m4a in staging, or null if there's nothing worth keeping. */
    fun stop(): File?
}

/** AAC in an .m4a container, mono: small, and what the PC's transcriber expects. */
class VoiceRecorder(private val context: Context, private val files: DropFiles) : AudioRecorder {
    private var recorder: MediaRecorder? = null
    private var target: File? = null
    private var hitLimit = false

    override fun start(maxBytes: Long, onLimit: () -> Unit): Boolean {
        if (recorder != null) return false
        var file: File? = null
        var created: MediaRecorder? = null
        return try {
            file = files.newStagingFile()
            @Suppress("DEPRECATION")
            created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
            created.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioChannels(1)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(64_000)
                setMaxDuration(MAX_MILLIS)
                setMaxFileSize(maxBytes)
                setOutputFile(file.absolutePath)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                    ) {
                        hitLimit = true
                        onLimit()
                    }
                }
                prepare()
                start()
            }
            hitLimit = false
            recorder = created
            target = file
            true
        } catch (_: Exception) {
            created?.release()
            file?.delete()
            false
        }
    }

    override fun stop(): File? {
        val active = recorder ?: return null
        val file = target
        recorder = null
        target = null
        // stop() throws when nothing was captured. After a limit the recorder has already stopped
        // itself and the file is complete, so an error then doesn't mean the audio is bad.
        val ok = try {
            active.stop()
            true
        } catch (_: RuntimeException) {
            hitLimit
        } finally {
            active.release()
        }
        if (ok && file != null && file.length() > 0) return file
        file?.delete()
        return null
    }

    private companion object {
        const val MAX_MILLIS = 30 * 60 * 1000
    }
}
