/*
 * Bottom-screen keyboard for JellyThorn: a Presentation on the AYN Thor's second screen that types
 * into the web UI on the top screen. Its window never takes focus, so the controller and the page keep it.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.app.Activity
import android.app.Presentation
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.LinearLayout
import timber.log.Timber

/** The text box being typed in, as the page reported it. */
data class TextField(
    val label: String,
    val value: String,
    val password: Boolean,
    val enterWord: String,
    val placeholder: String,
    /** the text cursor, or -1 for the end */
    val caret: Int = -1,
)

class BottomScreenKeyboard(
    private val activity: Activity,
    private val onAct: (CompanionKeys.Act) -> Unit,
) {
    private var presentation: KeyboardPresentation? = null

    /** the keyboard is up and takes the controller */
    var isOpen = false
        private set

    /** The second built-in screen (or any presentation display) that is switched on, if there is one. */
    fun targetDisplay(): Display? = BottomScreen.display(activity)

    fun isAvailable(): Boolean = targetDisplay() != null

    /** Show the keyboard for [field]; false if there's no second screen to show it on. */
    fun open(field: TextField): Boolean {
        val display = targetDisplay() ?: return false
        var p = presentation
        if (p == null || p.display.displayId != display.displayId) {
            p?.dismiss()
            p = KeyboardPresentation(activity, display)
            presentation = p
        }
        try {
            if (!p.isShowing) p.show()
        } catch (e: WindowManager.InvalidDisplayException) {
            Timber.w(e, "Bottom screen went away")
            presentation = null
            return false
        }
        p.bind(field)
        if (!isOpen) BottomScreen.keyboardsOpen++
        isOpen = true
        return true
    }

    fun updateValue(value: String, caret: Int = -1) {
        presentation?.preview?.let {
            it.value = value
            it.caretAt = caret
        }
    }

    fun close() {
        if (isOpen) BottomScreen.keyboardsOpen--
        isOpen = false
        presentation?.let { if (it.isShowing) it.dismiss() }
    }

    fun release() {
        close()
        presentation = null
    }

    private val consumed = HashSet<Int>()

    /** A controller key while the keyboard is open (PlayStation positions). */
    fun onGamepadKey(event: KeyEvent): Boolean {
        val view = presentation?.keyboard ?: return false
        val keyCode = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return consumed.remove(keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val first = event.repeatCount == 0

        // L1 / R1 move the text cursor in the box
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_R1) {
            consumed += keyCode
            onAct(
                CompanionKeys.Act.Arrow(
                    if (keyCode == KeyEvent.KEYCODE_BUTTON_L1) CompanionKeys.Dir.LEFT else CompanionKeys.Dir.RIGHT,
                ),
            )
            return true
        }

        val button = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> CompanionKeys.Btn.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> CompanionKeys.Btn.DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> CompanionKeys.Btn.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> CompanionKeys.Btn.RIGHT
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER -> CompanionKeys.Btn.CROSS
            KeyEvent.KEYCODE_BUTTON_B -> CompanionKeys.Btn.CIRCLE
            KeyEvent.KEYCODE_BUTTON_X -> CompanionKeys.Btn.SQUARE
            KeyEvent.KEYCODE_BUTTON_Y -> CompanionKeys.Btn.TRIANGLE
            KeyEvent.KEYCODE_BUTTON_L2 -> CompanionKeys.Btn.L2
            KeyEvent.KEYCODE_BUTTON_R2 -> CompanionKeys.Btn.R2
            KeyEvent.KEYCODE_BUTTON_START -> CompanionKeys.Btn.OPTIONS
            else -> return false
        }
        consumed += keyCode
        val repeats = button == CompanionKeys.Btn.UP || button == CompanionKeys.Btn.DOWN ||
            button == CompanionKeys.Btn.LEFT || button == CompanionKeys.Btn.RIGHT || button == CompanionKeys.Btn.SQUARE
        if (first || repeats) view.press(button)
        return true
    }

    private inner class KeyboardPresentation(activity: Activity, display: Display) : Presentation(activity, display) {
        lateinit var preview: CompanionPreviewView
        lateinit var keyboard: ThornKeyboardView

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            // Never take focus from the app on the top screen: touches still arrive
            window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            Glass.load(context)
            preview = CompanionPreviewView(context)
            keyboard = ThornKeyboardView(context).also { it.onAct = onAct }
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Glass.BG_TOP, Glass.BG_BOTTOM),
                )
                addView(preview, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, PREVIEW_WEIGHT))
                addView(keyboard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, KEYBOARD_WEIGHT))
            }
            setContentView(root)
        }

        fun bind(field: TextField) {
            preview.label = field.label
            preview.value = field.value
            preview.password = field.password
            preview.hint = field.placeholder
            preview.caretAt = field.caret
            keyboard.enterWord = field.enterWord
            keyboard.open()
        }
    }

    private companion object {
        const val PREVIEW_WEIGHT = 0.36f
        const val KEYBOARD_WEIGHT = 0.64f
    }
}
