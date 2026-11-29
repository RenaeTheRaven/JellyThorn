/*
 * The bottom-screen keyboard for the app's own (non-web) text boxes, such as the server address
 * on the Connect screen.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.app.Activity
import android.view.KeyEvent
import androidx.compose.runtime.staticCompositionLocalOf

/** A native text box that the bottom-screen keyboard types into. */
interface CompanionTextTarget {
    /** what the keyboard's preview shows: the box's label and its current text */
    fun currentField(): TextField

    fun onAct(act: CompanionKeys.Act)
}

class NativeTextKeyboard(activity: Activity) {
    private val keyboard = BottomScreenKeyboard(activity) { act -> target?.onAct(act) }
    private var target: CompanionTextTarget? = null
    private var reopenKey = -1

    val isOpen get() = keyboard.isOpen

    fun isAvailable() = keyboard.isAvailable()

    /** [t] got focus (or was tapped again): show the keyboard for it; false if there's no bottom screen. */
    fun focus(t: CompanionTextTarget): Boolean {
        target = t
        return keyboard.open(t.currentField())
    }

    fun blur(t: CompanionTextTarget) {
        if (target !== t) return
        target = null
        keyboard.close()
    }

    fun valueChanged(value: String, caret: Int = -1) = keyboard.updateValue(value, caret)

    /** Hide the keyboard; the box keeps focus and B brings it back. */
    fun close() = keyboard.close()

    fun release() {
        target = null
        keyboard.release()
    }

    /** Controller keys: the keyboard's while it is up, and B on a focused box opens it again. */
    fun onGamepadKey(event: KeyEvent): Boolean {
        if (event.keyCode == reopenKey) {
            if (event.action == KeyEvent.ACTION_UP) reopenKey = -1
            return true
        }
        if (keyboard.isOpen) return keyboard.onGamepadKey(event)
        val t = target ?: return false
        val confirm = event.keyCode == KeyEvent.KEYCODE_BUTTON_A || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER
        if (!confirm || event.action != KeyEvent.ACTION_DOWN) return false
        reopenKey = event.keyCode
        keyboard.open(t.currentField())
        return true
    }
}

/** The bottom-screen keyboard for Compose text boxes, or null where there is none. */
val LocalCompanionKeyboard = staticCompositionLocalOf<NativeTextKeyboard?> { null }
