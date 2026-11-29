/*
 * The AYN Thor's second built-in screen, shared by the bottom-screen keyboard and the Now Playing panel.
 *
 * SPDX-License-Identifier: GPL-2.0-or-later
 */
package org.jellyfin.mobile.companion

import android.app.Activity
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.core.content.getSystemService

internal object BottomScreen {
    /** The second built-in screen (or any presentation display) that is switched on, if there is one. */
    fun display(activity: Activity): Display? {
        val displayManager: DisplayManager = activity.getSystemService() ?: return null
        val own = activity.display?.displayId ?: Display.DEFAULT_DISPLAY
        return displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { it.displayId != own && it.state == Display.STATE_ON }
            .minByOrNull { it.displayId }
    }

    /**
     * Keyboards showing on the bottom screen right now (main thread only).
     * The Now Playing panel waits for them so it never covers one.
     */
    var keyboardsOpen = 0

    /** Checks for panels that the browse panel must stay under (main thread only). */
    val panels = mutableListOf<() -> Boolean>()

    /** a Now Playing panel is up */
    fun panelShowing() = panels.any { it() }
}
