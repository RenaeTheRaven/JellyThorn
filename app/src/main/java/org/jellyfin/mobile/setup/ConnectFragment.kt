package org.jellyfin.mobile.setup

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import org.jellyfin.mobile.MainViewModel
import org.jellyfin.mobile.companion.LocalCompanionKeyboard
import org.jellyfin.mobile.companion.NativeTextKeyboard
import org.jellyfin.mobile.databinding.FragmentComposeBinding
import org.jellyfin.mobile.ui.screens.connect.ConnectScreen
import org.jellyfin.mobile.ui.utils.AppTheme
import org.jellyfin.mobile.utils.Constants
import org.jellyfin.mobile.utils.GamepadKeyHandler
import org.jellyfin.mobile.utils.applyWindowInsetsAsMargins
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class ConnectFragment : Fragment(), GamepadKeyHandler {
    private val mainViewModel: MainViewModel by activityViewModel()
    private var _viewBinding: FragmentComposeBinding? = null
    private val viewBinding get() = _viewBinding!!
    private val composeView: ComposeView get() = viewBinding.composeView

    /** Thor: the server address is typed on the bottom screen */
    private var bottomKeyboard: NativeTextKeyboard? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _viewBinding = FragmentComposeBinding.inflate(inflater, container, false)
        return composeView.apply { applyWindowInsetsAsMargins() }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Apply window insets
        ViewCompat.requestApplyInsets(composeView)

        val encounteredConnectionError = arguments?.getBoolean(Constants.FRAGMENT_CONNECT_EXTRA_ERROR) == true
        val keyboard = NativeTextKeyboard(requireActivity()).also { bottomKeyboard = it }

        composeView.setContent {
            CompositionLocalProvider(LocalCompanionKeyboard provides keyboard) {
                AppTheme {
                    ConnectScreen(
                        mainViewModel = mainViewModel,
                        showExternalConnectionError = encounteredConnectionError,
                    )
                }
            }
        }
    }

    override fun onGamepadKeyEvent(event: KeyEvent): Boolean = bottomKeyboard?.onGamepadKey(event) == true

    override fun onStop() {
        super.onStop()
        bottomKeyboard?.close()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        bottomKeyboard?.release()
        bottomKeyboard = null
        _viewBinding = null
    }
}
