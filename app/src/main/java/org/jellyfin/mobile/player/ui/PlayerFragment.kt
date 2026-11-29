package org.jellyfin.mobile.player.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.OrientationEventListener
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
import android.widget.ImageButton
import androidx.annotation.RequiresApi
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.Player
import org.jellyfin.mobile.companion.NowPlaying
import org.jellyfin.mobile.companion.NowPlayingMenu
import org.jellyfin.mobile.companion.NowPlayingOption
import org.jellyfin.mobile.companion.NowPlayingSource
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.extensions.ticks
import androidx.media3.ui.PlayerView
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.widget.AssSubtitleView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.AppPreferences
import org.jellyfin.mobile.databinding.ExoPlayerControlViewBinding
import org.jellyfin.mobile.databinding.FragmentPlayerBinding
import org.jellyfin.mobile.player.PlayerException
import org.jellyfin.mobile.player.PlayerViewModel
import org.jellyfin.mobile.player.interaction.PlayOptions
import org.jellyfin.mobile.player.interaction.PlayerWebPreferences
import org.jellyfin.mobile.player.ui.playermenuhelper.PlayerMenuHelper
import org.jellyfin.mobile.utils.AndroidVersion
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.Constants.DEFAULT_CONTROLS_TIMEOUT_MS
import org.jellyfin.mobile.utils.Constants.PIP_MAX_RATIONAL
import org.jellyfin.mobile.utils.Constants.PIP_MIN_RATIONAL
import org.jellyfin.mobile.utils.GamepadKeyHandler
import org.jellyfin.mobile.utils.SmartOrientationListener
import org.jellyfin.mobile.utils.brightness
import org.jellyfin.mobile.utils.extensions.aspectRational
import org.jellyfin.mobile.utils.extensions.getParcelableCompat
import org.jellyfin.mobile.utils.extensions.isLandscape
import org.jellyfin.mobile.utils.extensions.keepScreenOn
import org.jellyfin.mobile.utils.toast
import org.jellyfin.sdk.model.api.MediaSegmentDto
import org.jellyfin.sdk.model.api.MediaStream
import org.koin.android.ext.android.inject
import kotlin.math.max
import androidx.media3.ui.R as Media3R

@Suppress("TooManyFunctions")
class PlayerFragment : Fragment(), BackPressInterceptor, GamepadKeyHandler {
    private val appPreferences: AppPreferences by inject()
    private val assHandler: AssHandler by inject()
    private val apiClient: ApiClient by inject()
    private val viewModel: PlayerViewModel by viewModels()
    private var _playerBinding: FragmentPlayerBinding? = null
    private val playerBinding: FragmentPlayerBinding get() = _playerBinding!!
    private val playerView: PlayerView get() = playerBinding.playerView
    private val playerOverlay: View get() = playerBinding.playerOverlay
    private val loadingIndicator: View get() = playerBinding.loadingIndicator
    private var _playerControlsBinding: ExoPlayerControlViewBinding? = null
    private val playerControlsBinding: ExoPlayerControlViewBinding get() = _playerControlsBinding!!
    private val playerControlsView: View get() = playerControlsBinding.root
    private val toolbar: Toolbar get() = playerControlsBinding.toolbar
    private val fullscreenSwitcher: ImageButton get() = playerControlsBinding.fullscreenSwitcher
    private var playerMenus: PlayerMenus? = null

    private lateinit var playerFullscreenHelper: PlayerFullscreenHelper
    lateinit var playerLockScreenHelper: PlayerLockScreenHelper
    lateinit var playerGestureHelper: PlayerGestureHelper

    private val currentVideoStream: MediaStream?
        get() = viewModel.mediaSourceOrNull?.selectedVideoStream

