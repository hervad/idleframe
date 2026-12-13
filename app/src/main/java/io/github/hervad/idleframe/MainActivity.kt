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
import android.net.Uri
import android.os.Bundle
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
        // Also the way back from the system's wallpaper picker, which reports nothing itself.
        showWallpaperState()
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
        statusText.setText(R.string.importing)
        pickButton.isEnabled = false
        setWallpaperButton.isEnabled = false
        val appContext = applicationContext
        importExecutor.execute {
            val result = ClipImporter.import(appContext, uri, prefs, onTurning = {
                runOnUiThread { if (!isDestroyed) statusText.setText(R.string.turning) }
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
        clipPicture.visibility = if (picture != null) View.VISIBLE else View.GONE
        val lines = ArrayList<String>()
        if (note != null) {
            lines.add(note)
            if (current != null) lines.add(getString(R.string.kept_previous))
        }
        if (current == null) {
            if (note == null) lines.add(getString(R.string.no_video_selected))
        } else {
            lines.add(summaryText(current))
            val screen = windowManager.maximumWindowMetrics.bounds
            val warnings = ClipRules.warnings(current.info, screen.width().toLong() * screen.height())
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
            if (warnings.isNotEmpty()) lines.add(getString(R.string.warn_fix))
        }
        statusText.text = lines.joinToString("\n\n")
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
        if (info.leftOutFrames > 0) lines.add(getString(R.string.clip_left_out, info.leftOutFrames))
        if (clip.repeats > 1) lines.add(getString(R.string.clip_repeats, clip.repeats))
        return lines.joinToString("\n")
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
        const val REQUEST_PICK_VIDEO = 1

        /** The settings key under which earlier versions kept the original file's link. */
        const val OLD_PREF_VIDEO_URI = "selected_video_uri"
    }
}
