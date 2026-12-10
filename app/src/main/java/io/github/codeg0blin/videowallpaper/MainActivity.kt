package io.github.codeg0blin.videowallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import io.github.codeg0blin.videowallpaper.R
import io.github.codeg0blin.videowallpaper.VideoWallpaperService
import io.github.codeg0blin.videowallpaper.databinding.ActivityMainBinding

/**
 * Lets the user pick a video and set it as a live wallpaper via the
 * system's live-wallpaper picker, which shows its own live preview before
 * anything is applied. Live wallpapers apply to both home and lock screen
 * unless the picker is told otherwise.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var selectedVideoUri: Uri? = null

    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onVideoPicked(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.versionText.text = getString(R.string.version_format, appVersionName())

        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        restoreSelection()

        binding.pickButton.setOnClickListener {
            pickVideoLauncher.launch(arrayOf("video/*"))
        }

        binding.setWallpaperButton.setOnClickListener {
            launchLiveWallpaperPicker()
        }
    }

    /** The installed app's own versionName, so the on-screen label can't drift from build.gradle.kts. */
    @Suppress("DEPRECATION")
    private fun appVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }

    // --- Video selection -------------------------------------------------

    private fun restoreSelection() {
        val saved = prefs.getString(VideoWallpaperService.Companion.PREF_VIDEO_URI, null)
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
            Toast.makeText(this, "Couldn't get permanent access to that file", Toast.LENGTH_LONG).show()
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
        prefs.edit().putString(VideoWallpaperService.Companion.PREF_VIDEO_URI, uri.toString()).apply()
        showSelected()
    }

    private fun showSelected() {
        binding.statusText.setText(R.string.video_selected)
        binding.setWallpaperButton.isEnabled = true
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
}
