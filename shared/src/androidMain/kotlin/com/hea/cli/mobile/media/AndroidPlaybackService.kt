package com.hea.cli.mobile.media

import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Application implements this bridge; it returns only the active account's player. */
interface AndroidMediaHost { fun activePlayback(): AndroidPlayback? }

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class AndroidPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val packages = packageManager.getPackagesForUid(controllerInfo.uid).orEmpty()
        val trusted = controllerInfo.isTrusted ||
            controllerInfo.uid == android.os.Process.myUid() ||
            controllerInfo.uid == android.os.Process.SYSTEM_UID ||
            packages.any { it == packageName }
        if (!trusted) return null
        val playback = (application as? AndroidMediaHost)?.activePlayback()
        if (playback == null) {
            // Account logout/switch can happen while a system controller still
            // asks for the session. Do not leave the previous account's player
            // reachable through that controller.
            session?.release()
            session = null
            return null
        }
        val player = try {
            playback.nativePlayer()
        } catch (_: IllegalStateException) {
            session?.release()
            session = null
            return null
        }
        if (session?.player !== player) { session?.release(); session = MediaSession.Builder(this, player).build() }
        return session
    }
    override fun onDestroy() { session?.release(); session = null; super.onDestroy() }
}
