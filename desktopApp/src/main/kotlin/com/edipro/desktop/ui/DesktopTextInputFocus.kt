package com.edipro.desktop.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether a text input inside the editor has keyboard focus, so the window-level
 * single-key shortcuts (Espaço, S, I, O, Delete…) don't fire while the user is typing.
 */
object DesktopTextInputFocus {
    private val focusedCount = AtomicInteger(0)

    val isTextInputFocused: Boolean get() = focusedCount.get() > 0

    internal fun acquire() { focusedCount.incrementAndGet() }

    internal fun release() {
        focusedCount.updateAndGet { (it - 1).coerceAtLeast(0) }
    }
}

private class TextInputFocusHolder { var focused = false }

/** Apply to every editor text field: marks it as a text input for the shortcut guard. */
fun Modifier.studioTextInput(): Modifier = composed {
    val holder = remember { TextInputFocusHolder() }
    DisposableEffect(holder) {
        onDispose {
            if (holder.focused) {
                holder.focused = false
                DesktopTextInputFocus.release()
            }
        }
    }
    onFocusChanged { state ->
        val now = state.hasFocus
        if (now != holder.focused) {
            holder.focused = now
            if (now) DesktopTextInputFocus.acquire() else DesktopTextInputFocus.release()
        }
    }
}
