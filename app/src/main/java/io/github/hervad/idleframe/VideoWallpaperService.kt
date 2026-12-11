// Modified from codeg0blin/video-live-wallpaper v1.3.0 (Apache-2.0). See CHANGES.md.
package io.github.hervad.idleframe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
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
 *
 * When the player fails, or starts without the picture moving, the engine
 * prepares a new one after a short wait, a few times at most, and tries afresh
 * the next time the wallpaper is shown. The saved selection is never deleted
 * here: only the user changes it, in the settings screen.
 */
class VideoWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = VideoEngine()

    inner class VideoEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {

        private var mediaPlayer: MediaPlayer? = null
        private var prefs: SharedPreferences? = null
        private var visible = false

        // Failures in a row: player errors, failed preparations and starts after
        // which the picture did not move. It limits the retries, and goes back
        // to zero when playback is seen to move, when the wallpaper is shown
        // again, and when the surface or the selection is new.
        private var failures = 0

        private val handler = Handler(Looper.getMainLooper())
        private val retryPrepare = Runnable { currentHolder?.let { preparePlayer(it) } }

        // The playback position right after the last start(), and the two looks
        // at it that follow. See checkProgress().
        private var positionAtStart = 0
        private val progressCheck = Runnable { checkProgress(lastLook = false) }
        private val progressRecheck = Runnable { checkProgress(lastLook = true) }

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
            failures = 0
            // A hidden preview gets its player when it becomes visible.
            if (isPreview && !visible) return
            preparePlayer(holder)
        }

        override fun onVisibilityChanged(isVisible: Boolean) {
            visible = isVisible
            if (isVisible) startListening() else stopListening()
            if (isPreview && !isVisible) {
                // The preview in the system's wallpaper picker gives its decoder back
                // while hidden, so it never holds a second one next to the wallpaper
                // itself. The real wallpaper keeps its decoder, paused, so that it
                // resumes at once.
                releasePlayer()
            } else if (isVisible && mediaPlayer == null) {
                // No player: a preview that was hidden, or a wallpaper whose player
                // failed. Being shown again is the moment to try afresh.
                failures = 0
                currentHolder?.let { preparePlayer(it) }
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
            handler.removeCallbacks(retryPrepare)
            releasePlayer()
        }

        override fun onDestroy() {
            super.onDestroy()
            stopListening()
            prefs?.unregisterOnSharedPreferenceChangeListener(this)
            handler.removeCallbacks(retryPrepare)
            releasePlayer()
        }

        /**
         * Called whenever any SharedPreference changes, including writes from
         * MainActivity when the user picks a new video.
         */
        override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
            val holder = currentHolder ?: return
            if (key != PREF_VIDEO_URI) return
            if (isPreview && !visible) return
            failures = 0
            preparePlayer(holder)
        }

        private fun preparePlayer(holder: SurfaceHolder) {
            handler.removeCallbacks(retryPrepare)
            releasePlayer()

            val uriString = prefs?.getString(PREF_VIDEO_URI, null)
            if (uriString.isNullOrBlank()) return
            val uri = try {
                Uri.parse(uriString)
            } catch (e: Exception) {
                Log.e(TAG, "The saved link could not be read: ${e.javaClass.simpleName}")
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
                Log.e(TAG, "Could not check the read permission: ${e.javaClass.simpleName}")
                false
            }
            if (!stillGranted) {
                // Nothing to retry until something changes. The selection stays,
                // and the next time the wallpaper is shown this is checked again.
                Log.w(TAG, "No read permission for the saved video")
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
                    // A player is unusable after any error, whatever the cause: a
                    // broken file, or a media service that restarted. The cause
                    // cannot be told from the code, so every error is handled the
                    // same way, and none of them deletes the saved selection.
                    retryLater()
                    true
                }
                player.prepareAsync()
                mediaPlayer = player
            } catch (e: Exception) {
                // For example the file was moved or deleted. Only the kind of
                // exception is logged: its message can contain the file's link.
                Log.e(TAG, "Could not prepare the player: ${e.javaClass.simpleName}")
                retryLater()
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
                    positionAtStart = player.currentPosition
                    handler.postDelayed(progressCheck, PROGRESS_CHECK_DELAY_MS)
                } else if (!shouldPlay && started) {
                    player.pause()
                    started = false
                    cancelProgressCheck()
                }
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Could not start or pause the player: ${e.javaClass.simpleName}")
            }
        }

        /**
         * Looks whether playback has moved since the last start().
         *
         * A player can report that it is playing, raise no error, and still
         * deliver no frames; that happened once on a Pixel 9a during testing.
         * Nothing else would notice, so about a second after every start the
         * playback position is compared with the one at the start. If it is
         * the same, a second look follows shortly after, so that a clip which
         * happened to loop back to the very same position is not mistaken for
         * a stall. Still the same: the player is replaced.
         */
        private fun checkProgress(lastLook: Boolean) {
            val player = mediaPlayer ?: return
            if (!started) return
            val moved = try {
                player.currentPosition != positionAtStart
            } catch (e: IllegalStateException) {
                false
            }
            when {
                moved -> failures = 0
                !lastLook -> handler.postDelayed(progressRecheck, PROGRESS_RECHECK_DELAY_MS)
                else -> {
                    Log.w(TAG, "Playback did not move after start")
                    retryLater()
                }
            }
        }

        private fun cancelProgressCheck() {
            handler.removeCallbacks(progressCheck)
            handler.removeCallbacks(progressRecheck)
        }

        /**
         * Gives up the current player and prepares a new one after a wait that
         * grows with each failure in a row. After [MAX_RETRIES] it stops; the
         * next time the wallpaper is shown, it starts over.
         */
        private fun retryLater() {
            releasePlayer()
            failures++
            if (failures > MAX_RETRIES) {
                Log.e(TAG, "Gave up after $MAX_RETRIES retries; trying again when the wallpaper is next shown")
                return
            }
            Log.w(TAG, "Preparing the player again ($failures/$MAX_RETRIES)")
            handler.postDelayed(retryPrepare, RETRY_DELAY_MS * failures)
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
            cancelProgressCheck()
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

    // Logging rule for this app: never pass an exception object or a file link to Log.
    // An exception's message can contain the link of the user's file, and the system log
    // can be read by other tools. Log the kind of exception instead. scripts/check.sh
    // enforces this.
    companion object {
        private const val TAG = "VideoWallpaperService"
        private const val MAX_RETRIES = 3
        private const val RETRY_DELAY_MS = 1_000L
        private const val PROGRESS_CHECK_DELAY_MS = 1_000L
        private const val PROGRESS_RECHECK_DELAY_MS = 400L
        private const val PREFS_NAME = "settings"
        const val PREF_VIDEO_URI = "selected_video_uri"

        /** The app's one settings file, shared by the settings screen and the wallpaper engines. */
        fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
}
