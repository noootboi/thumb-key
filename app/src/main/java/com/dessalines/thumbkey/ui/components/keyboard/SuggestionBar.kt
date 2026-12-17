package com.dessalines.thumbkey.ui.components.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dessalines.thumbkey.prediction.PredictionSettings
import com.dessalines.thumbkey.prediction.Suggestion
import com.dessalines.thumbkey.prediction.SuggestionKind

/**
 * The row of word suggestions above the keys, like Gboard's: the best in the middle, the next
 * ones alternating left and right of it. The one that a space would put in is bold. Tapping a
 * suggestion types it; holding a learned word forgets it.
 *
 * It shows up to `count` words, as many of the best as fit at the chosen text size, each with
 * room for its own length, so words are never shrunk or cut short. `fontSp` is the text size,
 * or AUTO_FONT to grow it with the row's height. Only a single word too long for the whole
 * row shrinks to fit.
 */
@Composable
fun SuggestionBar(
    suggestions: List<Suggestion>,
    height: Dp,
    count: Int,
    fontSp: Int,
    onPick: (Suggestion) -> Unit,
    onForget: (Suggestion) -> Unit,
    canForget: (Suggestion) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val wanted = if (fontSp == PredictionSettings.AUTO_FONT) (height.value * 0.5f).coerceIn(14f, 20f) else fontSp.toFloat()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val base = LocalTextStyle.current
    BoxWithConstraints(
        modifier =
            modifier
                .height(height)
                .background(MaterialTheme.colorScheme.surface),
    ) {
        val rowWidth = maxWidth
        // Each word's room: its own width at the chosen size, plus space around it to tap
        val sized =
            suggestions.take(count).map { s ->
                val label = labelOf(s)
                val textWidth =
                    with(density) {
                        measurer
                            .measure(label, style = styleOf(base, s, wanted), maxLines = 1, softWrap = false)
                            .size.width
                            .toDp()
                    }
                Slot(s, label, maxOf(textWidth + SLOT_PADDING * 2, MIN_SLOT))
            }
        // As many of the best as fit, in their order
        val shown = ArrayList<Slot>()
        var used = 0.dp
        for (slot in sized) {
            val add = slot.width + if (shown.isEmpty()) 0.dp else DIVIDER
            if (shown.isNotEmpty() && used + add > rowWidth) break
            shown.add(slot)
            used += add
        }
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            arrange(shown).forEachIndexed { i, slot ->
                if (i > 0) {
                    VerticalDivider(
                        modifier = Modifier.fillMaxHeight(0.5f),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                val s = slot.suggestion
                // Only a lone word wider than the whole row shrinks
                val size =
                    if (slot.width > rowWidth) {
                        (wanted * (rowWidth - SLOT_PADDING * 2).value / (slot.width - SLOT_PADDING * 2).value).coerceAtLeast(8f)
                    } else {
                        wanted
                    }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        Modifier
                            // Spare room is shared out by width, so every word keeps its own
                            .weight(slot.width.value)
                            .fillMaxHeight()
                            .semantics { role = Role.Button }
                            .pointerInput(s) {
                                detectTapGestures(
                                    onTap = { onPick(s) },
                                    onLongPress = { if (canForget(s)) onForget(s) },
                                )
                            },
                ) {
                    Text(
                        text = slot.label,
                        style = styleOf(base, s, size),
                        color =
                            if (s.autoCorrect) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

private class Slot(
    val suggestion: Suggestion,
    val label: String,
    val width: Dp,
)

private val SLOT_PADDING = 6.dp
private val MIN_SLOT = 44.dp
private val DIVIDER = 1.dp

private fun labelOf(s: Suggestion) = if (s.kind == SuggestionKind.TYPED) "“${s.text}”" else s.text

private fun styleOf(
    base: TextStyle,
    s: Suggestion,
    sizeSp: Float,
) = base.merge(
    TextStyle(
        fontSize = sizeSp.sp,
        fontWeight = if (s.autoCorrect) FontWeight.Bold else FontWeight.Normal,
    ),
)

// Best in the middle, then the next ones alternating left and right of it: ranks 3 1 0 2 4 for five
private fun <T> arrange(ranked: List<T>): List<T> {
    val left =
        ranked.indices
            .filter { it % 2 == 1 }
            .reversed()
            .map { ranked[it] }
    val right =
        ranked.indices
            .filter { it > 0 && it % 2 == 0 }
            .map { ranked[it] }
    return left + listOfNotNull(ranked.firstOrNull()) + right
}
