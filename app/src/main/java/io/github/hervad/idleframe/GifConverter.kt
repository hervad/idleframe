package io.github.hervad.idleframe

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Converts a GIF into an H.264 video file, once, when the user chooses it.
 *
 * The wallpaper then plays the result like any other clip, with the phone's
 * hardware video decoder, and no GIF data is ever parsed in the long-running
 * wallpaper service.
 *
 * Frames come from the app's own [GifDecoder], which gives each frame's real
 * delay; they go to the encoder as YUV images with that delay as their
 * timestamp. No OpenGL is involved. Transparent pixels become black.
 *
 * [convert] blocks for as long as the conversion takes: call it off the main
 * thread.
 */
internal object GifConverter {

    class Converted(val info: ClipInfo, val repeats: Int)

    private const val TAG = "GifConverter"
    private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    /** Largest GIF canvas that is converted, in pixels (2,000 by 2,000). */
    const val MAX_CANVAS_PIXELS = 4_000_000

    /** A conversion that takes longer than this is given up. */
    private const val TIME_LIMIT_MS = 120_000L

    /** How long to wait for the encoder at each step, in microseconds. */
    private const val STEP_TIMEOUT_US = 10_000L

    /**
     * Writes the converted animation to [out].
     *
     * The phone's default H.264 encoder is tried first, then Android's software
     * encoder, because hardware encoders differ in which sizes they take.
     *
     * @throws GifFormatException if the data is not a usable GIF or exceeds the decoder's limits
     * @throws Exception if no encoder could convert it, or the time limit passed
     */
    fun convert(gifBytes: ByteArray, out: File): Converted {
        val deadline = SystemClock.elapsedRealtime() + TIME_LIMIT_MS
        var firstFailure: Exception? = null
        for (encoderName in listOf(null, softwareEncoderName()).distinct()) {
            try {
                out.delete()
                return convertWith(encoderName, gifBytes, out, deadline)
            } catch (e: GifFormatException) {
                throw e // the file is the problem; another encoder will not help
            } catch (e: Exception) {
                Log.w(TAG, "Encoder ${encoderName ?: "default"} failed: ${e.javaClass.simpleName}")
                if (firstFailure == null) firstFailure = e
            }
        }
        throw firstFailure ?: IllegalStateException("No H.264 encoder")
    }

