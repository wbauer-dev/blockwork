package app.blockwork.ui.common

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

/**
 * Keeps the screen on while this composable is in the composition.
 *
 * All screens share the activity's root view, and during a navigation transition the incoming
 * screen is composed before the outgoing one is disposed. A plain `keepScreenOn = false` on
 * dispose would then switch the flag off under the new screen, so holders are counted per view.
 */
@Composable
fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        acquire(view)
        onDispose { release(view) }
    }
}

// Composition effects run on the main thread only.
private val holders = WeakHashMap<View, Int>()

private fun acquire(view: View) {
    holders[view] = (holders[view] ?: 0) + 1
    view.keepScreenOn = true
}

private fun release(view: View) {
    val remaining = (holders[view] ?: 1) - 1
    if (remaining > 0) {
        holders[view] = remaining
    } else {
        holders.remove(view)
        view.keepScreenOn = false
    }
}
