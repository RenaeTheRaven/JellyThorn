package org.jellyfin.mobile.webapp

import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader.AssetsPathHandler
import androidx.webkit.WebViewCompat
import kotlinx.coroutines.launch
import org.jellyfin.mobile.MainViewModel
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.AppPreferences
import org.jellyfin.mobile.bridge.ExternalPlayer
import org.jellyfin.mobile.companion.BottomScreenKeyboard
import org.jellyfin.mobile.companion.BrowseFocus
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.jellyfin.mobile.companion.CompanionKeys
import org.jellyfin.mobile.companion.TextField
import org.jellyfin.mobile.bridge.MediaSegments
import org.jellyfin.mobile.bridge.NativeInterface
import org.jellyfin.mobile.bridge.NativePlayer
import org.jellyfin.mobile.data.entity.ServerEntity
import org.jellyfin.mobile.databinding.FragmentWebviewBinding
import org.jellyfin.mobile.setup.ConnectFragment
import org.jellyfin.mobile.utils.AndroidVersion
import org.jellyfin.mobile.utils.BackPressInterceptor
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.Constants.FRAGMENT_WEB_VIEW_EXTRA_SERVER
import org.jellyfin.mobile.utils.GamepadKeyHandler
import org.jellyfin.mobile.utils.applyDefault
import org.jellyfin.mobile.utils.applyWindowInsetsAsMargins
import org.jellyfin.mobile.utils.dip
import org.jellyfin.mobile.utils.extensions.getParcelableCompat
import org.jellyfin.mobile.utils.extensions.replaceFragment
import org.jellyfin.mobile.utils.fadeIn
import org.jellyfin.mobile.utils.isOutdated
import org.jellyfin.mobile.utils.requestNoBatteryOptimizations
import org.jellyfin.mobile.utils.runOnUiThread
import org.json.JSONException
import org.json.JSONObject
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class WebViewFragment :
    Fragment(),
    BackPressInterceptor,
    GamepadKeyHandler,
    JellyfinWebChromeClient.FileChooserListener {
    val appPreferences: AppPreferences by inject()
    private val mainViewModel: MainViewModel by activityViewModel()
    private val webappFunctionChannel: WebappFunctionChannel by inject()
    private lateinit var assetsPathHandler: AssetsPathHandler
    private lateinit var jellyfinWebViewClient: JellyfinWebViewClient
    private val nativePlayer: NativePlayer by inject()
    private lateinit var externalPlayer: ExternalPlayer
    private val mediaSegments: MediaSegments by inject()

    lateinit var server: ServerEntity
        private set
    private var connected = false
    private val timeoutRunnable = Runnable {
        handleError()
    }
    private val showLoadingContainerRunnable = Runnable {
        webViewBinding?.loadingContainer?.isVisible = true
    }

    // UI
    private var webViewBinding: FragmentWebviewBinding? = null

    // External file access
    private var fileChooserActivityLauncher: ActivityResultLauncher<Intent> = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        fileChooserCallback?.onReceiveValue(FileChooserParams.parseResult(result.resultCode, result.data))
    }
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        server = requireNotNull(requireArguments().getParcelableCompat(FRAGMENT_WEB_VIEW_EXTRA_SERVER)) {
            "Server entity has not been supplied!"
        }

        assetsPathHandler = AssetsPathHandler(requireContext())
        jellyfinWebViewClient = object : JellyfinWebViewClient(
            lifecycleScope,
            server,
            assetsPathHandler,
            mainViewModel,
        ) {
            override fun onConnectedToWebapp() {
                val webViewBinding = webViewBinding ?: return
                val webView = webViewBinding.webView
                webView.removeCallbacks(timeoutRunnable)
                webView.removeCallbacks(showLoadingContainerRunnable)
                connected = true
                runOnUiThread {
                    webViewBinding.loadingContainer.isVisible = false
                    webView.fadeIn()
                }
                requestNoBatteryOptimizations(webViewBinding.root)
            }

            override fun onErrorReceived() {
                handleError()
            }
        }
        externalPlayer = ExternalPlayer(requireContext(), this, requireActivity().activityResultRegistry)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return FragmentWebviewBinding.inflate(inflater, container, false).also { binding ->
            webViewBinding = binding
        }.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val webView = webViewBinding!!.webView

        // Apply window insets
        webView.applyWindowInsetsAsMargins()

        // Setup exclusion rects for gestures
        if (AndroidVersion.isAtLeastQ) {
            @Suppress("MagicNumber")
            webView.doOnNextLayout {
                // Maximum allowed exclusion rect height is 200dp,
                // offsetting 100dp from the center in both directions
                // uses the maximum available space
                val verticalCenter = webView.measuredHeight / 2
                val offset = webView.resources.dip(100)

                // Arbitrary, currently 2x minimum touch target size
                val exclusionWidth = webView.resources.dip(96)

                webView.systemGestureExclusionRects = listOf(
                    Rect(
                        0,
                        verticalCenter - offset,
                        exclusionWidth,
                        verticalCenter + offset,
                    ),
                )
            }
        }

        // Bottom-screen keyboard (must exist before the page loads and asks for it)
        bottomKeyboard = BottomScreenKeyboard(requireActivity(), ::onKeyboardAct)

        // Setup WebView
        webView.initialize()

        webViewBinding!!.useDifferentServerButton.setOnClickListener {
            webView.removeCallbacks(timeoutRunnable)
            webView.stopLoading()
            webViewBinding!!.loadingContainer.isVisible = false
            onSelectServer(error = false)
        }

        // Process JS functions called from other components (e.g. the PlayerActivity)
        lifecycleScope.launch {
            for (function in webappFunctionChannel) {
                webView.evaluateJavascript(function, null)
            }
        }
    }

    override fun onInterceptBackPressed(): Boolean {
        return connected && webappFunctionChannel.goBack()
    }

    /**
     * Jelly5 controls for the web UI (TV layout): D-pad moves, ✕ selects, ○ goes back,
     * L1/R1 switch tabs, L2/R2 jump letters, △ search, □ sort and filter, Options the title's menu.
     * Keys reach jellyfin-web as a plain keyboard, so its own keyboard navigation does the work.
     */
    override fun onGamepadKeyEvent(event: KeyEvent): Boolean {
        val webView = webViewBinding?.webView ?: return false
        if (!connected) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val firstDown = down && event.repeatCount == 0

        // The bottom-screen keyboard takes the controller while it's up;
        // closed over a focused text box, ✕ brings it back.
        bottomKeyboard?.let { keyboard ->
            if (keyboard.isOpen) return keyboard.onGamepadKey(event)
            val select = event.keyCode == KeyEvent.KEYCODE_BUTTON_A || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER
            if (select && textFieldFocused) {
                if (firstDown) webView.evaluateJavascript("window.Jelly5Thor && window.Jelly5Thor.reopenKeyboard()", null)
                return true
            }
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            -> forwardAsKeyboard(webView, event, event.keyCode)
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_DPAD_CENTER,
            -> forwardAsKeyboard(webView, event, KeyEvent.KEYCODE_ENTER)
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                    requireActivity().onBackPressedDispatcher.onBackPressed()
                }
            }
            KeyEvent.KEYCODE_BUTTON_L1 -> if (firstDown) callJelly5("tab(-1)")
            KeyEvent.KEYCODE_BUTTON_R1 -> if (firstDown) callJelly5("tab(1)")
            KeyEvent.KEYCODE_BUTTON_L2 -> if (down) callJelly5("letter(-1)")
            KeyEvent.KEYCODE_BUTTON_R2 -> if (down) callJelly5("letter(1)")
            KeyEvent.KEYCODE_BUTTON_Y -> if (firstDown) callJelly5("search()")
            KeyEvent.KEYCODE_BUTTON_X -> if (firstDown) callJelly5("sortFilter()")
            KeyEvent.KEYCODE_BUTTON_START -> if (firstDown) callJelly5("contextMenu()")
            else -> return false
        }
        return true
    }

    private fun forwardAsKeyboard(webView: WebView, event: KeyEvent, keyCode: Int) {
        if (!webView.hasFocus()) webView.requestFocus()
        // Sent as a keyboard, so Chromium doesn't take it as Gamepad API input
        webView.dispatchKeyEvent(
            KeyEvent(
                event.downTime, event.eventTime, event.action, keyCode, event.repeatCount, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD,
            ),
        )
    }

    private fun callJelly5(call: String) {
        webViewBinding?.webView?.evaluateJavascript("window.Jelly5Thor && window.Jelly5Thor.$call", null)
    }

    // ---------------------------------------------------------------- bottom-screen keyboard

    private var bottomKeyboard: BottomScreenKeyboard? = null

    /** a text box in the page has focus (reported by jelly5.js) */
    @Volatile
    private var textFieldFocused = false

    private val closeKeyboardRunnable = Runnable { if (!textFieldFocused) bottomKeyboard?.close() }

    private val KEYBOARD_CLOSE_DELAY_MS = 150L

    private fun onKeyboardAct(act: CompanionKeys.Act) {
        val webView = webViewBinding?.webView ?: return
        when (act) {
            is CompanionKeys.Act.Type -> callJelly5("type(${JSONObject.quote(act.c.toString())})")
            CompanionKeys.Act.Back -> callJelly5("backspace()")
            CompanionKeys.Act.Enter -> {
                sendKey(webView, KeyEvent.KEYCODE_ENTER)
                bottomKeyboard?.close()
            }
            CompanionKeys.Act.Tab -> sendKey(webView, KeyEvent.KEYCODE_TAB)
            is CompanionKeys.Act.Arrow -> sendKey(
                webView,
                if (act.dir == CompanionKeys.Dir.LEFT) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT,
            )
            CompanionKeys.Act.Close -> bottomKeyboard?.close()
            CompanionKeys.Act.Redraw -> Unit
        }
    }

    private fun sendKey(webView: WebView, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            webView.dispatchKeyEvent(
                KeyEvent(now, now, action, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD),
            )
        }
    }

    private fun parseTextField(json: String): TextField? = try {
        val o = JSONObject(json)
        val enter = when (o.optString("enter").lowercase()) {
            "search" -> "Search"
            "go" -> "Go"
            "next" -> "Next"
            "send" -> "Send"
            "done" -> "Done"
            else -> "Enter"
        }
        TextField(
            label = o.optString("label").trim(),
            value = o.optString("value"),
            password = o.optString("type") == "password",
            enterWord = enter,
            placeholder = o.optString("placeholder"),
        )
    } catch (e: JSONException) {
        null
    }

    /** Called by jelly5.js (on the WebView's JavaBridge thread). */
    inner class CompanionBridge {
        /** A text box got focus; true if the bottom screen takes the typing (the page then asks for no keyboard). */
        @JavascriptInterface
        fun onTextFocus(json: String): Boolean {
            val keyboard = bottomKeyboard ?: return false
            if (!keyboard.isAvailable()) return false
            val field = parseTextField(json) ?: return false
            textFieldFocused = true
            runOnUiThread {
                webViewBinding?.webView?.let { webView ->
                    webView.removeCallbacks(closeKeyboardRunnable)
                    if (keyboard.open(field)) {
                        // in case the system keyboard came up anyway
                        WindowCompat.getInsetsController(requireActivity().window, webView)
                            .hide(WindowInsetsCompat.Type.ime())
                    }
                }
            }
            return true
        }

        @JavascriptInterface
        fun onTextBlur() {
            textFieldFocused = false
            // a short grace period: focus often hops from one box straight to the next
            runOnUiThread { webViewBinding?.webView?.postDelayed(closeKeyboardRunnable, KEYBOARD_CLOSE_DELAY_MS) }
        }

        @JavascriptInterface
        fun onTextChanged(value: String) {
            runOnUiThread { bottomKeyboard?.updateValue(value) }
        }

        /** The title highlighted (or opened) on the top screen, for the bottom screen's details. */
        @JavascriptInterface
        fun onBrowseItem(id: String) {
            val uuid = id.toUUIDOrNull() ?: return
            BrowseFocus.set(uuid)
        }
    }

    override fun onStop() {
        super.onStop()
        // never leave the keyboard on the bottom screen over other apps
        bottomKeyboard?.close()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        bottomKeyboard?.release()
        bottomKeyboard = null
        webViewBinding = null
    }

    private fun WebView.initialize() {
        if (!appPreferences.ignoreWebViewChecks && isOutdated()) { // Check WebView version
            showOutdatedWebViewDialog(this)
            return
        }
        webViewClient = jellyfinWebViewClient
        webChromeClient = JellyfinWebChromeClient(this@WebViewFragment)
        settings.applyDefault()
        addJavascriptInterface(NativeInterface(requireContext()), "NativeInterface")
        addJavascriptInterface(nativePlayer, "NativePlayer")
        addJavascriptInterface(externalPlayer, "ExternalPlayer")
        addJavascriptInterface(mediaSegments, "MediaSegments")
        addJavascriptInterface(CompanionBridge(), "Jelly5Bridge")

        loadUrl("${server.hostname.trimEnd('/')}/")
        postDelayed(timeoutRunnable, Constants.INITIAL_CONNECTION_TIMEOUT)
        postDelayed(showLoadingContainerRunnable, Constants.SHOW_PROGRESS_BAR_DELAY)
    }

    private fun showOutdatedWebViewDialog(webView: WebView) {
        AlertDialog.Builder(requireContext()).apply {
            setTitle(R.string.dialog_web_view_outdated)
            setMessage(R.string.dialog_web_view_outdated_message)
            setCancelable(false)

            val webViewPackage = WebViewCompat.getCurrentWebViewPackage(context)
            if (webViewPackage != null) {
                val marketUri = Uri.Builder().apply {
                    scheme("market")
                    authority("details")
                    appendQueryParameter("id", webViewPackage.packageName)
                }.build()
                val referrerUri = Uri.Builder().apply {
                    scheme("android-app")
                    authority(context.packageName)
                }.build()

                val marketIntent = Intent(Intent.ACTION_VIEW).apply {
                    data = marketUri
                    putExtra(Intent.EXTRA_REFERRER, referrerUri)
                }

                // Only show button if the intent can be resolved
                if (marketIntent.resolveActivity(context.packageManager) != null) {
                    setNegativeButton(R.string.dialog_button_check_for_updates) { _, _ ->
                        startActivity(marketIntent)
                        requireActivity().finishAfterTransition()
                    }
                }
            }
            if (AndroidVersion.isAtLeastN) {
                setPositiveButton(R.string.dialog_button_open_settings) { _, _ ->
                    startActivity(Intent(Settings.ACTION_WEBVIEW_SETTINGS))
                    Toast.makeText(context, R.string.toast_reopen_after_change, Toast.LENGTH_LONG).show()
                    requireActivity().finishAfterTransition()
                }
            }
            setNeutralButton(R.string.dialog_button_ignore) { _, _ ->
                appPreferences.ignoreWebViewChecks = true
                // Re-initialize
                webView.initialize()
            }
        }.show()
    }

    private fun onSelectServer(error: Boolean = false) = runOnUiThread {
        val activity = activity
        if (activity != null && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            val extras = when {
                error -> Bundle().apply {
                    putBoolean(Constants.FRAGMENT_CONNECT_EXTRA_ERROR, true)
                }
                else -> null
            }
            parentFragmentManager.replaceFragment<ConnectFragment>(extras)
        }
    }

    private fun handleError() {
        connected = false
        onSelectServer(error = true)
    }

    override fun onShowFileChooser(intent: Intent, filePathCallback: ValueCallback<Array<Uri>>) {
        fileChooserCallback = filePathCallback
        fileChooserActivityLauncher.launch(intent)
    }
}
