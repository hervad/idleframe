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
 * Stores a video in a form that suits the wallpaper, once, when the user chooses it:
 * upright, 8-bit, no larger than the screen and with at most 30 frames per second.
 * [ClipRules.conversion] says which of these a video needs.
 *
 * Upright: phone cameras store a portrait recording as landscape pictures plus a
 * flag that says "turn this for showing". The wallpaper's direct output does not
 * turn the picture, it only stretches it to the upright shape, so such a clip
 * would look distorted. The others cost battery while the wallpaper plays, and
 * phones can freeze on 10-bit video.
 *
 * Every frame that is kept is decoded, made smaller by [PlaneScale] and turned by
 * [PlaneTurn] in memory, and encoded again as H.264 with its own time. The result
 * plays like any other clip. No OpenGL is involved.
 *
 * This is the one place where a video is re-encoded, with a slight loss of
 * quality. Sound is left out.
 *
 * [convert] blocks for as long as the work takes: call it off the main thread.
 */
internal object ClipConverter {

    private const val TAG = "ClipConverter"
    private const val OUT_MIME = MediaFormat.MIMETYPE_VIDEO_AVC

    /** Converting a clip that takes longer than this is given up. */
    private const val TIME_LIMIT_MS = 180_000L

    /** How often the caller is told how far the work is. */
    private const val PROGRESS_EVERY_MS = 2_000L

    /** How long to wait for a decoder or encoder at each step, in microseconds. */
    private const val STEP_TIMEOUT_US = 10_000L

    private const val MIN_BIT_RATE = 2_000_000L
    private const val MAX_BIT_RATE = 16_000_000L

    /**
     * Writes the video track of [uri], converted as [plan] says, to [out].
     *
     * The phone's default H.264 encoder is tried first, then Android's software
     * encoder, because hardware encoders differ in which sizes they take.
     *
     * @param onProgress called now and then, on the calling thread, with how many percent are done
     * @throws Exception if the clip could not be converted: no decoder or encoder for it,
     *   a kind of picture this code does not handle, or the time limit passed
     */
    fun convert(context: Context, uri: Uri, out: File, plan: Conversion, onProgress: (Int) -> Unit = {}) {
        val deadline = SystemClock.elapsedRealtime() + TIME_LIMIT_MS
        var firstFailure: Exception? = null
        for (encoderName in listOf(null, GifConverter.softwareEncoderName()).distinct()) {
            try {
                out.delete()
                convertWith(encoderName, context, uri, out, plan, deadline, onProgress)
                return
            } catch (e: UnsupportedOperationException) {
                // The decoder's doing: another encoder changes nothing.
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Encoder ${encoderName ?: "default"} failed: ${e.javaClass.simpleName}")
                if (firstFailure == null) firstFailure = e
            }
        }
        throw firstFailure ?: IllegalStateException("No H.264 encoder")
    }

