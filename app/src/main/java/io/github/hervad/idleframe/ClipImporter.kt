package io.github.hervad.idleframe

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Turns the file the user chose into the one private file the wallpaper plays.
 *
 * Of a video, only the video track is copied, without re-encoding, into the
 * app's own storage. That leaves the audio behind (a muted track would still be
 * decoded), and the wallpaper no longer depends on the original file or on a
 * permission to read it. A video that is stored turned, or is heavier than the
 * wallpaper needs, is first converted by [ClipConverter], the one case in which
 * a video is re-encoded. A GIF is converted to video by [GifConverter] and
 * stored the same way. One still picture
 * of the clip is kept beside it: the wallpaper tells Android the clip's colours
 * from it, and the settings screen shows it.
 *
 * [import] blocks while it reads and writes files: call it off the main thread.
 */
internal object ClipImporter {

    sealed class Result {
        /** The clip is stored and the wallpaper has been told. */
        class Imported(val info: ClipInfo, val repeats: Int) : Result()

        /** Nothing was changed; the clip chosen earlier, if any, is still in place. */
        class Refused(val reason: Reason) : Result()
    }

    /** [ROTATED]: the video is stored turned and could not be converted to stand upright. */
    enum class Reason { GIF_UNUSABLE, NO_VIDEO, ROTATED, TOO_LARGE, FAILED }

    private const val TAG = "ClipImporter"
    private const val CLIP_FILE = "clip.mp4"
    private const val TEMP_FILE = "clip.importing"
    private const val CONVERTED_FILE = "clip.converting"
    private const val PICTURE_FILE = "clip-picture.png"
    private const val PICTURE_TEMP_FILE = "clip-picture.importing"
    private const val PICTURE_SIZE = 480

    /** Changes with every import. The wallpaper engines watch this key. */
    const val PREF_CLIP_VERSION = "clip_version"
    private const val PREF_MIME = "clip_mime"
    private const val PREF_WIDTH = "clip_width"
    private const val PREF_HEIGHT = "clip_height"
    private const val PREF_DURATION_MS = "clip_duration_ms"
    private const val PREF_FPS = "clip_fps"
    private const val PREF_TEN_BIT = "clip_ten_bit"
    private const val PREF_REPEATS = "clip_repeats"
    private const val PREF_LONGEST_FRAME_MS = "clip_longest_frame_ms"
    private const val PREF_LEFT_OUT_FRAMES = "clip_left_out_frames"
    private const val PREF_CONVERT_FAILED = "clip_convert_failed"

    /** What the file was like before it was converted; the width is 0 if it was not. */
    private const val PREF_SOURCE_WIDTH = "clip_source_width"
    private const val PREF_SOURCE_HEIGHT = "clip_source_height"
    private const val PREF_SOURCE_FPS = "clip_source_fps"
    private const val PREF_SOURCE_TEN_BIT = "clip_source_ten_bit"
    private const val PREF_SOURCE_TURNED = "clip_source_turned"

    /** Side of the small picture in which a frame is looked at for being black. */
    private const val LOOK_SIZE = 64

    /**
     * Looking at a frame decodes from the sync frame before it. With more frames
     * than this after the last sync frame, the look is skipped.
     */
    private const val MAX_FRAMES_TO_LOOK_THROUGH = 600

    /** The file the wallpaper plays. It exists once a clip has been imported. */
    fun clipFile(context: Context): File = File(context.filesDir, CLIP_FILE)

    /**
     * A still picture of the clip the wallpaper plays, at most 480 pixels a side. It is missing when
     * no picture could be taken, and for a clip imported by an earlier version.
     */
    fun pictureFile(context: Context): File = File(context.filesDir, PICTURE_FILE)

