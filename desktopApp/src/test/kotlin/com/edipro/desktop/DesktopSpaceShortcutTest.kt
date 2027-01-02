package com.edipro.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.Density
import com.edipro.desktop.ui.handlePlaybackSpace
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Espaço after clicking a button: it must play/pause, not click the focused button again (which added a second emitter).
 */
@OptIn(InternalComposeUiApi::class)
class DesktopSpaceShortcutTest {

    private class Counts { var clicks = 0; var toggles = 0 }

    private fun pressSpace(preview: Boolean, textInputFocused: Boolean = false): Counts {
        val n = Counts()
        val scene = ImageComposeScene(320, 200, Density(1f)) {
            val focus = remember { FocusRequester() }
            val handler: (KeyEvent) -> Boolean = {
                handlePlaybackSpace(it, editorActive = true, textInputFocused = textInputFocused) { n.toggles++ }
            }
            val root = if (preview) Modifier.onPreviewKeyEvent(handler) else Modifier.onKeyEvent(handler)
            Box(root.fillMaxSize()) {
                Button(onClick = { n.clicks++ }, modifier = Modifier.focusRequester(focus)) { Text("Adicionar partícula") }
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        try {
            repeat(3) { scene.render(it * 16_000_000L) }
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                scene.sendKeyEvent(KeyEvent(key = Key.Spacebar, type = type, codePoint = ' '.code))
                scene.render(100_000_000L)
            }
        } finally {
            scene.close()
        }
        return n
    }

    @Test
    fun spaceTogglesPlaybackAndNeverClicksTheFocusedButton() {
        val now = pressSpace(preview = true)
        assertEquals("the focused button was clicked by Espaço", 0, now.clicks)
        assertEquals(1, now.toggles)
        // A text field keeps Espaço for typing: the shortcut stays out of the way.
        assertEquals(0, pressSpace(preview = true, textInputFocused = true).toggles)
    }

    @Test
    fun theOldWindowKeyHandlerLostEspacoToTheFocusedButton() {
        // Reproduction of the bug: handled after the focused element (the old onKeyEvent wiring), the button takes it.
        val old = pressSpace(preview = false)
        assertEquals(1, old.clicks)
        assertEquals(0, old.toggles)
    }
}