    /**
     * Listener that watches the current device orientation.
     * It makes sure that the orientation sensor can still be used (if enabled)
     * after toggling the orientation through the fullscreen button.
     *
     * If the requestedOrientation was reset directly after setting it in the fullscreenSwitcher click handler,
     * the orientation would get reverted before the user had any chance to rotate the device to the desired position.
     */
    private val orientationListener: OrientationEventListener by lazy { SmartOrientationListener(requireActivity()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val window = requireActivity().window
        playerFullscreenHelper = PlayerFullscreenHelper(window)

        // Observe ViewModel
        viewModel.player.observe(this) { player ->
            playerView.player = player
            // Automatically close fragment, unless we're in PiP mode
            if (player == null && !(AndroidVersion.isAtLeastN && requireActivity().isInPictureInPictureMode)) {
                parentFragmentManager.popBackStack()
            }
        }
        viewModel.playerState.observe(this) { playerState ->
            val isPlaying = viewModel.playerOrNull?.isPlaying == true
            requireActivity().window.keepScreenOn = isPlaying
            loadingIndicator.isVisible = playerState == Player.STATE_BUFFERING
        }
        viewModel.decoderType.observe(this) { type ->
            playerMenus?.updatedSelectedDecoder(type)
        }
        viewModel.error.observe(this) { message ->
            val safeMessage = message.ifEmpty { requireContext().getString(R.string.player_error_unspecific_exception) }
            requireContext().toast(safeMessage)
        }
        viewModel.queueManager.currentMediaSource.observe(this) { mediaSource ->
            if (mediaSource.selectedVideoStream?.isLandscape == false) {
                // For portrait videos, immediately enable fullscreen
                playerFullscreenHelper.enableFullscreen()
            } else if (appPreferences.exoPlayerStartLandscapeVideoInLandscape) {
                // Auto-switch to landscape for landscape videos if enabled
                requireActivity().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            // Update title and player menus
            toolbar.title = mediaSource.getName(requireContext())
            playerMenus?.onQueueItemChanged(mediaSource, viewModel.queueManager.hasNext())
        }

        // Handle fragment arguments, extract playback options and start playback
        lifecycleScope.launch {
            val context = requireContext()
            val playOptions = requireArguments().getParcelableCompat<PlayOptions>(Constants.EXTRA_MEDIA_PLAY_OPTIONS)
            val preferences = requireArguments().getParcelableCompat<PlayerWebPreferences>(Constants.EXTRA_WEB_PREFERENCES)
            if (playOptions == null) {
                context.toast(R.string.player_error_invalid_play_options)
                return@launch
            }
            when (viewModel.queueManager.initializePlaybackQueue(playOptions, preferences)) {
                is PlayerException.InvalidPlayOptions -> context.toast(R.string.player_error_invalid_play_options)
                is PlayerException.NetworkFailure -> context.toast(R.string.player_error_network_failure)
                is PlayerException.UnsupportedContent -> context.toast(R.string.player_error_unsupported_content)
                null -> Unit // success
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _playerBinding = FragmentPlayerBinding.inflate(layoutInflater)
        _playerControlsBinding = ExoPlayerControlViewBinding.bind(playerBinding.root.findViewById(R.id.player_controls))
        return playerBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Insets handling
        ViewCompat.setOnApplyWindowInsetsListener(playerBinding.root) { _, insets ->
            playerFullscreenHelper.onWindowInsetsChanged(insets)

            val systemInsets = when {
                AndroidVersion.isAtLeastR -> insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
                else -> insets.getInsets(WindowInsetsCompat.Type.systemBars())
            }
            if (playerFullscreenHelper.isFullscreen) {
                playerView.setPadding(0)
                playerControlsView.updatePadding(
                    left = max(insets.displayCutout?.safeInsetLeft ?: 0, systemInsets.left),
                    top = max(insets.displayCutout?.safeInsetTop ?: 0, systemInsets.top),
                    right = max(insets.displayCutout?.safeInsetRight ?: 0, systemInsets.right),
                    bottom = max(insets.displayCutout?.safeInsetBottom ?: 0, systemInsets.bottom),
                )
            } else {
                playerView.updatePadding(
                    left = systemInsets.left,
                    top = systemInsets.top,
                    right = systemInsets.right,
                    bottom = systemInsets.bottom,
                )
                playerControlsView.setPadding(0) // Padding is handled by PlayerView
            }
            playerOverlay.updatePadding(
                left = systemInsets.left,
                top = systemInsets.top,
                right = systemInsets.right,
                bottom = systemInsets.bottom,
            )

            // Update fullscreen switcher icon
            val fullscreenDrawable = when {
                playerFullscreenHelper.isFullscreen -> R.drawable.ic_fullscreen_exit_white_32dp
                else -> R.drawable.ic_fullscreen_enter_white_32dp
            }
            fullscreenSwitcher.setImageResource(fullscreenDrawable)

            insets
        }

        // Handle toolbar back button
        toolbar.setNavigationOnClickListener { parentFragmentManager.popBackStack() }

        // Create playback menus
        playerMenus = PlayerMenus(this, playerBinding, playerControlsBinding)

        // Set controller timeout
        suppressControllerAutoHide(false)

        // Disable controller animations
        playerView.setControllerAnimationEnabled(false)

        if (appPreferences.exoPlayerDirectPlayAss) {
            playerView.subtitleView?.apply {
                addView(AssSubtitleView(this.context, assHandler))
            }
        }

        playerLockScreenHelper = PlayerLockScreenHelper(this, playerBinding, orientationListener)
        playerGestureHelper = PlayerGestureHelper(this, playerBinding, playerLockScreenHelper)

        // Handle fullscreen switcher
        fullscreenSwitcher.setOnClickListener {
            toggleFullscreen()
        }

        // Thor: controls for this video on the bottom screen
        NowPlaying.add(nowPlayingSource)
    }

    /** What the bottom-screen Now Playing panel shows and does while this player is up. */
    private val nowPlayingSource = object : NowPlayingSource {
        private val appContext by lazy { requireContext().applicationContext }
        private val player get() = viewModel.playerOrNull
        private val mediaSource get() = viewModel.mediaSourceOrNull
        private val item get() = mediaSource?.item

        override val isVideo = true
        override val isActive get() = player != null
        override val title: String
            get() = item?.let { it.episodeTitle ?: it.name } ?: mediaSource?.getName(appContext).orEmpty()
        override val subtitle: String
            get() {
                val item = item ?: return ""
                val season = item.parentIndexNumber
                val episode = item.indexNumber
                val number = when {
                    item.seriesName == null -> null
                    season != null && episode != null -> "S$season:E$episode"
                    episode != null -> "E$episode"
                    else -> null
                }
                return listOfNotNull(item.seriesName ?: item.productionYear?.toString(), number, item.officialRating)
                    .joinToString("  ·  ")
            }
        override val art: Any?
            get() {
                val item = item ?: return null
                val imageApi = apiClient.imageApi
                item.imageTags?.get(ImageType.PRIMARY)?.let { tag ->
                    return imageApi.getItemImageUrl(item.id, ImageType.PRIMARY, tag = tag, maxWidth = ART_MAX_PX)
                }
                // an episode without its own picture: the show's poster
                val seriesId = item.seriesId ?: return null
                val seriesTag = item.seriesPrimaryImageTag ?: return null
                return imageApi.getItemImageUrl(seriesId, ImageType.PRIMARY, tag = seriesTag, maxWidth = ART_MAX_PX)
            }
        override val artKey get() = mediaSource?.itemId?.toString().orEmpty()
        override val positionMs get() = player?.currentPosition ?: 0L
        override val durationMs: Long
            get() {
                val d = player?.duration ?: C.TIME_UNSET
                return if (d != C.TIME_UNSET && d > 0) d else mediaSource?.runTime?.inWholeMilliseconds ?: 0L
            }
        override val isPlaying get() = player?.playWhenReady == true
        override val isBuffering get() = player?.playbackState == Player.STATE_BUFFERING
        override val canSeek get() = player?.isCurrentMediaItemSeekable == true
        override val hasPrevious = true // rewinds to the start when there's nothing before
        override val hasNext get() = viewModel.queueManager.hasNext()

        override fun playPause() = if (isPlaying) viewModel.pause() else viewModel.play()
        override fun seekTo(positionMs: Long) {
            player?.seekTo(positionMs)
        }
        override fun rewind() = viewModel.rewind()
        override fun fastForward() = viewModel.fastForward()
        override fun previous() = viewModel.skipToPrevious()
        override fun next() = viewModel.skipToNext()
        override fun stop() = viewModel.stop()

        override val chaptersMs: List<Long>
            get() = item?.chapters.orEmpty().map { it.startPositionTicks.ticks.inWholeMilliseconds }
        override val skipLabel: String?
            get() = _playerBinding?.skipSegmentButton?.takeIf { it.isVisible }?.text?.toString()
        override fun skip() {
            _playerBinding?.skipSegmentButton?.takeIf { it.isVisible }?.performClick()
        }

        override val menus: List<NowPlayingMenu>
            get() {
                val menus = playerMenus ?: return emptyList()
                return listOfNotNull(
                    NowPlayingMenu.AUDIO.takeIf { menus.hasAudioChoice },
                    NowPlayingMenu.SUBTITLES.takeIf { menus.hasSubtitles },
                    NowPlayingMenu.SPEED,
                )
            }
        override fun options(menu: NowPlayingMenu): List<NowPlayingOption> {
            val menus = playerMenus ?: return emptyList()
            return when (menu) {
                NowPlayingMenu.AUDIO -> menus.audioOptions()
                NowPlayingMenu.SUBTITLES -> menus.subtitleOptions()
                NowPlayingMenu.SPEED -> menus.speedOptions()
            }
        }
        override fun choose(menu: NowPlayingMenu, id: Int) {
            val menus = playerMenus ?: return
            when (menu) {
                NowPlayingMenu.AUDIO -> menus.chooseAudio(id)
                NowPlayingMenu.SUBTITLES -> menus.chooseSubtitle(id)
                NowPlayingMenu.SPEED -> menus.chooseSpeed(id)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        orientationListener.enable()
    }

    override fun onResume() {
        super.onResume()

        // When returning from another app, fullscreen mode for landscape orientation has to be set again
        if (isLandscape()) {
            playerFullscreenHelper.enableFullscreen()
        }

        // If playback ended during picture in picture we'll return to the main app when PiP is closed
        if (viewModel.playerOrNull == null) {
            parentFragmentManager.popBackStack()
        }
    }

    /**
     * Handle current orientation and update fullscreen state and switcher icon
     */
    private fun updateFullscreenState(configuration: Configuration) {
        // Do not handle any orientation changes while being in Picture-in-Picture mode
        if (AndroidVersion.isAtLeastN && activity?.isInPictureInPictureMode == true) {
            return
        }

        when {
            isLandscape(configuration) -> {
                // Landscape orientation is always fullscreen
                playerFullscreenHelper.enableFullscreen()
            }
            currentVideoStream?.isLandscape != false -> {
                // Disable fullscreen for landscape video in portrait orientation
                playerFullscreenHelper.disableFullscreen()
            }
        }
    }

    /**
     * Toggle fullscreen.
     *
     * If playing a portrait video, this just hides the status and navigation bars.
     * For landscape videos, additionally the screen gets rotated.
     */
    private fun toggleFullscreen() {
        val videoTrack = currentVideoStream
        if (videoTrack == null || videoTrack.isLandscape) {
            val current = resources.configuration.orientation
            requireActivity().requestedOrientation = when (current) {
                Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            // No need to call playerFullscreenHelper in this case,
            // since the configuration change triggers updateFullscreenState,
            // which does it for us.
        } else {
            playerFullscreenHelper.toggleFullscreen()
        }
    }

    /**
     * If true, the player controls will show indefinitely
     */
    fun suppressControllerAutoHide(suppress: Boolean) {
        playerView.controllerShowTimeoutMs = if (suppress) -1 else DEFAULT_CONTROLS_TIMEOUT_MS
    }

    fun isLandscape(configuration: Configuration = resources.configuration) =
        configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    fun onRewind() = viewModel.rewind()

    fun onFastForward() = viewModel.fastForward()

    fun onSeekByOffset(offsetMs: Long) = viewModel.seekByOffset(offsetMs)

    fun onPreviousChapter() = viewModel.previousChapter()

    fun onNextChapter() = viewModel.nextChapter()

    /**
     * @param callback called if track selection was successful and UI needs to be updated
     */
    fun onAudioTrackSelected(index: Int, callback: TrackSelectionCallback): Job = lifecycleScope.launch {
        if (viewModel.trackSelectionHelper.selectAudioTrack(index)) {
            callback.onTrackSelected(true)
        }
    }

    /**
     * @param callback called if track selection was successful and UI needs to be updated
     */
    fun onSubtitleSelected(index: Int, callback: TrackSelectionCallback): Job = lifecycleScope.launch {
        if (viewModel.trackSelectionHelper.selectSubtitleTrack(index)) {
            callback.onTrackSelected(true)
        }
    }

    /**
     * Toggle subtitles, selecting the first by [MediaStream.index] if there are multiple.
     *
     * @return true if subtitles are enabled now, false if not
     */
    fun toggleSubtitles(callback: TrackSelectionCallback) = lifecycleScope.launch {
        callback.onTrackSelected(viewModel.trackSelectionHelper.toggleSubtitles())
    }

    fun onBitrateChanged(bitrate: Int?, callback: TrackSelectionCallback) = lifecycleScope.launch {
        callback.onTrackSelected(viewModel.changeBitrate(bitrate))
    }

    /**
     * @return true if the playback speed was changed
     */
    fun onSpeedSelected(speed: Float): Boolean {
        return viewModel.setPlaybackSpeed(speed)
    }

    fun onPressSpeedUp(isPressing: Boolean): Boolean {
        return viewModel.setPressSpeedUp(isPressing, Constants.HOLD_SPEEDUP_MULTIPLIER)
    }

    fun onDecoderSelected(type: DecoderType) {
        viewModel.updateDecoderType(type)
    }

    fun onSkipToPrevious() {
        viewModel.skipToPrevious()
    }

    fun onSkipToNext() {
        viewModel.skipToNext()
    }

    fun onSkipMediaSegment(mediaSegmentDto: MediaSegmentDto?) {
        viewModel.skipMediaSegment(mediaSegmentDto)
    }

    fun onPopupDismissed() {
        if (!AndroidVersion.isAtLeastR) {
            updateFullscreenState(resources.configuration)
        }
    }

    fun onUserLeaveHint() {
        if (AndroidVersion.isAtLeastN && viewModel.playerOrNull != null) {
            requireActivity().enterPictureInPicture()
        }
    }

    @Suppress("NestedBlockDepth")
    @RequiresApi(Build.VERSION_CODES.N)
    private fun Activity.enterPictureInPicture() {
        if (AndroidVersion.isAtLeastO) {
            val params = PictureInPictureParams.Builder().apply {
                val aspectRational = currentVideoStream?.aspectRational?.let { aspectRational ->
                    when {
                        aspectRational < PIP_MIN_RATIONAL -> PIP_MIN_RATIONAL
                        aspectRational > PIP_MAX_RATIONAL -> PIP_MAX_RATIONAL
                        else -> aspectRational
                    }
                }
                setAspectRatio(aspectRational)
                val contentFrame: View = playerView.findViewById(Media3R.id.exo_content_frame)
                val contentRect = with(contentFrame) {
                    val (x, y) = intArrayOf(0, 0).also(::getLocationInWindow)
                    Rect(x, y, x + width, y + height)
                }
                setSourceRectHint(contentRect)
            }.build()
            enterPictureInPictureMode(params)
        } else {
            @Suppress("DEPRECATION")
            enterPictureInPictureMode()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        playerView.useController = !isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            playerMenus?.dismissPlaybackInfo()
            playerLockScreenHelper.hideUnlockButton()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Handler(Looper.getMainLooper()).post {
            if (!isAdded) return@post

            updateFullscreenState(newConfig)
            playerGestureHelper.handleConfiguration(newConfig)
        }
    }

    override fun onStop() {
        super.onStop()
        orientationListener.disable()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        NowPlaying.remove(nowPlayingSource)
        // Detach player from PlayerView
        playerView.player = null

        // Set binding references to null
        _playerBinding = null
        _playerControlsBinding = null
        playerMenus = null
    }

    override fun onDestroy() {
        super.onDestroy()
        with(requireActivity()) {
            // Reset screen orientation
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            playerFullscreenHelper.disableFullscreen()
            // Reset screen brightness
            window.brightness = BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** Keys whose press this fragment took, so their release is taken too. */
    private val consumedGamepadKeys = HashSet<Int>()

    /**
     * Jelly5's player controls:
     * ✕ play/pause (with the controls up: press the focused button; on "Skip intro": skip),
     * ○ hide the controls, then leave, D-pad shows the controls and left/right seeks 10 s,
     * L1/R1 previous/next chapter, L2/R2 rewind/fast forward (faster while held),
     * □ audio, △ subtitles, Options/Share the controls, L3 playback info.
     */
    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    override fun onGamepadKeyEvent(event: KeyEvent): Boolean {
        if (_playerBinding == null) return false
        if (AndroidVersion.isAtLeastN && requireActivity().isInPictureInPictureMode) return false
        val keyCode = event.keyCode
        if (keyCode !in GAMEPAD_PLAYER_KEYS) return false

        if (event.action == KeyEvent.ACTION_UP) return consumedGamepadKeys.remove(keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val firstDown = event.repeatCount == 0

        // Locked screen: ✕ unlocks, ○ still leaves, the rest just shows the unlock button
        if (playerLockScreenHelper.isLocked) {
            when (keyCode) {
                KeyEvent.KEYCODE_BUTTON_B -> return false
                KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> if (firstDown) playerLockScreenHelper.unlockScreen()
                else -> if (firstDown) playerLockScreenHelper.peekUnlockButton()
            }
            consumedGamepadKeys.add(keyCode)
            return true
        }

        val controlsVisible = playerView.isControllerFullyVisible
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> {
                if (controlsVisible) return false // the focused button takes it
                if (firstDown) {
                    val skipButton = playerBinding.skipSegmentButton
                    if (skipButton.isVisible) skipButton.performClick() else togglePlayPause()
                }
            }
            KeyEvent.KEYCODE_BUTTON_B -> if (firstDown) {
                if (controlsVisible) {
                    playerView.hideController()
                } else {
                    requireActivity().onBackPressedDispatcher.onBackPressed()
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (controlsVisible) return false // moves focus in the controls
                val offset = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -DPAD_SEEK_MS else DPAD_SEEK_MS
                playerGestureHelper.showKeySeek(offset)
                viewModel.seekByOffset(offset)
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (controlsVisible) return false
                if (firstDown) playerView.showController()
            }
            KeyEvent.KEYCODE_BUTTON_L1 -> if (firstDown) viewModel.previousChapter()
            KeyEvent.KEYCODE_BUTTON_R1 -> if (firstDown) viewModel.nextChapter()
            KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2 -> {
                // Held: steps grow from 10 s up to 60 s
                val step = DPAD_SEEK_MS * (1 + event.repeatCount / TRIGGER_ACCELERATION_REPEATS).coerceAtMost(TRIGGER_MAX_MULTIPLIER)
                val offset = if (keyCode == KeyEvent.KEYCODE_BUTTON_L2) -step else step
                playerGestureHelper.showKeySeek(offset)
                viewModel.seekByOffset(offset)
            }
            KeyEvent.KEYCODE_BUTTON_X -> if (firstDown) withControls { playerMenus?.openAudioMenu() }
            KeyEvent.KEYCODE_BUTTON_Y -> if (firstDown) withControls { playerMenus?.openSubtitlesMenu() }
            KeyEvent.KEYCODE_BUTTON_THUMBL -> if (firstDown) withControls { playerMenus?.togglePlaybackInfo() }
            KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_SELECT -> if (firstDown) {
                if (controlsVisible) playerView.hideController() else playerView.showController()
            }
        }
        consumedGamepadKeys.add(keyCode)
        return true
    }

    private fun togglePlayPause() {
        val player = viewModel.playerOrNull ?: return
        if (player.isPlaying) viewModel.pause() else viewModel.play()
    }

    /** Menus hang off the control buttons, so the controls have to be laid out first. */
    private fun withControls(action: () -> Unit) {
        if (playerView.isControllerFullyVisible) {
            action()
        } else {
            playerView.showController()
            playerView.post { if (_playerBinding != null) action() }
        }
    }

    fun setPlayerMenuHelper(menuHelper: PlayerMenuHelper) {
        viewModel.setPlayerMenuHelper(menuHelper)
    }

    companion object {
        private const val DPAD_SEEK_MS = 10_000L
        private const val ART_MAX_PX = 800
        private const val TRIGGER_ACCELERATION_REPEATS = 4
        private const val TRIGGER_MAX_MULTIPLIER = 6

        private val GAMEPAD_PLAYER_KEYS = setOf(
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
        )
    }
}
