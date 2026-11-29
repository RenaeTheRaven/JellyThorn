/*
 * What is playing, for the bottom-screen Now Playing panel: the native video player and the web
 * player's media session (music) both offer a NowPlayingSource while they have something loaded.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** A choice in one of the player's menus (audio track, subtitles, speed). */
data class NowPlayingOption(val id: Int, val title: String, val checked: Boolean)

enum class NowPlayingMenu(val title: String) {
    AUDIO("Audio"),
    SUBTITLES("Subtitles"),
    SPEED("Speed"),
}

/** Read and driven on the main thread, several times a second while the panel is up. */
interface NowPlayingSource {
    val isVideo: Boolean

    /** something is loaded (playing, paused or buffering) */
    val isActive: Boolean
    val title: String
    val subtitle: String

    /** a Bitmap, or anything Coil loads (Uri, URL); null for none */
    val art: Any?

    /** changes when [art] does */
    val artKey: String
    val positionMs: Long
    val durationMs: Long
    val isPlaying: Boolean
    val isBuffering: Boolean
    val canSeek: Boolean
    val hasPrevious: Boolean
    val hasNext: Boolean

    fun playPause()
    fun seekTo(positionMs: Long)
    fun rewind()
    fun fastForward()
    fun previous()
    fun next()
    fun stop()

    /** chapter start positions, for marks on the progress bar */
    val chaptersMs: List<Long> get() = emptyList()

    /** the player's "Skip intro" style button, when it shows */
    val skipLabel: String? get() = null
    fun skip() = Unit

    val menus: List<NowPlayingMenu> get() = emptyList()
    fun options(menu: NowPlayingMenu): List<NowPlayingOption> = emptyList()
    fun choose(menu: NowPlayingMenu, id: Int) = Unit
}

object NowPlaying {
    private val sources = MutableStateFlow<List<NowPlayingSource>>(emptyList())

    /** The video player if it's up, otherwise the newest source. */
    val current: Flow<NowPlayingSource?> = sources
        .map { list -> list.lastOrNull { it.isVideo } ?: list.lastOrNull() }
        .distinctUntilChanged()

    fun add(source: NowPlayingSource) = sources.update { if (source in it) it else it + source }

    fun remove(source: NowPlayingSource) = sources.update { it - source }
}

/** A framework media session, such as the web player's (music, or web video). */
class MediaSessionNowPlayingSource(context: Context, token: MediaSession.Token) : NowPlayingSource {
    private val controller = MediaController(context.applicationContext, token)
    private val metadata: MediaMetadata? get() = controller.metadata
    private val state: PlaybackState? get() = controller.playbackState
    private fun has(action: Long) = ((state?.actions ?: 0L) and action) != 0L

    override val isVideo = false
    override val isActive: Boolean
        get() = when (state?.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING -> true
            else -> false
        }
    override val title: String get() = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
    override val subtitle: String
        get() = listOfNotNull(
            metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM),
        ).filter { it.isNotBlank() }.joinToString("  ·  ")
    override val art: Any?
        get() = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI)
    override val artKey: String
        get() = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty() +
            (metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)?.generationId ?: "")
    override val durationMs: Long get() = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0
    override val positionMs: Long
        get() {
            val s = state ?: return 0
            if (s.position < 0) return 0
            var pos = s.position
            if (s.state == PlaybackState.STATE_PLAYING) {
                pos += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
            }
            val d = durationMs
            return if (d > 0) pos.coerceIn(0, d) else pos
        }
    override val isPlaying: Boolean get() = state?.state == PlaybackState.STATE_PLAYING
    override val isBuffering: Boolean get() = state?.state == PlaybackState.STATE_BUFFERING
    override val canSeek: Boolean get() = has(PlaybackState.ACTION_SEEK_TO)
    override val hasPrevious: Boolean get() = has(PlaybackState.ACTION_SKIP_TO_PREVIOUS)
    override val hasNext: Boolean get() = has(PlaybackState.ACTION_SKIP_TO_NEXT)

    private val controls get() = controller.transportControls
    override fun playPause() = if (isPlaying) controls.pause() else controls.play()
    override fun seekTo(positionMs: Long) = controls.seekTo(positionMs)
    override fun rewind() = controls.rewind()
    override fun fastForward() = controls.fastForward()
    override fun previous() = controls.skipToPrevious()
    override fun next() = controls.skipToNext()
    override fun stop() = controls.stop()
}