    /** What was stored about the current clip, or null if there is none. */
    fun currentClip(context: Context, prefs: SharedPreferences): Result.Imported? {
        if (!clipFile(context).exists() || !prefs.contains(PREF_CLIP_VERSION)) return null
        val info = ClipInfo(
            mime = prefs.getString(PREF_MIME, "") ?: "",
            width = prefs.getInt(PREF_WIDTH, 0),
            height = prefs.getInt(PREF_HEIGHT, 0),
            durationMs = prefs.getLong(PREF_DURATION_MS, 0),
            framesPerSecond = prefs.getFloat(PREF_FPS, 0f).toDouble(),
            tenBit = prefs.getBoolean(PREF_TEN_BIT, false),
            longestFrameMs = longestFrameMs(prefs),
            leftOutFrames = prefs.getInt(PREF_LEFT_OUT_FRAMES, 0),
            source = if (prefs.getInt(PREF_SOURCE_WIDTH, 0) <= 0) null else ClipSource(
                width = prefs.getInt(PREF_SOURCE_WIDTH, 0),
                height = prefs.getInt(PREF_SOURCE_HEIGHT, 0),
                framesPerSecond = prefs.getFloat(PREF_SOURCE_FPS, 0f).toDouble(),
                tenBit = prefs.getBoolean(PREF_SOURCE_TEN_BIT, false),
                turned = prefs.getBoolean(PREF_SOURCE_TURNED, false)
            ),
            convertFailed = prefs.getBoolean(PREF_CONVERT_FAILED, false)
        )
        return Result.Imported(info, prefs.getInt(PREF_REPEATS, 1))
    }

    /** How long the stored clip's longest-standing frame stays up; 0 if it was not recorded. */
    fun longestFrameMs(prefs: SharedPreferences): Long = prefs.getLong(PREF_LONGEST_FRAME_MS, 0)

    /**
     * Imports the file behind [uri]. One import runs at a time. On any refusal
     * or failure the clip that was in place before stays untouched.
     *
     * @param screenPixels how many pixels the screen has: a video with more is made smaller
     * @param onConverting called, on the calling thread, when the video turns out to
     *   need converting, which takes a while, and then now and then with how many
     *   percent of that are done
     */
    @Synchronized
    fun import(
        context: Context, uri: Uri, prefs: SharedPreferences, screenPixels: Long, onConverting: (Int) -> Unit = {}
    ): Result {
        val temp = File(context.filesDir, TEMP_FILE)
        // Decided by the file's first bytes, not by its name or declared type.
        return if (GifFiles.looksLikeGif(context.contentResolver, uri)) {
            importGif(context, uri, prefs, temp)
        } else {
            importVideo(context, uri, prefs, temp, screenPixels, onConverting)
        }
    }

    private fun importGif(context: Context, uri: Uri, prefs: SharedPreferences, temp: File): Result {
        return try {
            val bytes = GifFiles.readBytes(context.contentResolver, uri)
            val converted = GifConverter.convert(bytes, temp)
            store(context, prefs, temp, converted.info, converted.repeats)
        } catch (e: GifFormatException) {
            // Not a usable GIF, or over the limits on size, frame count or total work.
            Result.Refused(Reason.GIF_UNUSABLE)
        } catch (e: OutOfMemoryError) {
            Result.Refused(Reason.GIF_UNUSABLE)
        } catch (e: Exception) {
            Log.w(TAG, "GIF import failed: ${e.javaClass.simpleName}")
            Result.Refused(Reason.FAILED)
        } finally {
            temp.delete() // gone already after a successful rename
        }
    }

    /** Puts the new file in place of the old one in one step, then tells the engines. */
    private fun store(context: Context, prefs: SharedPreferences, temp: File, info: ClipInfo, repeats: Int): Result {
        if (!temp.renameTo(clipFile(context))) return Result.Refused(Reason.FAILED)
        storePicture(context, info)
        prefs.edit()
            .putLong(PREF_CLIP_VERSION, System.currentTimeMillis())
            .putString(PREF_MIME, info.mime)
            .putInt(PREF_WIDTH, info.width)
            .putInt(PREF_HEIGHT, info.height)
            .putLong(PREF_DURATION_MS, info.durationMs)
            .putFloat(PREF_FPS, info.framesPerSecond.toFloat())
            .putBoolean(PREF_TEN_BIT, info.tenBit)
            .putInt(PREF_REPEATS, repeats)
            .putLong(PREF_LONGEST_FRAME_MS, info.longestFrameMs)
            .putInt(PREF_LEFT_OUT_FRAMES, info.leftOutFrames)
            .putBoolean(PREF_CONVERT_FAILED, info.convertFailed)
            .putInt(PREF_SOURCE_WIDTH, info.source?.width ?: 0)
            .putInt(PREF_SOURCE_HEIGHT, info.source?.height ?: 0)
            .putFloat(PREF_SOURCE_FPS, info.source?.framesPerSecond?.toFloat() ?: 0f)
            .putBoolean(PREF_SOURCE_TEN_BIT, info.source?.tenBit ?: false)
            .putBoolean(PREF_SOURCE_TURNED, info.source?.turned ?: false)
            .commit()
        return Result.Imported(info, repeats)
    }

