package org.jellyfin.mobile.utils

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs

/**
 * A fragment that wants controller input before the view hierarchy sees it.
 *
 * Buttons arrive in PlayStation positions (see [GamepadButtons.normalize]):
 * BUTTON_A = ✕ (bottom), BUTTON_B = ○ (right), BUTTON_X = □ (left), BUTTON_Y = △ (top).
 */
interface GamepadKeyHandler {
    /** @return true if the event was consumed */
    fun onGamepadKeyEvent(event: KeyEvent): Boolean
}

object GamepadButtons {
    /** AYN/Odin built-in controller: its top face button reports BUTTON_X and the left one BUTTON_Y. */
    private const val ODIN_VENDOR_ID = 0x2020

    fun isFromGamepad(event: KeyEvent): Boolean {
        val source = event.source
        return KeyEvent.isGamepadButton(event.keyCode) ||
            source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
    }

    /**
     * Rewrite face buttons into PlayStation positions, so △ is always the top button
     * whatever the controller calls it.
     */
    fun normalize(event: KeyEvent): KeyEvent {
        val vendorId = event.device?.vendorId ?: return event
        if (vendorId != ODIN_VENDOR_ID) return event
        val swapped = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> return event
        }
        return KeyEvent(
            event.downTime, event.eventTime, event.action, swapped, event.repeatCount,
            event.metaState, event.deviceId, event.scanCode, event.flags, event.source,
        )
    }
}

/**
 * Turns the left stick and the hat (a PS4 pad's D-pad) into D-pad key events with
 * auto-repeat, so every screen only has to deal with keys.
 *
 * Controllers with real D-pad keys (the Thor's own pad) also report a hat; once a
 * device has sent a real D-pad key, its hat is ignored so presses aren't doubled.
 */
class JoystickDpadTranslator(private val sink: (KeyEvent) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private val devicesWithDpadKeys = HashSet<Int>()

    private var heldKey = 0
    private var heldDevice = 0
    private var heldSource = 0
    private var downTime = 0L
    private var repeatCount = 0

    private val repeatRunnable = object : Runnable {
        override fun run() {
            if (heldKey == 0) return
            repeatCount++
            send(KeyEvent.ACTION_DOWN, heldKey, repeatCount)
            handler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    /** Call for every gamepad key event, to learn which devices have real D-pad keys. */
    fun onKeyEvent(event: KeyEvent) {
        // Our own synthesized events carry no FLAG_FROM_SYSTEM; real hardware keys do
        if (isDpadKey(event.keyCode) && event.flags and KeyEvent.FLAG_FROM_SYSTEM != 0) {
            devicesWithDpadKeys.add(event.deviceId)
        }
    }

    fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK) return false
        if (event.action != MotionEvent.ACTION_MOVE) return false

        val key = resolveDirection(event)
        if (key != heldKey) {
            release()
            if (key != 0) press(key, event)
        }
        return true
    }

    fun reset() = release()

    private fun resolveDirection(event: MotionEvent): Int {
        if (event.deviceId !in devicesWithDpadKeys) {
            val hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            when {
                hatX < -0.5f -> return KeyEvent.KEYCODE_DPAD_LEFT
                hatX > 0.5f -> return KeyEvent.KEYCODE_DPAD_RIGHT
                hatY < -0.5f -> return KeyEvent.KEYCODE_DPAD_UP
                hatY > 0.5f -> return KeyEvent.KEYCODE_DPAD_DOWN
            }
        }

        val x = event.getAxisValue(MotionEvent.AXIS_X)
        val y = event.getAxisValue(MotionEvent.AXIS_Y)
        // Hysteresis: keep a held direction until the stick falls well back
        val threshold = if (heldKey != 0 && heldFromStick) STICK_RELEASE else STICK_PRESS
        val key = when {
            abs(x) < threshold && abs(y) < threshold -> 0
            abs(x) > abs(y) -> if (x < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            else -> if (y < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN
        }
        heldFromStick = key != 0
        return key
    }

    private var heldFromStick = false

    private fun press(key: Int, event: MotionEvent) {
        heldKey = key
        heldDevice = event.deviceId
        heldSource = event.source
        downTime = SystemClock.uptimeMillis()
        repeatCount = 0
        send(KeyEvent.ACTION_DOWN, key, 0)
        handler.postDelayed(repeatRunnable, REPEAT_DELAY_MS)
    }

    private fun release() {
        handler.removeCallbacks(repeatRunnable)
        if (heldKey != 0) send(KeyEvent.ACTION_UP, heldKey, 0)
        heldKey = 0
        heldFromStick = false
    }

    private fun send(action: Int, key: Int, repeat: Int) {
        sink(
            KeyEvent(
                downTime, SystemClock.uptimeMillis(), action, key, repeat, 0, heldDevice, 0, 0,
                InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD,
            ),
        )
    }

    companion object {
        private const val STICK_PRESS = 0.55f
        private const val STICK_RELEASE = 0.3f
        private const val REPEAT_DELAY_MS = 400L
        private const val REPEAT_INTERVAL_MS = 110L

        fun isDpadKey(keyCode: Int) = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            -> true
            else -> false
        }
    }
}
