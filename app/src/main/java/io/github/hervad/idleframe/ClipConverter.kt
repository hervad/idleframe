package io.github.hervad.idleframe

import android.content.Context
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Stores a video upright that is stored turned, once, when the user chooses it.
 *
 * Phone cameras store a portrait recording as landscape pictures plus a flag
 * that says "turn this for showing". The wallpaper's direct output does not
 * turn the picture, it only stretches it to the upright shape, so such a clip
 * would look distorted. Here every frame is decoded, turned in memory by
 * [PlaneTurn] and encoded again as H.264 with the same timing. The result has
 * no flag and plays like any other clip. No OpenGL is involved.
 *
 * This is the one place where a video is re-encoded, with a slight loss of
 * quality. Sound is left out. Only 8-bit video is handled.
 *
 * [turnUpright] blocks for as long as the work takes: call it off the main thread.
 */
internal object ClipRotator {

    private const val TAG = "ClipRotator"
    private const val OUT_MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    /** Turning a clip that takes longer than this is given up. */
    private const val TIME_LIMIT_MS = 180_000L

    /** How long to wait for a decoder or encoder at each step, in microseconds. */
    private const val STEP_TIMEOUT_US = 10_000L

    private const val MIN_BIT_RATE = 2_000_000L
    private const val MAX_BIT_RATE = 16_000_000L

    /**
     * Writes the video track of [uri], turned upright, to [out].
     *
     * The phone's default H.264 encoder is tried first, then Android's software
     * encoder, because hardware encoders differ in which sizes they take.
     *
     * @throws Exception if the clip could not be turned: no decoder or encoder for it,
     *   a kind of picture this code does not handle, or the time limit passed
     */
    fun turnUpright(context: Context, uri: Uri, out: File) {
        val deadline = SystemClock.elapsedRealtime() + TIME_LIMIT_MS
        var firstFailure: Exception? = null
        for (encoderName in listOf(null, GifConverter.softwareEncoderName()).distinct()) {
            try {
                out.delete()
                turnWith(encoderName, context, uri, out, deadline)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Encoder ${encoderName ?: "default"} failed: ${e.javaClass.simpleName}")
                if (firstFailure == null) firstFailure = e
            }
        }
        throw firstFailure ?: IllegalStateException("No H.264 encoder")
    }

