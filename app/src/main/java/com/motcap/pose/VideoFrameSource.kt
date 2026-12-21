package com.motcap.pose

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File

/** Video facts needed before decoding. */
class VideoInfo(val width: Int, val height: Int, val rotationDegrees: Int, val durationS: Double)

/**
 * Decodes every frame of a video with MediaCodec (hardware decoder, ByteBuffer output) and
 * hands the ones [want] accepts to [onFrame] as YUV planes. Frames are delivered in
 * presentation order with their time in seconds.
 */
class VideoFrameSource(private val file: File) {
    fun info(): VideoInfo {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            fun int(k: Int) = r.extractMetadata(k)?.toIntOrNull() ?: 0
            return VideoInfo(
                width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                rotationDegrees = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION),
                durationS = int(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0,
            )
        } finally {
            r.release()
        }
    }

    /** @return number of frames decoded. */
    fun decode(want: (tSeconds: Double) -> Boolean, onFrame: (tSeconds: Double, planes: YuvPlanes) -> Unit): Int {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { extractor.release(); throw IllegalArgumentException("no video track in ${file.name}") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(mime)
        var decoded = 0
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (info.size > 0) {
                        decoded++
                        val t = info.presentationTimeUs / 1e6
                        if (want(t)) {
                            codec.getOutputImage(outIdx)?.use { img ->
                                val (y, u, v) = img.planes
                                onFrame(t, YuvPlanes(img.width, img.height, y.buffer, u.buffer, v.buffer,
                                    y.rowStride, u.rowStride, u.pixelStride))
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
        return decoded
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}
