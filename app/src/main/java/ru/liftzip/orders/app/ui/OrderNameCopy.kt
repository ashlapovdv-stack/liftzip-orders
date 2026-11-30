package ru.liftzip.orders.app.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString

@Composable
internal fun rememberCopyOrderName(name: String): () -> Unit {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    return remember(clipboard, context, name) {
        {
            if (name.isNotBlank()) {
                clipboard.setText(AnnotatedString(name))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, "Название заказа скопировано", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
internal fun Modifier.copyOrderNameOnLongPress(name: String): Modifier {
    if (name.isBlank()) return this
    val copyName by rememberUpdatedState(rememberCopyOrderName(name))
    // Observe the press even when the text field consumes the down event.
    // Leave its short taps, selection, focus and keyboard behavior intact.
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (awaitLongPressOrCancellation(down.id) != null) copyName()
        }
    }.semantics {
        contentDescription = "Копирование названия заказа"
        onLongClick(label = "Скопировать название заказа") {
            copyName()
            true
        }
    }
}
