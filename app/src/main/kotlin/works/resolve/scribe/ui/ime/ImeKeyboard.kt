package works.resolve.scribe.ui.ime

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import works.resolve.scribe.R
import works.resolve.scribe.ui.theme.ScribeTheme

/** Dictation status, shared by the engine logic and the input view. */
internal enum class DictationState { IDLE, LOADING, LISTENING, FAILED }

/** The complete, deliberately small input view hosted by InputMethodService. */
@Composable
internal fun ImeKeyboard(
    state: DictationState,
    level: Float?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onMicClick: () -> Unit,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(modifier = modifier.fillMaxWidth()) {
        // Insets protect system controls; the keyboard keeps its own breathing room even
        // when the IME window already excludes the navigation bar, or no strip is shown.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 12.dp)
        ) {
            val inlineBack = maxWidth >= 600.dp
            val backSize = 48.dp
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .align(if (inlineBack) Alignment.CenterStart else Alignment.TopStart)
                    .padding(start = 16.dp)
                    .size(backSize)
            ) {
                Icon(
                    painter = painterResource(R.drawable.arrow_back_24),
                    contentDescription = stringResource(R.string.ime_cd_back)
                )
            }
            // Equal-sized side keys keep the mic on center. At 600 dp the capped row
            // also leaves room on either side for a separate keyboard-switch button.
            Row(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp)
                    .padding(top = if (inlineBack) 0.dp else backSize)
                    .widthIn(max = 448.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                KeyboardKey(
                    iconRes = R.drawable.backspace_24,
                    description = stringResource(R.string.ime_cd_delete),
                    onClick = onDelete
                )
                MicControl(state, level, onMicClick)
                KeyboardKey(
                    iconRes = R.drawable.keyboard_return_24,
                    description = stringResource(R.string.ime_cd_enter),
                    onClick = onEnter
                )
            }
        }
    }
}

@Composable
private fun KeyboardKey(@DrawableRes iconRes: Int, description: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(painter = painterResource(iconRes), contentDescription = description)
    }
}

/** Tap to pause/resume dictation, cancel a pending start, or retry after an error. */
@Composable
private fun MicControl(state: DictationState, level: Float?, onClick: () -> Unit) {
    val listening = state == DictationState.LISTENING
    val (icon, status, action) = when (state) {
        DictationState.IDLE -> Triple(
            R.drawable.mic_off_24,
            R.string.ime_mic_idle,
            R.string.ime_cd_mic_start
        )

        DictationState.LOADING -> Triple(
            R.drawable.mic_24,
            R.string.ime_mic_loading,
            R.string.ime_cd_mic_cancel
        )

        DictationState.LISTENING -> Triple(
            R.drawable.mic_24,
            R.string.ime_mic_listening,
            R.string.ime_cd_mic_stop
        )

        DictationState.FAILED -> Triple(
            R.drawable.mic_alert_24,
            R.string.ime_mic_failed,
            R.string.ime_cd_mic_retry
        )
    }
    val label = stringResource(R.string.ime_cd_mic)
    val statusText = stringResource(status)
    val actionText = stringResource(action)

    Box(modifier = Modifier.size(100.dp), contentAlignment = Alignment.Center) {
        // Leave a visible ring even at quiet levels. Null means system animations are disabled.
        if (listening && level != null) {
            val haloColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
            Canvas(modifier = Modifier.matchParentSize()) {
                val maxRadius = size.minDimension / 2
                val minRadius = minOf(42.dp.toPx(), maxRadius)
                val radius = minRadius + (maxRadius - minRadius) * level.coerceIn(0f, 1f)
                drawCircle(color = haloColor, radius = radius)
            }
        }
        FilledIconButton(
            onClick = onClick,
            colors = if (listening) {
                IconButtonDefaults.filledIconButtonColors()
            } else {
                IconButtonDefaults.filledTonalIconButtonColors()
            },
            modifier = Modifier
                .size(72.dp)
                .semantics {
                    contentDescription = label
                    stateDescription = statusText
                    // Label the button's existing click action without replacing its callback.
                    onClick(label = actionText, action = null)
                }
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

@Preview(name = "Compact", widthDp = 360, showBackground = true)
@Preview(name = "Wide", widthDp = 800, showBackground = true)
@Composable
private fun ImeKeyboardPreview() {
    ScribeTheme {
        ImeKeyboard(
            state = DictationState.LISTENING,
            level = 0.7f,
            onBack = {},
            onDelete = {},
            onMicClick = {},
            onEnter = {}
        )
    }
}
