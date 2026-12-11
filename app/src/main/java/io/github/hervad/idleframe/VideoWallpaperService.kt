// Modified from codeg0blin/video-live-wallpaper v1.3.0 (Apache-2.0). See CHANGES.md.
package io.github.hervad.idleframe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.SurfaceHolder

/**
 * Renders the user's chosen video as a looping live wallpaper.
 *
 * Android creates a new Engine instance per surface that needs the wallpaper
 * (home screen, lock screen, or both — depending on OEM/launcher behavior),
 * so each Engine owns its own MediaPlayer to avoid cross-talk between them.
 *
 * The decoder writes straight onto the wallpaper's surface, and Android's own
 * crop scaling mode makes the picture fill the screen. Nothing is drawn by
 * this app, and everything in this file runs on the main thread.
 *
 * Whether the video plays is decided by [PlaybackRule] alone: the wallpaper
 * must be visible, Battery Saver off and the phone not hot. The engine listens
 * for Battery Saver and thermal changes only while it is visible, so nothing
 * wakes the app while the wallpaper is hidden.
 */
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private var mediaPlayer: MediaPlayer? = null
        private var prefs: SharedPreferences? = null
        private var visible = false

        // Counts consecutive prepare attempts that ended in a "transient"
        // error in a row, so a genuinely broken source (not just a one-off
        // state-machine hiccup) can't retry forever and spin the CPU.
        private var consecutiveErrorRetries = 0

        // True once the current player has reported that it is prepared. start()
        // and pause() are errors before that (MediaPlayer error -38), so
        // updatePlayback() does nothing until then.
        private var prepared = false

        // Whether this engine has started the player, kept independently of
        // MediaPlayer.isPlaying(), which upstream observed to lag behind the
        // real state closely enough for two back-to-back calls to both read
        // "not playing" and both call start().
        private var started = false

        // The state PlaybackRule decides on, besides `visible`. Read once when
        // the wallpaper becomes visible and kept current by the two listeners
        // below, which are registered only while it is visible.
        private var batterySaver = false
        private var thermalStatus = PowerManager.THERMAL_STATUS_NONE
        private var listening = false
        private lateinit var powerManager: PowerManager

        private val batterySaverReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                batterySaver = powerManager.isPowerSaveMode
                updatePlayback()
            }
        }

        private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
            thermalStatus = status
            updatePlayback()
        }

        // Kept so the pref listener can trigger a re-prepare with the
        // correct surface without waiting for the next onSurfaceCreated.
        private var currentHolder: SurfaceHolder? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            powerManager = getSystemService(PowerManager::class.java)
            prefs = prefs(this@VideoWallpaperService)
            prefs?.registerOnSharedPreferenceChangeListener(this)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            currentHolder = holder
            consecutiveErrorRetries = 0
            // A hidden preview gets its player when it becomes visible.
            if (isPreview && !visible) return
            preparePlayer(holder)
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (isVisible) startListening() else stopListening()
            if (isPreview) {
                // The preview in the system's wallpaper picker gives its decoder back
                // while hidden, so it never holds a second one next to the wallpaper
                // itself. The real wallpaper keeps its decoder, paused, so that it
                // resumes at once.
                if (!isVisible) {
                    releasePlayer()
                } else if (mediaPlayer == null) {
                    currentHolder?.let { preparePlayer(it) }
                }
            }
            // Start and pause only through updatePlayback(), never directly.
            updatePlayback()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            currentHolder = holder
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            super.onSurfaceDestroyed(holder)
            currentHolder = null
            releasePlayer()
        }

        override fun onDestroy() {
            super.onDestroy()
            stopListening()
            prefs?.unregisterOnSharedPreferenceChangeListener(this)
            releasePlayer()
        }

        /**
         * Called whenever any SharedPreference changes, including writes from
         * MainActivity when the user picks a new video.
         */
        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            val holder = currentHolder ?: return
            if (key == PREF_VIDEO_URI) preparePlayer(holder)
        }

        private fun preparePlayer(holder: SurfaceHolder) {
            releasePlayer()

            val uriString = prefs?.getString(PREF_VIDEO_URI, null)
            if (uriString.isNullOrBlank()) return
            val uri = try {
                Uri.parse(uriString)
            } catch (e: Exception) {
                Log.e(TAG, "Stored video URI was malformed", e)
                return
            }
            // Confirm we still hold read permission before touching MediaPlayer.
            // Permission can be revoked out from under us at any time (user
            // action in system settings, storage change, etc.), and without
            // this check a revoked URI fails silently deep inside setDataSource
            // with no way for the user to tell why their wallpaper went blank.
            val stillGranted = try {
                applicationContext.contentResolver.persistedUriPermissions.any {
                    it.uri == uri && it.isReadPermission
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to check persisted URI permissions", e)
                false
            }
            if (!stillGranted) {
                Log.w(TAG, "Lost read permission for stored video URI — clearing selection")
                prefs?.edit()?.remove(PREF_VIDEO_URI)?.apply()
                return
            }

            if (GifFiles.looksLikeGif(applicationContext.contentResolver, uri)) {
                // GIFs are no longer decoded while the wallpaper runs. They return
                // as a one-time conversion to video when the file is chosen.
                Log.w(TAG, "The saved selection is a GIF, which this version does not play")
                return
            }

            try {
                val player = MediaPlayer()
                player.setDataSource(applicationContext, uri)
                // The decoder's frames go straight to the wallpaper surface, and
                // the crop scaling mode scales them to cover it, cutting off
                // whatever sticks out (a centre crop). Measured on a Pixel 9a:
                // correct for clips that are stored upright. A clip that is
                // stored sideways with a rotation flag comes out distorted,
                // because the crop is computed from the size before rotation.
                player.setSurface(holder.surface)
                player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                player.isLooping = true
                player.setVolume(0f, 0f) // wallpapers should be silent
                player.setOnPreparedListener {
                    // A callback from a player that was released meanwhile is ignored.
                    if (mediaPlayer !== player) return@setOnPreparedListener
                    consecutiveErrorRetries = 0
                    prepared = true
                    if (!PlaybackRule.shouldPlay(visible, batterySaver, thermalStatus)) {
                        // A new surface is black until a frame is drawn. When playback is
                        // not allowed right now, one seek to the start puts the first
                        // frame up, so a paused wallpaper shows a picture.
                        player.seekTo(0)
                    }
                    updatePlayback()
                }
                player.setOnErrorListener { _, what, extra ->
                    if (mediaPlayer !== player) return@setOnErrorListener true
                    Log.e(TAG, "MediaPlayer error: what=$what extra=$extra")
                    // The player is unusable after any error — it's stuck in
                    // MEDIA_PLAYER_STATE_ERROR and further start()/pause() calls
                    // against it (e.g. from a later onVisibilityChanged) will just
                    // keep re-triggering the same error in a loop. Release it and
                    // clear the reference immediately so nothing else can touch
                    // this broken instance; only preparePlayer() (triggered here
                    // for the source-error case, or by the next onSurfaceCreated/
                    // pref change) creates a new, working one.
                    releasePlayer()
                    // Not every MediaPlayer error means the file itself is bad —
                    // state-machine hiccups (e.g. what=-38, MEDIA_ERROR_UNSUPPORTED
                    // from an out-of-order start/pause call) are transient and a
                    // fresh preparePlayer() call will recover fine. Only clear the
                    // stored selection for errors that mean the source itself is
                    // unusable, so we don't wipe a perfectly good video over a
                    // one-off playback glitch.
                    if (what == MediaPlayer.MEDIA_ERROR_UNKNOWN || what == -38) {
                        consecutiveErrorRetries++
                        if (consecutiveErrorRetries <= MAX_CONSECUTIVE_ERROR_RETRIES) {
                            Log.w(TAG, "Transient MediaPlayer error — retrying prepare " +
                                    "($consecutiveErrorRetries/$MAX_CONSECUTIVE_ERROR_RETRIES), selection kept")
                            currentHolder?.let { preparePlayer(it) }
                        } else {
                            Log.e(TAG, "Gave up after $MAX_CONSECUTIVE_ERROR_RETRIES consecutive " +
                                    "errors — leaving selection intact but not retrying further")
                        }
                    } else {
                        prefs?.edit()?.remove(PREF_VIDEO_URI)?.apply()
                    }
                    true
                }
                player.prepareAsync()
                mediaPlayer = player
            } catch (e: Exception) {
                Log.e(TAG, "Failed to prepare video wallpaper", e)
                prefs?.edit()?.remove(PREF_VIDEO_URI)?.apply()
            }
        }

        /**
         * The only place that starts or pauses the player. It asks [PlaybackRule]
         * and moves the player to that state if it is not there already, so it is
         * safe to call at any time, repeatedly and in any order. It does nothing
         * until the player is prepared; the prepared listener calls it again then.
         */
        private fun updatePlayback() {
            val player = mediaPlayer ?: return
            if (!prepared) return
            val shouldPlay = PlaybackRule.shouldPlay(visible, batterySaver, thermalStatus)
            try {
                if (shouldPlay && !started) {
                    player.start()
                    started = true
                } else if (!shouldPlay && started) {
                    player.pause()
                    started = false
                }
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Could not start or pause the player", e)
            }
        }

        /**
         * Reads Battery Saver and the thermal status once and follows their
         * changes from then on. Called when the wallpaper becomes visible.
         */
        private fun startListening() {
            if (listening) return
            batterySaver = powerManager.isPowerSaveMode
            thermalStatus = powerManager.currentThermalStatus
            // Only Android itself can send this broadcast; no other app has to reach the receiver.
            registerReceiver(
                batterySaverReceiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                Context.RECEIVER_NOT_EXPORTED
            )
            powerManager.addThermalStatusListener(mainExecutor, thermalListener)
            listening = true
        }

        /** Stops following them. Called when the wallpaper is hidden or the engine ends. */
        private fun stopListening() {
            if (!listening) return
            unregisterReceiver(batterySaverReceiver)
            powerManager.removeThermalStatusListener(thermalListener)
            listening = false
        }

        private fun releasePlayer() {
            mediaPlayer?.let {
                try {
                    if (it.isPlaying) it.stop()
                } catch (e: IllegalStateException) {
                    // already stopped/released — safe to ignore
                }
                it.release()
            }
            mediaPlayer = null
            prepared = false
            started = false
        }
    }

    companion object {
        private const val TAG = "VideoWallpaperService"
        private const val MAX_CONSECUTIVE_ERROR_RETRIES = 3
        private const val PREFS_NAME = "settings"
        const val PREF_VIDEO_URI = "selected_video_uri"

        /** The app's one settings file, shared by the settings screen and the wallpaper engines. */
        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
