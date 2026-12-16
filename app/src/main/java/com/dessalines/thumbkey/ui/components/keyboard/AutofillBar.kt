package com.dessalines.thumbkey.ui.components.keyboard

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The password manager's login chips, in the suggestion row. The password manager draws them
 * and fills the field when one is tapped.
 */
@Composable
fun AutofillBar(
    views: List<View>,
    width: Dp,
    height: Dp,
) {
    Row(
        modifier =
            Modifier
                .width(width)
                .height(height)
                .background(MaterialTheme.colorScheme.surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        views.forEach { view ->
            key(view) {
                AndroidView(
                    factory = {
                        // A chip can only sit in one place
                        (view.parent as? ViewGroup)?.removeView(view)
                        view
                    },
                )
            }
        }
    }
}
