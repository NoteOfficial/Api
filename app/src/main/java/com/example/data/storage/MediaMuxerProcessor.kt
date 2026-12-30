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

                outputFile.parentFile?.mkdirs()
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outVideoTrack = muxer.addTrack(vFormat)
                val outAudioTrack = muxer.addTrack(aFormat)
                muxer.start()

                copySamples(videoExtractor, vTrackIdx, muxer, outVideoTrack)
                copySamples(audioExtractor, aTrackIdx, muxer, outAudioTrack)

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

                copySamples(extractor, aTrackIdx, muxer, outTrack)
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
        destTrack: Int
    ) {
        extractor.selectTrack(sourceTrack)
        extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val buffer = ByteBuffer.allocate(1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            info.offset = 0
            info.size = extractor.readSampleData(buffer, 0)
            if (info.size < 0) break
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(destTrack, buffer, info)
            extractor.advance()
        }
        extractor.unselectTrack(sourceTrack)
    }
}
