package com.example.data.storage

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.example.data.security.LogSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

/**
 * On-device native remuxer using Android MediaExtractor + MediaMuxer.
 * Handles compatible MP4/M4A video+audio muxing and audio-only track extraction
 * without bundling retired third-party binaries. Exotic codecs (VP9/Opus/MKV)
 * route through FFmpeg inside the Chaquopy CI build.
 */
class MediaMuxerProcessor {

    suspend fun muxVideoAndAudio(
        videoFile: File,
        audioFile: File,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val videoExtractor = MediaExtractor()
            val audioExtractor = MediaExtractor()
            var muxer: MediaMuxer? = null

            try {
                videoExtractor.setDataSource(videoFile.absolutePath)
                audioExtractor.setDataSource(audioFile.absolutePath)

                val vTrackIdx = findTrack(videoExtractor, "video/")
                val aTrackIdx = findTrack(audioExtractor, "audio/")
                require(vTrackIdx >= 0) { "No video track found in stream." }
                require(aTrackIdx >= 0) { "No audio track found in stream." }

                val vFormat = videoExtractor.getTrackFormat(vTrackIdx)
                val aFormat = audioExtractor.getTrackFormat(aTrackIdx)
                val vMime = vFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                val aMime = aFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                require(vMime in SUPPORTED_VIDEO_MIMES) {
                    "Unsupported video codec for MP4 muxing: $vMime"
                }
                require(aMime in SUPPORTED_AUDIO_MIMES) {
                    "Unsupported audio codec for MP4 muxing: $aMime"
                }

                outputFile.parentFile?.mkdirs()
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outVideoTrack = muxer.addTrack(vFormat)
                val outAudioTrack = muxer.addTrack(aFormat)
                muxer.start()

                val vMax = runCatching { vFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
                val aMax = runCatching { aFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
                copySamples(videoExtractor, vTrackIdx, muxer, outVideoTrack, maxOf(DEFAULT_BUFFER_BYTES, vMax))
                copySamples(audioExtractor, aTrackIdx, muxer, outAudioTrack, maxOf(DEFAULT_BUFFER_BYTES, aMax))

                muxer.stop()
                LogSanitizer.record("I", "Muxer", "Muxed video+audio via MediaMuxer -> ${outputFile.name}")
                outputFile
            } finally {
                runCatching { muxer?.release() }
                runCatching { videoExtractor.release() }
                runCatching { audioExtractor.release() }
            }
        }
    }

    suspend fun extractAudioTrack(
        inputVideoFile: File,
        outputAudioFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val extractor = MediaExtractor()
            var muxer: MediaMuxer? = null
            try {
                extractor.setDataSource(inputVideoFile.absolutePath)
                val aTrackIdx = findTrack(extractor, "audio/")
                require(aTrackIdx >= 0) { "No compatible audio track found." }

                val aFormat = extractor.getTrackFormat(aTrackIdx)
                outputAudioFile.parentFile?.mkdirs()
                muxer = MediaMuxer(outputAudioFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outTrack = muxer.addTrack(aFormat)
                muxer.start()

                val aMax = runCatching { aFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }.getOrDefault(0)
                copySamples(extractor, aTrackIdx, muxer, outTrack, maxOf(DEFAULT_BUFFER_BYTES, aMax))
                muxer.stop()
                LogSanitizer.record("I", "Muxer", "Extracted audio track -> ${outputAudioFile.name}")
                outputAudioFile
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor.release() }
            }
        }
    }

    private fun findTrack(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun copySamples(
        extractor: MediaExtractor,
        sourceTrack: Int,
        muxer: MediaMuxer,
        destTrack: Int,
        bufferBytes: Int
    ) {
        extractor.selectTrack(sourceTrack)
        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val buffer = ByteBuffer.allocate(bufferBytes.coerceIn(DEFAULT_BUFFER_BYTES, MAX_BUFFER_BYTES))
        val info = MediaCodec.BufferInfo()
        var lastPtsUs = -1L
        while (true) {
            buffer.clear()
            info.offset = 0
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.size = size
            val rawPts = extractor.sampleTime.coerceAtLeast(0L)
            info.presentationTimeUs = if (rawPts <= lastPtsUs) lastPtsUs + 1L else rawPts
            lastPtsUs = info.presentationTimeUs
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(destTrack, buffer, info)
            extractor.advance()
        }
        extractor.unselectTrack(sourceTrack)
    }

    companion object {
        private const val DEFAULT_BUFFER_BYTES = 4 * 1024 * 1024
        private const val MAX_BUFFER_BYTES = 8 * 1024 * 1024
        private val SUPPORTED_VIDEO_MIMES = setOf("video/avc", "video/hevc", "video/mp4v-es", "video/3gpp")
        private val SUPPORTED_AUDIO_MIMES = setOf("audio/mp4a-latm", "audio/3gpp", "audio/amr-wb")
    }
}
