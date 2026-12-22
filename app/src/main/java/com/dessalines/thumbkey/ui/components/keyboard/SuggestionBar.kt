package com.dessalines.thumbkey.ui.components.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.semantics.onClick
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
    val density = LocalDensity.current
    // The size is kept in step with the keys, whose letters don't follow the system's font size
    // setting: a tablet or phone with larger text set would otherwise get words too big for the
    // row. Automatic grows with the row's height, as the keys' letters grow with theirs.
    val wantedDp = if (fontSp == PredictionSettings.AUTO_FONT) (height.value * 0.5f).coerceAtLeast(12f) else fontSp.toFloat()
    // In sp that come out at that many dp, also where large text grows sizes unevenly
    val wanted = with(density) { minOf(wantedDp, height.value * 0.75f).dp.toSp().value }
    // Big enough to hold every word of the last few key presses, so most are measured once
    val measurer = rememberTextMeasurer(cacheSize = 32)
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
        // The best stays in the exact middle. The next ones alternate left and right of it,
        // as many as fit with both sides kept the same width
        val best = sized.firstOrNull()
        val left = ArrayList<Slot>()
        val right = ArrayList<Slot>()
        var leftUsed = 0.dp
        var rightUsed = 0.dp
        for ((i, slot) in sized.withIndex()) {
            if (i == 0 || best == null) continue
            val add = slot.width + DIVIDER
            val newLeft = if (i % 2 == 1) leftUsed + add else leftUsed
            val newRight = if (i % 2 == 0) rightUsed + add else rightUsed
            if (best.width + maxOf(newLeft, newRight) * 2 > rowWidth) break
            if (i % 2 == 1) left.add(0, slot) else right.add(slot)
            leftUsed = newLeft
            rightUsed = newRight
        }
        val word =
            @Composable { slot: Slot, m: Modifier ->
                val s = slot.suggestion
                // Only a lone word wider than the whole row shrinks
                val size =
                    if (slot.width > rowWidth) {
                        (wanted * (rowWidth - SLOT_PADDING * 2).value / (slot.width - SLOT_PADDING * 2).value)
                            .coerceAtLeast(with(density) { 8.dp.toSp().value })
                    } else {
                        wanted
                    }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier =
                        m
                            .fillMaxHeight()
                            .semantics {
                                role = Role.Button
                                onClick {
                                    onPick(s)
                                    true
                                }
                            }.pointerInput(s) {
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
        val divider =
            @Composable {
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(0.5f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
        if (best != null) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (left.isEmpty() && right.isEmpty()) {
                    word(best, Modifier.weight(1f))
                } else {
                    // The two sides share the spare room equally, each word by its width
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        left.forEachIndexed { i, slot ->
                            if (i > 0) divider()
                            word(slot, Modifier.weight(slot.width.value))
                        }
                    }
                    if (left.isNotEmpty()) divider()
                    word(best, Modifier.width(best.width))
                    if (right.isNotEmpty()) divider()
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        right.forEachIndexed { i, slot ->
                            if (i > 0) divider()
                            word(slot, Modifier.weight(slot.width.value))
                        }
                    }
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
