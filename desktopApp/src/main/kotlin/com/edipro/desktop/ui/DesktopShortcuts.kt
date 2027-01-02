package com.edipro.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Espaço plays and pauses wherever the focus is. Wire it as the window's preview key handler, so it runs before the
 * focused element: a button keeps the focus after a click and takes Espaço as another click (the last button clicked
 * ran again, e.g. adding a second emitter). Both the press and the release are taken, so the button never sees this
 * key; text fields keep it for typing.
 */
fun handlePlaybackSpace(event: KeyEvent, editorActive: Boolean, textInputFocused: Boolean, togglePlayback: () -> Unit): Boolean {
    if (!editorActive || event.key != Key.Spacebar) return false
    if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed || textInputFocused) return false
    if (event.type == KeyEventType.KeyDown) togglePlayback()
    return event.type == KeyEventType.KeyDown || event.type == KeyEventType.KeyUp
}