    /**
     * Keeps one small frame from about a third into the stored clip. The picture
     * of the clip before is removed first, so that a failure here leaves no
     * picture rather than the wrong one. A clip without a picture plays as well.
     */
    private fun storePicture(context: Context, info: ClipInfo) {
        val picture = pictureFile(context)
        val temp = File(context.filesDir, PICTURE_TEMP_FILE)
        picture.delete()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(clipFile(context).path)
            val frame = retriever.getScaledFrameAtTime(
                info.durationMs * 1000 / 3, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PICTURE_SIZE, PICTURE_SIZE
            ) ?: return
            val written = temp.outputStream().use { frame.compress(Bitmap.CompressFormat.PNG, 100, it) }
            frame.recycle()
            if (written) temp.renameTo(picture)
        } catch (e: Exception) {
            Log.w(TAG, "No picture of the clip: ${e.javaClass.simpleName}")
        } finally {
            temp.delete() // gone already after a successful rename
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing to do: the retriever is not used again.
            }
        }
    }

    /**
     * Copies the video track of [uri], or of [converted] if that is given: the same
     * video as converted by [ClipConverter], which this function has made when needed.
     *
     * @param source what the chosen file was like, when [converted] is given
     * @param convertFailed true if the file needs converting, that failed, and it is now stored as it is
     */
    private fun importVideo(
        context: Context, uri: Uri, prefs: SharedPreferences, temp: File, screenPixels: Long, onConverting: (Int) -> Unit,
        converted: File? = null, source: ClipSource? = null, convertFailed: Boolean = false
    ): Result {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            if (converted != null) extractor.setDataSource(converted.path) else extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return Result.Refused(Reason.NO_VIDEO)
            val format = extractor.getTrackFormat(track)
            val rotation = format.intOr(MediaFormat.KEY_ROTATION, 0)
            extractor.selectTrack(track)

            val declaredMs = (if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L) / 1000

            // First, when each sample is shown, in the order the file stores them.
            var fileTimesUs = LongArray(1024)
            var samples = 0
            var afterLastSync = 0
            while (extractor.sampleSize >= 0) {
                if (samples == fileTimesUs.size) fileTimesUs = fileTimesUs.copyOf(samples * 2)
                fileTimesUs[samples] = extractor.sampleTime
                samples++
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) afterLastSync = 0 else afterLastSync++
                if (!extractor.advance()) break
            }
            if (samples == 0) return Result.Refused(Reason.NO_VIDEO)
            fileTimesUs = fileTimesUs.copyOf(samples)

            // A video that is stored turned or is heavier than the wallpaper needs is converted
            // first, once, and the converted file is then stored by this same function.
            val width = format.intOr(MediaFormat.KEY_WIDTH, 0)
            val height = format.intOr(MediaFormat.KEY_HEIGHT, 0)
            if (converted == null && !convertFailed) {
                val wholeUs = passLengthUs(fileTimesUs, declaredMs)
                val framesPerSecond = if (wholeUs > 0) samples * 1_000_000.0 / wholeUs else 0.0
                val plan = ClipRules.conversion(width, height, rotation, framesPerSecond, isTenBit(format), screenPixels)
                if (plan != null) {
                    val sideways = plan.degrees == 90 || plan.degrees == 270
                    val chosen = ClipSource(
                        width = if (sideways) height else width,
                        height = if (sideways) width else height,
                        framesPerSecond = framesPerSecond,
                        tenBit = isTenBit(format),
                        turned = plan.degrees != 0
                    )
                    return importConverted(context, uri, prefs, temp, screenPixels, onConverting, plan, chosen)
                }
            }
            // A picture that is still turned cannot be shown as it is.
            if (ClipRules.isRotated(rotation)) return Result.Refused(Reason.ROTATED)

            // A black frame at the very end would blink at every restart: the copy stops before it.
            val frames = if (afterLastSync > MAX_FRAMES_TO_LOOK_THROUGH) samples
            else samplesWithoutBlackEnd(context, uri, converted, fileTimesUs, declaredMs)
            val timesUs = fileTimesUs.copyOf(frames)
            // From the first frame's time to one frame after the last one's.
            val passUs = passLengthUs(timesUs, declaredMs)
            // The declared length, as before, unless frames are left out.
            val repeats = ClipRules.repeats(if (frames == samples) declaredMs else passUs / 1000)

            temp.delete()
            muxer = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outTrack = muxer.addTrack(format)
            muxer.start()
            muxerStarted = true

            var buffer = ByteBuffer.allocate(maxOf(format.intOr(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 256 * 1024))
            val sample = MediaCodec.BufferInfo()
            var bytes = 0L

            for (pass in 0 until repeats) {
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var written = 0
                while (written < frames) {
                    val size = extractor.sampleSize
                    if (size < 0) break
                    if (size > buffer.capacity()) buffer = ByteBuffer.allocate(size.toInt())
                    buffer.clear()
                    val read = extractor.readSampleData(buffer, 0)
                    if (read < 0) break
                    val timeUs = extractor.sampleTime
                    val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    sample.set(0, read, timeUs + pass * passUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(outTrack, buffer, sample)
                    bytes += read
                    if (bytes > ClipRules.MAX_STORED_BYTES) return Result.Refused(Reason.TOO_LARGE)
                    written++
                    extractor.advance()
                }
                // The file gave fewer samples than when it was first read through.
                if (written < frames) return Result.Refused(Reason.FAILED)
            }
            muxer.stop()
            muxerStarted = false
            muxer.release()
            muxer = null

            val info = ClipInfo(
                mime = format.getString(MediaFormat.KEY_MIME) ?: "",
                width = width,
                height = height,
                durationMs = passUs / 1000,
                framesPerSecond = if (passUs > 0) frames * 1_000_000.0 / passUs else 0.0,
                tenBit = isTenBit(format),
                longestFrameMs = (ClipRules.longestFrameUs(timesUs, passUs) + 999) / 1000,
                leftOutFrames = samples - frames,
                source = source,
                convertFailed = convertFailed
            )

            return store(context, prefs, temp, info, repeats)
        } catch (e: Exception) {
            // Unreadable file, a kind of video the MP4 writer does not take, no space left.
            Log.w(TAG, "Import failed: ${e.javaClass.simpleName}")
            return Result.Refused(Reason.FAILED)
        } finally {
            try {
                if (muxerStarted) muxer?.stop()
            } catch (e: Exception) {
                // Stopping a writer that got no complete sample fails; the file is discarded anyway.
            }
            try {
                muxer?.release()
            } catch (e: Exception) {
                // Nothing more to give back.
            }
            extractor.release()
            temp.delete() // gone already after a successful rename
        }
    }

    /** From the first frame's time to one frame after the last one's. */
    private fun passLengthUs(timesUs: LongArray, declaredMs: Long): Long {
        if (timesUs.size < 2) return maxOf(declaredMs * 1000, 1L)
        val spanUs = timesUs.max() - timesUs.min()
        return spanUs + spanUs / (timesUs.size - 1)
    }

    /**
     * How many samples to copy from the start of the file: all of them, or fewer if
     * the video ends on a black frame ([ClipRules.trailingBlack]). Looks at the last
     * frames and the first one. Whatever goes wrong here, the clip is kept whole.
     */
    private fun samplesWithoutBlackEnd(
        context: Context, uri: Uri, converted: File?, fileTimesUs: LongArray, declaredMs: Long
    ): Int {
        val all = fileTimesUs.size
        val shownUs = fileTimesUs.sortedArray()
        val endUs = shownUs[0] + passLengthUs(fileTimesUs, declaredMs)
        val retriever = MediaMetadataRetriever()
        try {
            if (converted != null) retriever.setDataSource(converted.path) else retriever.setDataSource(context, uri)
            val black = ClipRules.trailingBlack(shownUs, endUs) { index -> lookAt(retriever, shownUs[index]) }
            if (black == 0) return all
            return ClipRules.samplesToKeep(fileTimesUs, shownUs[all - black], endUs)
        } catch (e: Exception) {
            Log.w(TAG, "Could not look at the last frames: ${e.javaClass.simpleName}")
            return all
        } catch (e: OutOfMemoryError) {
            return all
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing to do: the retriever is not used again.
            }
        }
    }

    /** A look at the frame shown at [timeUs]; null if it cannot be read. */
    private fun lookAt(retriever: MediaMetadataRetriever, timeUs: Long): FrameLook? {
        if (timeUs < 0) return null // the retriever takes a time before zero for "any frame"
        val frame = retriever.getScaledFrameAtTime(
            timeUs, MediaMetadataRetriever.OPTION_CLOSEST, LOOK_SIZE, LOOK_SIZE
        ) ?: return null
        val pixels = IntArray(frame.width * frame.height)
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        frame.recycle()
        return ClipRules.look(pixels)
    }

    /**
     * Converts the video into a file of its own, imports that file and removes it.
     * If the video cannot be converted, it is stored as it is, unless it is stored
     * turned: that one cannot be shown as it is, and is refused.
     */
    private fun importConverted(
        context: Context, uri: Uri, prefs: SharedPreferences, temp: File, screenPixels: Long, onConverting: (Int) -> Unit,
        plan: Conversion, chosen: ClipSource
    ): Result {
        val converted = File(context.filesDir, CONVERTED_FILE)
        try {
            onConverting(0)
            val done = try {
                ClipConverter.convert(context, uri, converted, plan, onConverting)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Converting failed: ${e.javaClass.simpleName}")
                false
            } catch (e: OutOfMemoryError) {
                // A picture too large to hold in memory a few times over.
                false
            }
            if (done) {
                return importVideo(context, uri, prefs, temp, screenPixels, onConverting, converted, chosen)
            }
            if (plan.degrees != 0) return Result.Refused(Reason.ROTATED)
            return importVideo(context, uri, prefs, temp, screenPixels, onConverting, convertFailed = true)
        } finally {
            converted.delete()
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback

    /** True if the track is 10-bit or HDR, as far as its description tells. */
    private fun isTenBit(format: MediaFormat): Boolean {
        val transfer = format.intOr(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG) return true
        val profile = format.intOr(MediaFormat.KEY_PROFILE, -1)
        return when (format.getString(MediaFormat.KEY_MIME)) {
            MediaFormat.MIMETYPE_VIDEO_HEVC -> profile == CodecProfileLevel.HEVCProfileMain10 ||
                profile == CodecProfileLevel.HEVCProfileMain10HDR10 ||
                profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus
            MediaFormat.MIMETYPE_VIDEO_AVC -> profile == CodecProfileLevel.AVCProfileHigh10
            MediaFormat.MIMETYPE_VIDEO_VP9 -> profile == CodecProfileLevel.VP9Profile2 ||
                profile == CodecProfileLevel.VP9Profile3 ||
                profile == CodecProfileLevel.VP9Profile2HDR ||
                profile == CodecProfileLevel.VP9Profile3HDR ||
                profile == CodecProfileLevel.VP9Profile2HDR10Plus ||
                profile == CodecProfileLevel.VP9Profile3HDR10Plus
            MediaFormat.MIMETYPE_VIDEO_AV1 -> profile == CodecProfileLevel.AV1ProfileMain10 ||
                profile == CodecProfileLevel.AV1ProfileMain10HDR10 ||
                profile == CodecProfileLevel.AV1ProfileMain10HDR10Plus
            else -> false
        }
    }
}
