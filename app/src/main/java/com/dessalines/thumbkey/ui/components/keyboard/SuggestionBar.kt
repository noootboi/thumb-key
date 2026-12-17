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
import com.dessalines.thumbkey.prediction.Suggestion
import com.dessalines.thumbkey.prediction.SuggestionKind

/**
 * The row of word suggestions above the keys, like Gboard's: the best in the middle, the next
 * on the left and the third on the right. The one that a space would put in is bold. Tapping a
 * suggestion types it; holding a learned word forgets it.
 */
@Composable
fun SuggestionBar(
    suggestions: List<Suggestion>,
    height: Dp,
    onPick: (Suggestion) -> Unit,
    onForget: (Suggestion) -> Unit,
    canForget: (Suggestion) -> Boolean,
    modifier: Modifier = Modifier,
) {
    // The best goes in the middle
    val slots = listOf(suggestions.getOrNull(1), suggestions.getOrNull(0), suggestions.getOrNull(2))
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
            BoxWithConstraints(
                contentAlignment = Alignment.Center,
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(
                            if (s != null) {
                                Modifier
                                    .semantics { role = Role.Button }
                                    .pointerInput(s) {
                                        detectTapGestures(
                                            onTap = { onPick(s) },
                                            onLongPress = { if (canForget(s)) onForget(s) },
                                        )
                                    }
                            } else {
                                Modifier
                            },
                        ),
            ) {
                if (s != null) {
                    val label = if (s.kind == SuggestionKind.TYPED) "“${s.text}”" else s.text
                    // Grows a little with the row (16 at the usual height), and shrinks when
                    // the word wouldn't fit its third of the row (letters are about 0.55 em wide)
                    val fitSize = (maxWidth.value - 8f) / (label.length.coerceAtLeast(1) * 0.55f)
                    Text(
                        text = label,
                        fontSize = minOf((height.value * 0.5f).coerceIn(14f, 20f), fitSize).coerceAtLeast(10f).sp,
                        fontWeight = if (s.autoCorrect) FontWeight.Bold else FontWeight.Normal,
                        color =
                            if (s.autoCorrect) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}
