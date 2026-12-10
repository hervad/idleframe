// Modified from codeg0blin/video-live-wallpaper v1.3.0 (Apache-2.0). See CHANGES.md.
package io.github.codeg0blin.videowallpaper

import android.app.Activity
import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

/**
 * Lets the user pick a video and set it as a live wallpaper via the
 * system's live-wallpaper picker, which shows its own live preview before
 * anything is applied. Live wallpapers apply to both home and lock screen
 * unless the picker is told otherwise.
 *
 * Built from Android's own widgets only: no support libraries.
 */
class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var statusText: TextView
    private lateinit var setWallpaperButton: Button
    private var selectedVideoUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<TextView>(R.id.versionText).text = getString(R.string.version_format, appVersionName())
        statusText = findViewById(R.id.statusText)
        setWallpaperButton = findViewById(R.id.setWallpaperButton)

        prefs = VideoWallpaperService.prefs(this)
        restoreSelection()

        findViewById<Button>(R.id.pickButton).setOnClickListener {
            launchFilePicker()
        }

        setWallpaperButton.setOnClickListener {
            launchLiveWallpaperPicker()
        }
    }

    /** The installed app's own versionName, so the on-screen label can't drift from build.gradle.kts. */
    private fun appVersionName(): String = try {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName ?: ""
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }

    // --- Video selection -------------------------------------------------

    /**
     * Opens the system file picker for videos. The picker runs in its own
     * process and hands back a link to the one file the user chose, which is
     * why the app needs no storage permission.
     */
    private fun launchFilePicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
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
        onVideoPicked(uri)
    }

    private fun restoreSelection() {
        val saved = prefs.getString(VideoWallpaperService.PREF_VIDEO_URI, null)
        if (saved.isNullOrBlank()) return

        val uri = try {
            Uri.parse(saved)
        } catch (e: Exception) {
            // Stored value was somehow malformed — treat as no selection
            // rather than crashing on launch.
            null
        } ?: return

        // Confirm we still hold permission; if not, treat as no selection.
        val stillGranted = contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }
        // A GIF saved by an earlier version is not played any more: treat as no selection.
        if (stillGranted && !GifFiles.looksLikeGif(contentResolver, uri)) {
            selectedVideoUri = uri
            showSelected()
        }
    }

    private fun onVideoPicked(uri: Uri) {
        // Persist permission so the wallpaper service can still read this file
        // after the picker activity closes, and across device reboots.
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            Toast.makeText(this, getString(R.string.error_no_permanent_access), Toast.LENGTH_LONG).show()
            return
        }

        if (GifFiles.looksLikeGif(contentResolver, uri)) {
            // GIFs are not played in this version. Give back the permission we
            // took for a file we won't use, unless it is the file already selected.
            Toast.makeText(this, getString(R.string.error_gif_not_supported), Toast.LENGTH_LONG).show()
            if (uri != selectedVideoUri) {
                try {
                    contentResolver.releasePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: SecurityException) {
                    // Nothing to release.
                }
            }
            return
        }

        selectedVideoUri = uri
        prefs.edit().putString(VideoWallpaperService.PREF_VIDEO_URI, uri.toString()).apply()
        showSelected()
    }

    private fun showSelected() {
        statusText.setText(R.string.video_selected)
        setWallpaperButton.isEnabled = true
    }

    private fun launchLiveWallpaperPicker() {
        if (selectedVideoUri == null) {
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
    }
}