    private fun turnWith(encoderName: String?, context: Context, uri: Uri, out: File, deadline: Long) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxing = false
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("no video track")
            val source = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val degrees = ((source.intOr(MediaFormat.KEY_ROTATION, 0) % 360) + 360) % 360
            val frameRate = source.intOr(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(1, 120)

            // Without an output surface the decoder hands out each frame as three planes.
            source.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val theDecoder = MediaCodec.createDecoderByType(source.getString(MediaFormat.KEY_MIME) ?: "")
            decoder = theDecoder
            theDecoder.configure(source, null, null, 0)
            theDecoder.start()

            val theEncoder = if (encoderName != null) MediaCodec.createByCodecName(encoderName)
            else MediaCodec.createEncoderByType(OUT_MIME)
            encoder = theEncoder
            val caps = theEncoder.codecInfo.getCapabilitiesForType(OUT_MIME).videoCapabilities
                ?: throw IllegalStateException("not a video encoder")

            val theMuxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = theMuxer
            var outTrack = -1
            val sample = MediaCodec.BufferInfo()

            // Set up from the first decoded frame, which tells the picture's real size.
            var frame: TurnedFrame? = null
            // A decoded frame that waits for room in the encoder, and its time.
            var waiting = -1
            var waitingUs = 0L
            var frames = 0
            var firstUs = 0L
            var lastUs = 0L
            var sourceDone = false
            var decoderDone = false
            var encoderToldEnd = false
            var outputDone = false

            while (!outputDone) {
                if (SystemClock.elapsedRealtime() > deadline) throw IllegalStateException("time limit")

                // File to decoder.
                if (!sourceDone) {
                    val index = theDecoder.dequeueInputBuffer(STEP_TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = theDecoder.getInputBuffer(index) ?: throw IllegalStateException("no input buffer")
                        val read = extractor.readSampleData(buffer, 0)
                        if (read < 0) {
                            theDecoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sourceDone = true
                        } else {
                            theDecoder.queueInputBuffer(index, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                // One decoded frame at a time.
                if (waiting < 0 && !decoderDone) {
                    val index = theDecoder.dequeueOutputBuffer(sample, STEP_TIMEOUT_US)
                    if (index >= 0) {
                        if (sample.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                        if (sample.size > 0) {
                            waiting = index
                            waitingUs = sample.presentationTimeUs
                        } else {
                            theDecoder.releaseOutputBuffer(index, false)
                        }
                    }
                }

                // Decoded frame, turned, to the encoder.
                if (waiting >= 0) {
                    val image = theDecoder.getOutputImage(waiting) ?: throw IllegalStateException("no output image")
                    val turned = frame ?: TurnedFrame(image, degrees, caps).also {
                        frame = it
                        theEncoder.configure(
                            encoderFormat(it.width, it.height, frameRate, theDecoder.outputFormat),
                            null, null, MediaCodec.CONFIGURE_FLAG_ENCODE
                        )
                        theEncoder.start()
                    }
                    val index = theEncoder.dequeueInputBuffer(STEP_TIMEOUT_US)
                    if (index >= 0) {
                        val target = theEncoder.getInputImage(index) ?: throw IllegalStateException("no input image")
                        turned.turn(image, target)
                        theEncoder.queueInputBuffer(index, 0, turned.width * turned.height * 3 / 2, waitingUs, 0)
                        theDecoder.releaseOutputBuffer(waiting, false)
                        waiting = -1
                        if (frames == 0) firstUs = waitingUs
                        lastUs = waitingUs
                        frames++
                    }
                } else if (decoderDone && !encoderToldEnd) {
                    if (frame == null) throw IllegalStateException("no frames")
                    val index = theEncoder.dequeueInputBuffer(STEP_TIMEOUT_US)
                    if (index >= 0) {
                        theEncoder.queueInputBuffer(index, 0, 0, lastUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        encoderToldEnd = true
                    }
                }

                // Encoder to file.
                if (frame != null) {
                    val index = theEncoder.dequeueOutputBuffer(sample, STEP_TIMEOUT_US)
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        outTrack = theMuxer.addTrack(theEncoder.outputFormat)
                        theMuxer.start()
                        muxing = true
                    } else if (index >= 0) {
                        val buffer = theEncoder.getOutputBuffer(index) ?: throw IllegalStateException("no output buffer")
                        val isConfig = sample.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        val isEnd = sample.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (!isConfig && muxing) {
                            if (isEnd && sample.size > 0) {
                                // An encoder may mark its last frame as the end: write the frame first.
                                sample.flags = sample.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                                theMuxer.writeSampleData(outTrack, buffer, sample)
                            }
                            if (isEnd) {
                                // The end marker carries the end time of the last frame: one
                                // average frame after it started.
                                val endUs =
                                    lastUs + if (frames > 1) (lastUs - firstUs) / (frames - 1) else 1_000_000L / frameRate
                                sample.set(0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            }
                            theMuxer.writeSampleData(outTrack, buffer, sample)
                        }
                        theEncoder.releaseOutputBuffer(index, false)
                        if (isEnd) outputDone = true
                    }
                }
            }
            theMuxer.stop()
            muxing = false
        } finally {
            for (codec in listOf(decoder, encoder)) {
                try {
                    codec?.stop()
                } catch (e: Exception) {
                    // A codec that never started, or failed, cannot be stopped.
                }
                codec?.release()
            }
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
            extractor.release()
        }
    }

    private fun encoderFormat(width: Int, height: Int, frameRate: Int, decoded: MediaFormat): MediaFormat =
        MediaFormat.createVideoFormat(OUT_MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // Generous, so that encoding a second time costs little quality.
            setInteger(
                MediaFormat.KEY_BIT_RATE,
                (width.toLong() * height * 6).coerceIn(MIN_BIT_RATE, MAX_BIT_RATE).toInt()
            )
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // The samples are passed on as they are, so they mean the same colours as before.
            for (key in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER)) {
                val value = decoded.intOr(key, 0)
                if (value != 0) setInteger(key, value)
            }
        }

    /** The value of an integer entry, or [fallback] if it is missing or not an integer. */
    private fun MediaFormat.intOr(key: String, fallback: Int): Int = try {
        if (containsKey(key)) getInteger(key) else fallback
    } catch (e: ClassCastException) {
        fallback
    }

    /**
     * The sizes and the working memory for turning the frames of one clip.
     *
     * @param first the first decoded frame; every later frame must have its size
     * @param degrees how far to turn clockwise: 90, 180 or 270
     */
    private class TurnedFrame(first: Image, private val degrees: Int, caps: MediaCodecInfo.VideoCapabilities) {
        private val sideways = degrees == 90 || degrees == 270

        // The part of the decoded picture that is used: its visible part, cut at the right and
        // bottom edge by the few pixels that the encoder's size steps do not take.
        private val cropLeft = first.cropRect.left
        private val cropTop = first.cropRect.top
        private val cropWidth = first.cropRect.width()
        private val cropHeight = first.cropRect.height()
        private val sourceWidth: Int
        private val sourceHeight: Int

        /** Size of the turned picture. */
        val width: Int
        val height: Int

        private val planes: Array<ByteArray>
        private val turned: Array<ByteArray>

        init {
            require(degrees == 90 || degrees == 180 || degrees == 270) { "not a quarter turn" }
            require(first.format == ImageFormat.YUV_420_888) { "not 8-bit 4:2:0" }
            val widthStep = maxOf(2, caps.widthAlignment)
            val heightStep = maxOf(2, caps.heightAlignment)
            sourceWidth = cropWidth / (if (sideways) heightStep else widthStep) * (if (sideways) heightStep else widthStep)
            sourceHeight = cropHeight / (if (sideways) widthStep else heightStep) * (if (sideways) widthStep else heightStep)
            width = if (sideways) sourceHeight else sourceWidth
            height = if (sideways) sourceWidth else sourceHeight
            require(width > 0 && height > 0 && caps.isSizeSupported(width, height)) { "size not supported" }
            planes = Array(3) { ByteArray(0) }
            turned = arrayOf(
                ByteArray(width * height), ByteArray(width / 2 * (height / 2)), ByteArray(width / 2 * (height / 2))
            )
        }

        /** Writes [image], turned, into the encoder's [target]. */
        fun turn(image: Image, target: Image) {
            val crop = image.cropRect
            check(
                image.format == ImageFormat.YUV_420_888 && crop.left == cropLeft && crop.top == cropTop &&
                    crop.width() == cropWidth && crop.height() == cropHeight
            ) { "the picture changed size" }
            check(target.width == width && target.height == height) { "encoder picture has another size" }
            for (p in 0 until 3) {
                // The two colour planes have half the width and height.
                val shift = if (p == 0) 0 else 1
                val plane = image.planes[p]
                val buffer = plane.buffer
                val length = buffer.remaining()
                if (planes[p].size < length) planes[p] = ByteArray(length)
                buffer.get(planes[p], 0, length)
                PlaneTurn.turn(
                    planes[p],
                    (cropTop shr shift) * plane.rowStride + (cropLeft shr shift) * plane.pixelStride,
                    plane.rowStride, plane.pixelStride,
                    sourceWidth shr shift, sourceHeight shr shift, degrees, turned[p]
                )
                write(target.planes[p], turned[p], width shr shift, height shr shift)
            }
        }

        private fun write(plane: Image.Plane, samples: ByteArray, width: Int, height: Int) {
            val buffer = plane.buffer
            val start = buffer.position()
            if (plane.pixelStride == 1) {
                for (y in 0 until height) {
                    buffer.position(start + y * plane.rowStride)
                    buffer.put(samples, y * width, width)
                }
            } else {
                // The two colour planes share their memory, one sample each in turn.
                var i = 0
                for (y in 0 until height) {
                    var at = start + y * plane.rowStride
                    for (x in 0 until width) {
                        buffer.put(at, samples[i++])
                        at += plane.pixelStride
                    }
                }
            }
        }
    }
}
