package com.dessalines.thumbkey.ui.components.keyboard

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
 * Each word gets room in proportion to its length, so short words leave space for more of them.
 * `fontSp` is the text size, or AUTO_FONT to grow it with the row's height; a word that still
 * wouldn't fit its space shrinks rather than being cut short.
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
    val slots = arrange(suggestions.take(count))
    val wanted = if (fontSp == PredictionSettings.AUTO_FONT) (height.value * 0.5f).coerceIn(14f, 20f) else fontSp.toFloat()
    Row(
        modifier =
            modifier
                .height(height)
                .background(MaterialTheme.colorScheme.surface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        slots.forEachIndexed { i, s ->
            if (i > 0) {
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(0.5f),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            val label = if (s.kind == SuggestionKind.TYPED) "“${s.text}”" else s.text
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        // Room by length, with a floor so short words stay easy to tap
                        .weight(label.length.coerceAtLeast(4).toFloat())
                        .fillMaxHeight()
                        .semantics { role = Role.Button }
                        .pointerInput(s) {
                            detectTapGestures(
                                onTap = { onPick(s) },
                                onLongPress = { if (canForget(s)) onForget(s) },
                            )
                        },
            ) {
                // Letters are about 0.55 em wide
                val fitSize = (maxWidth.value - 6f) / (label.length.coerceAtLeast(1) * 0.55f)
                Text(
                    text = label,
                    fontSize = minOf(wanted, fitSize).coerceAtLeast(8f).sp,
                    fontWeight = if (s.autoCorrect) FontWeight.Bold else FontWeight.Normal,
                    color =
                        if (s.autoCorrect) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(horizontal = 3.dp),
                )
            }
        }
    }
}

// Best in the middle, then the next ones alternating left and right of it: ranks 3 1 0 2 4 for five
private fun <T> arrange(ranked: List<T>): List<T> {
    val left = ranked.indices.filter { it % 2 == 1 }.reversed().map { ranked[it] }
    val right = ranked.indices.filter { it > 0 && it % 2 == 0 }.map { ranked[it] }
    return left + listOfNotNull(ranked.firstOrNull()) + right
}
