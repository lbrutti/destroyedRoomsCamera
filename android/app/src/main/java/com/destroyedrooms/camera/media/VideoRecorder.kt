package com.destroyedrooms.camera.media

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer

/**
 * Hardware H.264 encoder fed directly by OpenGL through an input [Surface] (no pixel copies
 * on the CPU), plus an AAC encoder fed by [AudioRecord], muxed into an MP4.
 *
 * Threading: video methods ([drainVideo], [finishVideo], [nextVideoPtsNs]) are called on the
 * GL thread; audio runs on its own thread. The muxer is guarded by this object's monitor.
 *
 * @param onFinished called on the main thread with the finished file, or null if nothing was
 * recorded.
 */
class VideoRecorder(
    private val outputFile: File,
    requestedSize: Size,
    withAudio: Boolean,
    private val onFinished: (File?) -> Unit,
) {
    val size: Size = chooseEncoderSize(requestedSize)
    val inputSurface: Surface

    private val videoCodec: MediaCodec
    private val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val startNs = System.nanoTime()
    private var lastVideoPtsNs = -1L
    private val videoInfo = MediaCodec.BufferInfo()
    private val videoTrack = TrackRef()

    private val audioRecord: AudioRecord? = if (withAudio) createAudioRecord() else null
    private var audioThread: Thread? = null
    @Volatile private var audioStopRequested = false

    private val expectedTracks = if (audioRecord != null) 2 else 1
    private var tracksAdded = 0
    private var tracksFinished = 0
    private var muxerStarted = false
    private val pendingSamples = ArrayList<PendingSample>()

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (size.width * size.height * FRAME_RATE * 0.15f).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            videoCodec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = videoCodec.createInputSurface()
            videoCodec.start()
        } catch (e: Exception) {
            videoCodec.release()
            audioRecord?.release()
            muxer.release()
            outputFile.delete()
            throw e
        }
        audioRecord?.let { record -> audioThread = Thread({ audioLoop(record) }, "AudioEncoder").apply { start() } }
    }

    /** Presentation time for the next frame, in the same clock as the audio track. */
    fun nextVideoPtsNs(): Long {
        var pts = System.nanoTime() - startNs
        if (pts <= lastVideoPtsNs) pts = lastVideoPtsNs + 1_000
        lastVideoPtsNs = pts
        return pts
    }

    /** Moves encoded frames to the muxer without blocking. GL thread. */
    fun drainVideo() {
        drain(videoCodec, videoInfo, endOfStream = false, videoTrack)
    }

    /** Ends the video stream after the last frame was rendered. GL thread. */
    fun finishVideo() {
        try {
            videoCodec.signalEndOfInputStream()
            drain(videoCodec, videoInfo, endOfStream = true, videoTrack)
        } catch (e: Exception) {
            Log.e(TAG, "Video encoder failed to finish", e)
        } finally {
            videoCodec.stop()
            videoCodec.release()
            inputSurface.release()
            audioStopRequested = true
            trackFinished()
        }
    }

    // ---- audio ----------------------------------------------------------------------------

    @SuppressLint("MissingPermission") // Only constructed with audio once RECORD_AUDIO is granted.
    private fun createAudioRecord(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return null
        return try {
            AudioRecord(
                MediaRecorder.AudioSource.CAMCORDER,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, 8192) * 2,
            ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (e: Exception) {
            Log.w(TAG, "Audio unavailable, recording without sound", e)
            null
        }
    }

    private fun audioLoop(record: AudioRecord) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val info = MediaCodec.BufferInfo()
        val audioTrack = TrackRef()
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            record.startRecording()
            val audioStartNs = System.nanoTime() - startNs
            var samplesRead = 0L
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        buffer.clear()
                        val read = record.read(buffer, buffer.remaining()).coerceAtLeast(0)
                        val ptsUs = (audioStartNs + samplesRead * 1_000_000_000L / SAMPLE_RATE) / 1_000
                        samplesRead += read / 2
                        inputDone = audioStopRequested
                        val flags = if (inputDone) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                        codec.queueInputBuffer(index, 0, read, ptsUs, flags)
                    }
                }
                if (drain(codec, info, endOfStream = inputDone, audioTrack)) break
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio encoder failed", e)
        } finally {
            runCatching { record.stop() }
            record.release()
            runCatching { codec.stop() }
            codec.release()
            trackFinished()
        }
    }

    // ---- shared encoder/muxer plumbing ----------------------------------------------------

    /** @return true once the end-of-stream buffer has been seen. */
    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, endOfStream: Boolean, track: TrackRef): Boolean {
        var idleTries = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++idleTries > 200) return false
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track.index = addTrack(codec.outputFormat)
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0) writeSample(track.index, buffer, info)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
        }
    }

    @Synchronized
    private fun addTrack(format: MediaFormat): Int {
        val track = muxer.addTrack(format)
        tracksAdded++
        if (tracksAdded == expectedTracks) {
            muxer.start()
            muxerStarted = true
            pendingSamples.forEach { muxer.writeSampleData(it.track, it.data, it.info) }
            pendingSamples.clear()
        }
        return track
    }

    @Synchronized
    private fun writeSample(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (track < 0) return
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        if (muxerStarted) {
            muxer.writeSampleData(track, buffer, info)
        } else {
            // The other encoder has not produced its format yet: keep the sample (the first
            // video sample is the key frame, so it must not be dropped).
            val copy = ByteBuffer.allocateDirect(info.size).put(buffer).apply { flip() }
            val copyInfo = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
            pendingSamples += PendingSample(track, copy, copyInfo)
        }
    }

    @Synchronized
    private fun trackFinished() {
        tracksFinished++
        if (tracksFinished < expectedTracks) return
        var result: File? = null
        try {
            if (muxerStarted) {
                muxer.stop()
                result = outputFile
            }
        } catch (e: Exception) {
            Log.e(TAG, "Muxer failed to finalize", e)
        } finally {
            muxer.release()
        }
        if (result == null) outputFile.delete()
        Handler(Looper.getMainLooper()).post { onFinished(result) }
    }

    private class TrackRef { var index = -1 }

    private class PendingSample(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    companion object {
        private const val TAG = "VideoRecorder"
        private const val FRAME_RATE = 30
        private const val SAMPLE_RATE = 44_100

        /** Largest even size with the requested aspect ratio the AVC encoder accepts. */
        private fun chooseEncoderSize(requested: Size): Size {
            val capabilities = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .mapNotNull { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
            var scale = 1f
            while (scale > 0.2f) {
                val w = ((requested.width * scale).toInt() / 2) * 2
                val h = ((requested.height * scale).toInt() / 2) * 2
                if (w > 0 && h > 0 && capabilities.any { it.isSizeSupported(w, h) }) return Size(w, h)
                scale -= 0.1f
            }
            return Size(720, 1280)
        }
    }
}
