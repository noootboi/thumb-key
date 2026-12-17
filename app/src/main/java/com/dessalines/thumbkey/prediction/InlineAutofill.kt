package com.dessalines.thumbkey.prediction

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import com.dessalines.thumbkey.R

/**
 * Logins from the phone's password manager, such as Bitwarden, shown in the suggestion row on
 * Android 11 and later. The password manager draws each chip and fills the field itself when
 * it's tapped, so the keyboard never sees the login.
 */
@RequiresApi(Build.VERSION_CODES.R)
object InlineAutofill {
    fun request(
        context: android.content.Context,
        uiExtras: Bundle,
    ): InlineSuggestionsRequest {
        val night =
            context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
        val text = if (night) Color.WHITE else Color.BLACK
        val subtitle = if (night) Color.LTGRAY else Color.DKGRAY
        val chip = if (night) R.drawable.autofill_chip_dark else R.drawable.autofill_chip_light
        val pad = px(context, 12f)
        val style =
            InlineSuggestionUi
                .newStyleBuilder()
                .setSingleIconChipStyle(
                    ViewStyle
                        .Builder()
                        .setBackground(Icon.createWithResource(context, chip))
                        .setPadding(pad / 2, 0, pad / 2, 0)
                        .build(),
                ).setChipStyle(
                    ViewStyle
                        .Builder()
                        .setBackground(Icon.createWithResource(context, chip))
                        .setPadding(pad, 0, pad, 0)
                        .build(),
                ).setStartIconStyle(ImageViewStyle.Builder().setLayoutMargin(0, 0, pad / 2, 0).build())
                .setTitleStyle(
                    TextViewStyle
                        .Builder()
                        .setTextColor(text)
                        .setTextSize(14f)
                        .build(),
                ).setSubtitleStyle(
                    TextViewStyle
                        .Builder()
                        .setTextColor(subtitle)
                        .setTextSize(12f)
                        .setLayoutMargin(pad / 2, 0, 0, 0)
                        .build(),
                ).build()
        val styles = UiVersions.newStylesBuilder().addStyle(style).build()
        val height = px(context, CHIP_HEIGHT_DP)
        val spec =
            InlinePresentationSpec
                .Builder(Size(px(context, 48f), height), Size(px(context, 280f), height))
                .setStyle(styles)
                .build()
        return InlineSuggestionsRequest
            .Builder(listOf(spec))
            .setMaxSuggestionCount(MAX_SUGGESTIONS)
            .setExtras(uiExtras)
            .build()
    }

    /** Draws the password manager's chips, then hands them over in the order it gave them. */
    fun inflate(
        context: android.content.Context,
        response: InlineSuggestionsResponse,
        onReady: (List<View>) -> Unit,
    ) {
        val list = response.inlineSuggestions
        if (Log.isLoggable(LOG_TAG, Log.DEBUG)) Log.d(LOG_TAG, "Password manager chips: ${list.size}")
        if (list.isEmpty()) {
            onReady(emptyList())
            return
        }
        val views = arrayOfNulls<View>(list.size)
        var left = list.size
        val size = Size(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        list.forEachIndexed { i, suggestion ->
            suggestion.inflate(context, size, context.mainExecutor) { view ->
                views[i] = view
                left--
                if (left == 0) onReady(views.filterNotNull())
            }
        }
    }

    private fun px(
        context: android.content.Context,
        dp: Float,
    ) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.resources.displayMetrics).toInt()

    private const val CHIP_HEIGHT_DP = 30f
    private const val MAX_SUGGESTIONS = 6
    private const val LOG_TAG = "ThumbkeyPredictions"
}
