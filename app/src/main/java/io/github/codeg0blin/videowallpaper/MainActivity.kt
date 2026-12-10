package io.github.codeg0blin.videowallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.PreferenceManager
import io.github.codeg0blin.videowallpaper.R
import io.github.codeg0blin.videowallpaper.VideoWallpaperService
import io.github.codeg0blin.videowallpaper.databinding.ActivityMainBinding
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lets the user pick a video, preview it, and set it as a live wallpaper
 * via the system's live-wallpaper picker. The picture always fills the
 * screen; the preview is cropped the same way. Live wallpapers apply to both home and
 * lock screen simultaneously — Android does not support independent
 * live wallpapers per surface.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private var selectedVideoUri: Uri? = null

    // Current preview MediaPlayer, captured so the preview can be cropped
    // from the video's real size.
    private var previewPlayer: MediaPlayer? = null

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
        binding.previewFrame.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                applyCropToVideoPreview()
            }
        }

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
            showVideoPreview(uri)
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
        showVideoPreview(uri)
    }

    // --- Video preview crop ------------------------------------------------

    /**
     * Makes the video preview fill its card the way the wallpaper fills the
     * screen. VideoView always fits the whole picture inside its own bounds,
     * so rather than replacing it, we size the view itself to the smallest
     * size that covers the card, and the card (the parent frame) clips
     * whatever sticks out. The size keeps the video's aspect ratio, so
     * VideoView adds no letterboxing of its own. Does nothing until the
     * player knows the video's size and the frame has been laid out.
     */
    private fun applyCropToVideoPreview() {
        val player = previewPlayer ?: return
        val frame = binding.previewFrame
        val videoW = try { player.videoWidth } catch (e: IllegalStateException) { 0 }
        val videoH = try { player.videoHeight } catch (e: IllegalStateException) { 0 }
        val frameW = frame.width
        val frameH = frame.height
        if (videoW <= 0 || videoH <= 0 || frameW <= 0 || frameH <= 0) return

        val scaleX = frameW.toFloat() / videoW
        val scaleY = frameH.toFloat() / videoH
        val scale = max(scaleX, scaleY)
        val width = (videoW * scale).roundToInt()
        val height = (videoH * scale).roundToInt()

        val params = binding.previewVideo.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.width != width || params.height != height || params.gravity != Gravity.CENTER) {
            params.width = width
            params.height = height
            params.gravity = Gravity.CENTER
            binding.previewVideo.layoutParams = params
        }
    }

    private fun showVideoPreview(uri: Uri) {
        binding.noVideoText.visibility = View.GONE
        binding.previewVideo.visibility = View.VISIBLE
        binding.previewVideo.setVideoURI(uri)
        binding.previewVideo.setOnPreparedListener { mp ->
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            previewPlayer = mp
            applyCropToVideoPreview()
            binding.previewVideo.start()
        }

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

    override fun onResume() {
        super.onResume()
        selectedVideoUri?.let {
            if (!binding.previewVideo.isPlaying) {
                binding.previewVideo.start()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (binding.previewVideo.isPlaying) {
            binding.previewVideo.pause()
        }
        // previewPlayer is deliberately kept: VideoView reuses the same
        // MediaPlayer when the activity resumes. If VideoView does release its
        // player (surface destroyed), its prepared listener runs again and
        // replaces this reference.
    }
}
