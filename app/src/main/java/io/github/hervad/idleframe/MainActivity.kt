// Modified from codeg0blin/video-live-wallpaper v1.3.0 (Apache-2.0). See CHANGES.md.
package io.github.hervad.idleframe

import android.app.Activity
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Lets the user pick a video or a GIF and set it as a live wallpaper via the
 * system's live-wallpaper picker, which shows its own live preview before
 * anything is applied. Live wallpapers apply to both home and lock screen
 * unless the picker is told otherwise.
 *
 * The chosen file is imported: [ClipImporter] copies its video track into the
 * app's own storage on a background thread, and this screen says what was
 * stored, what is not ideal about it, or why it was refused.
 *
 * Built from Android's own widgets only: no support libraries.
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var statusText: TextView
    private lateinit var clipPicture: ImageView
    private lateinit var previewFrame: View
    private lateinit var previewCard: View
    private lateinit var emptyText: View
    private lateinit var clipPreview: TextureView

    /** Plays the stored clip in this screen while the screen is in front. */
    private var previewPlayer: MediaPlayer? = null
    private var previewSurface: Surface? = null
    private var inFront = false
    private lateinit var wallpaperStateText: TextView
    private lateinit var pickButton: Button
    private lateinit var setWallpaperButton: Button

    /** Runs imports one at a time, off the main thread. */
    private val importExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<TextView>(R.id.versionText).text = getString(R.string.version_format, appVersionName())
        statusText = findViewById(R.id.statusText)
        clipPicture = findViewById(R.id.clipPicture)
        previewFrame = findViewById(R.id.previewFrame)
        previewCard = findViewById(R.id.previewCard)
        emptyText = findViewById(R.id.emptyText)
        // A long text (warnings, a refusal) takes at most this share of the screen's height.
        statusText.maxHeight = windowManager.currentWindowMetrics.bounds.height() * 3 / 10
        clipPreview = findViewById(R.id.clipPreview)
        clipPreview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                previewSurface = Surface(texture)
                startPreview()
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                stopPreview()
                previewSurface?.release()
                previewSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
        // After the layout pass that gave the room its size, not in the middle of it.
        previewFrame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> previewFrame.post { fitPreview() } }
        wallpaperStateText = findViewById(R.id.wallpaperStateText)
        pickButton = findViewById(R.id.pickButton)
        setWallpaperButton = findViewById(R.id.setWallpaperButton)

        prefs = VideoWallpaperService.prefs(this)
        forgetLinksOfEarlierVersions()
        showCurrentClip(note = null)

        pickButton.setOnClickListener {
            launchFilePicker()
        }

        setWallpaperButton.setOnClickListener {
            launchLiveWallpaperPicker()
        }
    }

    override fun onResume() {
        super.onResume()
        inFront = true
        // Also the way back from the system's wallpaper picker, which reports nothing itself.
        showWallpaperState()
        startPreview()
    }

    override fun onPause() {
        // The decoder is given back at once: Android's wallpaper picker, which opens over
        // this screen, plays the clip itself.
        inFront = false
        stopPreview()
        super.onPause()
    }

    /**
     * Plays the stored clip in this screen, looping, while the screen is in front
     * and there is a place to draw. The wallpaper itself is hidden behind this
     * screen then and paused. Until the first frame arrives, and if the clip
     * cannot be played here, the still picture underneath stays in view.
     */
    private fun startPreview() {
        stopPreview()
        val surface = previewSurface ?: return
        val file = ClipImporter.clipFile(this)
        if (!inFront || !file.exists()) return
        val player = MediaPlayer()
        try {
            player.setDataSource(file.path)
            player.setSurface(surface)
            player.isLooping = true
            player.setOnPreparedListener { if (previewPlayer === it) it.start() }
            player.setOnErrorListener { failed, _, _ ->
                if (previewPlayer === failed) stopPreview()
                true
            }
            previewPlayer = player
            player.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "The clip does not play in the settings screen: ${e.javaClass.simpleName}")
            previewPlayer = null
            player.release()
        }
    }

    private fun stopPreview() {
        previewPlayer?.release()
        previewPlayer = null
    }

    /** Gives the playing clip the place of its still picture: as large as fits, in the clip's shape. */
    private fun fitPreview() {
        val info = ClipImporter.currentClip(this, prefs)?.info
        val roomWidth = previewFrame.width
        val roomHeight = previewFrame.height
        if (info == null || info.width <= 0 || info.height <= 0 || roomWidth <= 0 || roomHeight <= 0) return
        val scale = minOf(roomWidth.toFloat() / info.width, roomHeight.toFloat() / info.height)
        val width = maxOf(1, (info.width * scale).toInt())
        val height = maxOf(1, (info.height * scale).toInt())
        val params = previewCard.layoutParams
        if (params.width != width || params.height != height) {
            params.width = width
            params.height = height
            previewCard.layoutParams = params
        }
    }

    /**
     * Says on which screens this app is the wallpaper now. Android tells an app
     * about a live wallpaper only if it may see that wallpaper's app, which is
     * always so for its own.
     */
    private fun showWallpaperState() {
        val manager = WallpaperManager.getInstance(this)
        val home = manager.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM)?.packageName == packageName
        // Without a wallpaper of its own, the lock screen shows the home screen's.
        val lockHasItsOwn = manager.getWallpaperId(WallpaperManager.FLAG_LOCK) > 0
        val lock = if (lockHasItsOwn) {
            manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.packageName == packageName
        } else {
            home
        }
        wallpaperStateText.setText(
            when {
                home && lock -> R.string.state_both
                home -> R.string.state_home
                lock -> R.string.state_lock
                else -> R.string.state_none
            }
        )
        // A tick when it is the wallpaper somewhere; quieter text when it is not.
        val isWallpaper = home || lock
        wallpaperStateText.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (isWallpaper) R.drawable.ic_is_wallpaper else 0, 0, 0, 0
        )
        wallpaperStateText.setTextColor(getColor(if (isWallpaper) R.color.on_surface else R.color.on_surface_variant))
    }

    override fun onDestroy() {
        super.onDestroy()
        // An import that is running finishes; it does not need this screen.
        importExecutor.shutdown()
    }

    /** The installed app's own versionName, so the on-screen label can't drift from build.gradle.kts. */
    private fun appVersionName(): String = try {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName ?: ""
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }

    /**
     * Earlier versions kept a link to the original file and a lasting
     * permission to read it. Neither is used any more: give both back.
     */
    private fun forgetLinksOfEarlierVersions() {
        for (grant in contentResolver.persistedUriPermissions) {
            try {
                contentResolver.releasePersistableUriPermission(grant.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                // Already gone.
            }
        }
        if (prefs.contains(OLD_PREF_VIDEO_URI)) prefs.edit().remove(OLD_PREF_VIDEO_URI).apply()
    }

    // --- Video selection -------------------------------------------------

    /**
     * Opens the system file picker for videos and GIFs. The picker runs in its own
     * process and hands back a link to the one file the user chose, which is
     * why the app needs no storage permission.
     */
    private fun launchFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "image/gif"))
        try {
            startActivityForResult(intent, REQUEST_PICK_VIDEO)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.error_no_file_picker), Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK_VIDEO || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        importPicked(uri)
    }

    /**
     * Imports the picked file in the background. The picker's permission to
     * read it lasts while this screen is open, which is all the import needs.
     */
    private fun importPicked(uri: Uri) {
        showProgress(getString(R.string.importing))
        pickButton.isEnabled = false
        setWallpaperButton.isEnabled = false
        val appContext = applicationContext
        val screenPixels = screenPixels()
        importExecutor.execute {
            val result = ClipImporter.import(appContext, uri, prefs, screenPixels, onConverting = { percent ->
                runOnUiThread { if (!isDestroyed) showProgress(getString(R.string.converting, percent)) }
            })
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                pickButton.isEnabled = true
                when (result) {
                    is ClipImporter.Result.Imported -> showCurrentClip(note = null)
                    is ClipImporter.Result.Refused -> showCurrentClip(note = refusalText(result.reason))
                }
            }
        }
    }

    /**
     * Describes the stored clip, with its warnings, below an optional [note]
     * (the reason the last pick was refused).
     */
    private fun showCurrentClip(note: String?) {
        val current = ClipImporter.currentClip(this, prefs)
        setWallpaperButton.isEnabled = current != null
        // The still picture import kept of the clip; a clip without one shows none.
        val picture = if (current != null) BitmapFactory.decodeFile(ClipImporter.pictureFile(this).path) else null
        clipPicture.setImageBitmap(picture)
        previewCard.visibility = if (current != null) View.VISIBLE else View.GONE
        emptyText.visibility = if (current == null) View.VISIBLE else View.GONE
        // One main action at a time: choosing a clip first, then setting it as the wallpaper.
        styleButton(pickButton, main = current == null)
        styleButton(setWallpaperButton, main = current != null)
        fitPreview()
        // A new clip has taken the stored file's place: play that one.
        startPreview()
        val lines = ArrayList<String>()
        if (note != null) {
            lines.add(note)
            if (current != null) lines.add(getString(R.string.kept_previous))
        }
        if (current != null) {
            lines.add(summaryText(current))
            val warnings = ClipRules.warnings(current.info, screenPixels())
            for (warning in warnings) {
                lines.add(
                    getString(
                        when (warning) {
                            ClipRules.Warning.TEN_BIT -> R.string.warn_ten_bit
                            ClipRules.Warning.MORE_PIXELS_THAN_SCREEN -> R.string.warn_more_pixels
                            ClipRules.Warning.OVER_30_FPS -> R.string.warn_over_30_fps
                        }
                    )
                )
            }
            if (warnings.isNotEmpty() && current.info.convertFailed) lines.add(getString(R.string.convert_failed))
        }
        statusText.text = lines.joinToString("\n\n")
        statusText.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        statusText.scrollTo(0, 0)
    }

    private fun showProgress(text: String) {
        statusText.text = text
        statusText.visibility = View.VISIBLE
        statusText.scrollTo(0, 0)
    }

    /** The filled look for the screen's [main] action, the quieter one for the other. */
    private fun styleButton(button: Button, main: Boolean) {
        button.setBackgroundResource(if (main) R.drawable.button_filled else R.drawable.button_tonal)
        button.setTextColor(getColorStateList(if (main) R.color.button_filled_text else R.color.button_tonal_text))
    }

    private fun summaryText(clip: ClipImporter.Result.Imported): String {
        val info = clip.info
        val summary = getString(
            R.string.clip_summary,
            info.width,
            info.height,
            String.format(Locale.getDefault(), "%.0f", info.framesPerSecond),
            String.format(Locale.getDefault(), "%.1f", info.durationMs / 1000.0)
        )
        val lines = mutableListOf(summary)
        info.source?.let { lines.add(getString(R.string.clip_converted, sourceText(it))) }
        if (info.leftOutFrames > 0) lines.add(getString(R.string.clip_left_out, info.leftOutFrames))
        if (clip.repeats > 1) lines.add(getString(R.string.clip_repeats, clip.repeats))
        return lines.joinToString("\n")
    }

    /** What the chosen file was like, for a clip that is stored converted. */
    private fun sourceText(source: ClipSource): String {
        val parts = mutableListOf(
            getString(
                R.string.source_summary,
                source.width,
                source.height,
                String.format(Locale.getDefault(), "%.0f", source.framesPerSecond)
            )
        )
        if (source.tenBit) parts.add(getString(R.string.source_ten_bit))
        if (source.turned) parts.add(getString(R.string.source_turned))
        return parts.joinToString(", ")
    }

    /** How many pixels the whole screen has. */
    private fun screenPixels(): Long {
        val screen = windowManager.maximumWindowMetrics.bounds
        return screen.width().toLong() * screen.height()
    }

    private fun refusalText(reason: ClipImporter.Reason): String = when (reason) {
        ClipImporter.Reason.GIF_UNUSABLE -> getString(R.string.refuse_gif)
        ClipImporter.Reason.NO_VIDEO -> getString(R.string.refuse_no_video)
        ClipImporter.Reason.ROTATED -> getString(R.string.refuse_rotated)
        ClipImporter.Reason.TOO_LARGE ->
            getString(R.string.refuse_too_large, ClipRules.MAX_STORED_BYTES / (1024 * 1024))
        ClipImporter.Reason.FAILED -> getString(R.string.refuse_failed)
    }

    private fun launchLiveWallpaperPicker() {
        if (!ClipImporter.clipFile(this).exists()) {
            Toast.makeText(this, getString(R.string.select_video_first), Toast.LENGTH_SHORT).show()
            return
        }

        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
        intent.putExtra(
            WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
            ComponentName(this, VideoWallpaperService::class.java)
        )

        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            Toast.makeText(this, getString(R.string.error_live_wallpaper_unavailable), Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val TAG = "MainActivity"
        const val REQUEST_PICK_VIDEO = 1

        /** The settings key under which earlier versions kept the original file's link. */
        const val OLD_PREF_VIDEO_URI = "selected_video_uri"
    }
}