    /** The name of Android's software H.264 encoder, or null if the phone has none. */
    private fun softwareEncoderName(): String? =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            it.isEncoder && it.isSoftwareOnly && it.supportedTypes.any { type -> type.equals(MIME, ignoreCase = true) }
        }?.name

    private fun convertWith(encoderName: String?, gifBytes: ByteArray, out: File, deadline: Long): Converted {
        val gif = GifDecoder.parse(gifBytes, maxPixels = MAX_CANVAS_PIXELS)
        // A still picture is not an animation: as a video it would be the same frame over and over.
        if (gif.frameCount < 2) throw GifFormatException("GIF has a single frame")

        val codec = if (encoderName != null) MediaCodec.createByCodecName(encoderName)
        else MediaCodec.createEncoderByType(MIME)
        var muxer: MediaMuxer? = null
        var muxing = false
        try {
            val caps = codec.codecInfo.getCapabilitiesForType(MIME).videoCapabilities
                ?: throw IllegalStateException("not a video encoder")

            // Encoders need aligned dimensions and have a smallest size. A tiny GIF is scaled up
            // by a whole factor, which keeps pixel edges sharp; then the picture is padded with
            // black to the alignment.
            var scale = 1
            while (gif.width * scale < caps.supportedWidths.lower || gif.height * scale < caps.supportedHeights.lower) {
                scale++
            }
            val width = roundUp(gif.width * scale, maxOf(2, caps.widthAlignment))
            val height = roundUp(gif.height * scale, maxOf(2, caps.heightAlignment))
            require(caps.isSizeSupported(width, height)) { "size not supported" }

            val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                // Generous, so that the sharp edges and flat colours typical of GIFs stay clean.
                setInteger(MediaFormat.KEY_BIT_RATE, (width.toLong() * height * 8).coerceIn(1_000_000L, 12_000_000L).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                // What fillYuv() writes: BT.601, limited range.
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            val sample = MediaCodec.BufferInfo()
            var timeUs = 0L
            var framesIn = 0
            var inputDone = false
            var outputDone = false
            // Both are known once the animation has been written once.
            var passUs = 0L
            var repeats = 1
            var longestDelayMs = 0

            while (!outputDone) {
                if (SystemClock.elapsedRealtime() > deadline) throw IllegalStateException("time limit")

                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(STEP_TIMEOUT_US)
                    if (inIndex >= 0) {
                        if (framesIn < gif.frameCount * repeats) {
                            if (framesIn % gif.frameCount == 0) gif.rewind()
                            val delayMs = gif.advance()
                            val image = codec.getInputImage(inIndex) ?: throw IllegalStateException("no input image")
                            fillYuv(image, gif.pixels, gif.width, gif.height, scale)
                            codec.queueInputBuffer(inIndex, 0, width * height * 3 / 2, timeUs, 0)
                            timeUs += delayMs * 1000L
                            longestDelayMs = maxOf(longestDelayMs, delayMs)
                            framesIn++
                            if (framesIn == gif.frameCount) {
                                passUs = timeUs
                                repeats = ClipRules.repeats(passUs / 1000)
                            }
                        } else {
                            // The end marker carries the end time of the last frame, so the file
                            // gives the last frame its real length.
                            codec.queueInputBuffer(inIndex, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(sample, STEP_TIMEOUT_US)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxing = true
                } else if (outIndex >= 0) {
                    val buffer = codec.getOutputBuffer(outIndex) ?: throw IllegalStateException("no output buffer")
                    val isConfig = sample.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val isEnd = sample.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (!isConfig && muxing) {
                        if (isEnd) {
                            sample.size = 0
                            sample.presentationTimeUs = timeUs
                        }
                        muxer.writeSampleData(track, buffer, sample)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (isEnd) outputDone = true
                }
            }
            muxer.stop()
            muxing = false

            val info = ClipInfo(
                mime = MIME,
                width = width,
                height = height,
                durationMs = passUs / 1000,
                framesPerSecond = if (passUs > 0) gif.frameCount * 1_000_000.0 / passUs else 0.0,
                tenBit = false,
                longestFrameMs = longestDelayMs.toLong()
            )
            return Converted(info, repeats)
        } finally {
            try {
                codec.stop()
            } catch (e: Exception) {
                // An encoder that never started, or failed, cannot be stopped.
            }
            codec.release()
            try {
                if (muxing) muxer?.stop()
            } catch (e: Exception) {
                // An unfinished file cannot be closed properly; it is discarded anyway.
            }
            try {
                muxer?.release()
            } catch (e: Exception) {
                // Nothing more to give back.
            }
        }
    }

    private fun roundUp(value: Int, align: Int) = (value + align - 1) / align * align

    /**
     * Writes one ARGB frame into the encoder's YUV 4:2:0 image (BT.601, limited range).
     * Transparent pixels and the padding become black.
     */
    private fun fillYuv(image: Image, argb: IntArray, gifWidth: Int, gifHeight: Int, scale: Int) {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val yRow = ByteArray(width)
        for (y in 0 until height) {
            val sourceY = y / scale
            for (x in 0 until width) {
                val sourceX = x / scale
                val colour = if (sourceY < gifHeight && sourceX < gifWidth) argb[sourceY * gifWidth + sourceX] else 0
                val opaque = (colour ushr 24) >= 128
                val r = if (opaque) (colour shr 16) and 0xFF else 0
                val g = if (opaque) (colour shr 8) and 0xFF else 0
                val b = if (opaque) colour and 0xFF else 0
                yRow[x] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
                if (y and 1 == 0 && x and 1 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    uBuffer.put((y / 2) * uPlane.rowStride + (x / 2) * uPlane.pixelStride, u.toByte())
                    vBuffer.put((y / 2) * vPlane.rowStride + (x / 2) * vPlane.pixelStride, v.toByte())
                }
            }
            if (yPlane.pixelStride == 1) {
                yBuffer.position(y * yPlane.rowStride)
                yBuffer.put(yRow, 0, width)
            } else {
                for (x in 0 until width) yBuffer.put(y * yPlane.rowStride + x * yPlane.pixelStride, yRow[x])
            }
        }
    }
}