    private fun convertWith(
        encoderName: String?, context: Context, uri: Uri, out: File, plan: Conversion, deadline: Long,
        onProgress: (Int) -> Unit
    ) {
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
            val frameRate = (source.intOr(MediaFormat.KEY_FRAME_RATE, 30) / plan.keepEvery).coerceIn(1, 120)
            val lengthUs = if (source.containsKey(MediaFormat.KEY_DURATION)) source.getLong(MediaFormat.KEY_DURATION) else 0L
            var toldAt = SystemClock.elapsedRealtime()

            // Without an output surface the decoder hands out each frame as three planes.
            source.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // High-dynamic-range video is asked for in the ordinary range, which is what gets stored.
            val transfer = source.intOr(MediaFormat.KEY_COLOR_TRANSFER, 0)
            if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG) {
                source.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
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
            var frame: ConvertedFrame? = null
            // Decoded frames so far, kept or not.
            var decoded = 0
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
                        if (sample.size > 0 && decoded++ % plan.keepEvery == 0) {
                            waiting = index
                            waitingUs = sample.presentationTimeUs
                        } else {
                            // Nothing in it, or a frame that is left out.
                            theDecoder.releaseOutputBuffer(index, false)
                        }
                    }
                }

                // Decoded frame, converted, to the encoder.
                if (waiting >= 0) {
                    val image = theDecoder.getOutputImage(waiting) ?: throw IllegalStateException("no output image")
                    if (frame == null) {
                        // A decoder that could not bring high dynamic range into the ordinary range hands
                        // out samples that mean something else in 8 bits: such a clip is not converted.
                        val given = theDecoder.outputFormat.intOr(MediaFormat.KEY_COLOR_TRANSFER, 0)
                        if (given == MediaFormat.COLOR_TRANSFER_ST2084 || given == MediaFormat.COLOR_TRANSFER_HLG) {
                            throw UnsupportedOperationException("still high dynamic range")
                        }
                    }
                    val converted = frame ?: ConvertedFrame(image, plan, caps).also {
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
                        converted.write(image, target)
                        theEncoder.queueInputBuffer(index, 0, converted.width * converted.height * 3 / 2, waitingUs, 0)
                        theDecoder.releaseOutputBuffer(waiting, false)
                        waiting = -1
                        if (frames == 0) firstUs = waitingUs
                        lastUs = waitingUs
                        frames++
                        val now = SystemClock.elapsedRealtime()
                        if (lengthUs > 0 && now - toldAt >= PROGRESS_EVERY_MS) {
                            toldAt = now
                            onProgress((lastUs * 100 / lengthUs).toInt().coerceIn(0, 99))
                        }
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
     * The sizes and the working memory for converting the frames of one clip.
     *
     * @param first the first decoded frame; every later frame must have its size and kind
     */
    private class ConvertedFrame(first: Image, plan: Conversion, caps: MediaCodecInfo.VideoCapabilities) {
        private val degrees = plan.degrees
        private val sideways = degrees == 90 || degrees == 270
        private val format = first.format

        // A 10-bit picture has two bytes for every sample, the more significant one second:
        // that one is the sample in 8 bits.
        private val byteInSample = when (format) {
            ImageFormat.YUV_420_888 -> 0
            ImageFormat.YCBCR_P010 -> 1
            else -> throw IllegalArgumentException("not 4:2:0 in 8 or 10 bits")
        }

        // The visible part of the decoded picture.
        private val cropLeft = first.cropRect.left
        private val cropTop = first.cropRect.top
        private val cropWidth = first.cropRect.width()
        private val cropHeight = first.cropRect.height()

        /** True if the picture is made smaller, not only gathered or turned. */
        private val shrinks: Boolean

        // The part of the decoded picture that is used, and its size before turning.
        private val usedWidth: Int
        private val usedHeight: Int
        private val smallWidth: Int
        private val smallHeight: Int

        /** Size of the stored picture. */
        val width: Int
        val height: Int

        // For brightness, and for the two colour planes at half the width and height.
        private val across: Array<PlaneScale.Spans>
        private val down: Array<PlaneScale.Spans>
        private val work: ByteArray

        private val planes = Array(3) { ByteArray(0) }
        private val small: Array<ByteArray>
        private val turned: Array<ByteArray>

        init {
            require(degrees == 0 || degrees == 90 || degrees == 180 || degrees == 270) { "not a quarter turn" }
            val widthStep = maxOf(2, caps.widthAlignment)
            val heightStep = maxOf(2, caps.heightAlignment)
            val uprightWidth = if (sideways) cropHeight else cropWidth
            val uprightHeight = if (sideways) cropWidth else cropHeight
            val size = ClipRules.fitSize(uprightWidth, uprightHeight, plan.maxPixels, widthStep, heightStep)
            width = size.first
            height = size.second
            require(caps.isSizeSupported(width, height)) { "size not supported" }
            smallWidth = if (sideways) height else width
            smallHeight = if (sideways) width else height
            shrinks = uprightWidth.toLong() * uprightHeight > plan.maxPixels
            // Made smaller, the whole visible picture is used. Otherwise the few pixels that the
            // encoder's size steps do not take are cut off at the right and bottom edge.
            usedWidth = if (shrinks) cropWidth / 2 * 2 else smallWidth
            usedHeight = if (shrinks) cropHeight / 2 * 2 else smallHeight
            require(smallWidth <= usedWidth && smallHeight <= usedHeight) { "sizes do not fit" }
            across = Array(2) { PlaneScale.Spans(usedWidth shr it, smallWidth shr it) }
            down = Array(2) { PlaneScale.Spans(usedHeight shr it, smallHeight shr it) }
            work = ByteArray(if (shrinks) usedHeight * smallWidth else 0)
            small = arrayOf(
                ByteArray(width * height), ByteArray(width / 2 * (height / 2)), ByteArray(width / 2 * (height / 2))
            )
            turned = if (degrees == 0) small else arrayOf(
                ByteArray(width * height), ByteArray(width / 2 * (height / 2)), ByteArray(width / 2 * (height / 2))
            )
        }

        /** Writes [image], converted, into the encoder's [target]. */
        fun write(image: Image, target: Image) {
            val crop = image.cropRect
            check(
                image.format == format && crop.left == cropLeft && crop.top == cropTop &&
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
                val offset =
                    (cropTop shr shift) * plane.rowStride + (cropLeft shr shift) * plane.pixelStride + byteInSample
                if (shrinks || degrees == 0) {
                    PlaneScale.scale(
                        planes[p], offset, plane.rowStride, plane.pixelStride, across[shift], down[shift], work, small[p]
                    )
                    if (degrees != 0) {
                        PlaneTurn.turn(
                            small[p], 0, smallWidth shr shift, 1,
                            smallWidth shr shift, smallHeight shr shift, degrees, turned[p]
                        )
                    }
                } else {
                    // Only turned: straight from the decoder's plane.
                    PlaneTurn.turn(
                        planes[p], offset, plane.rowStride, plane.pixelStride,
                        smallWidth shr shift, smallHeight shr shift, degrees, turned[p]
                    )
                }
                put(target.planes[p], turned[p], width shr shift, height shr shift)
            }
        }

        private fun put(plane: Image.Plane, samples: ByteArray, width: Int, height: Int) {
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
