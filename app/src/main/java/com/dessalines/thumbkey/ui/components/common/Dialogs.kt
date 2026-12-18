package com.dessalines.thumbkey.ui.components.common

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.dessalines.thumbkey.R
import com.dessalines.thumbkey.db.AppSettingsViewModel
import com.dessalines.thumbkey.utils.getPackageInfo
import com.dessalines.thumbkey.utils.getVersionCode
import dev.jeziellago.compose.markdowntext.MarkdownText

val DONATION_MARKDOWN =
    """
    ### Support Thumb-Key
    [Thumb-Key](https://github.com/dessalines/thumb-key) is free, open-source software, meaning no spying, keylogging, or advertising, ever.

    No one likes recurring donations, but they've proven to be the only way open-source software like Thumb-Key can stay alive. If you find yourself using Thumb-Key every day, please consider donating:
    - [Support on Liberapay](https://liberapay.com/dessalines).
    - [Support on Patreon](https://www.patreon.com/dessalines).
    ---
    
    """.trimIndent()

// Version codes of fork builds are this plus the build number (see app/build.gradle.kts)
private const val FORK_VERSION_BASE = 194_000

// The most fork versions listed when the last one seen isn't known, as after a fresh install
private const val FORK_NOTES_FIRST_TIME = 3

private val FORK_NUMBER = Regex("""fork\.(\d+)""")

private fun forkNumber(text: String): Int? = FORK_NUMBER.find(text)?.let { it.groupValues[1].toIntOrNull() }

/**
 * What changed in the fork since the version last opened, from assets/FORK_RELEASES.md, with a
 * section per fork version headed by its version name. A section headed "Next" stands for the
 * build being run, until it gets its number once released.
 */
fun forkNotes(
    ctx: Context,
    lastViewedVersionCode: Int,
): String {
    val all =
        runCatching {
            ctx.assets
                .open("FORK_RELEASES.md")
                .bufferedReader()
                .use { it.readText() }
        }.getOrNull() ?: return ""
    val versionName = runCatching { ctx.getPackageInfo().versionName }.getOrNull() ?: ""
    return forkNotes(all, versionName, lastViewedVersionCode)
}

fun forkNotes(
    all: String,
    versionName: String,
    lastViewedVersionCode: Int,
): String {
    val current = forkNumber(versionName)
    val lastViewed = (lastViewedVersionCode - FORK_VERSION_BASE).takeIf { lastViewedVersionCode > FORK_VERSION_BASE }
    val sections =
        all
            .split(Regex("(?m)^## "))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { section ->
                val heading = section.lineSequence().first().trim()
                val body = section.substringAfter("\n", "").trim()
                val next = heading == "Next"
                val number = if (next) current else forkNumber(heading)
                val label = if (next) versionName.ifEmpty { "This version" } else heading
                Triple(number, label, body)
            }.filter { (number, _, _) -> current == null || number == null || number <= current }
            .distinctBy { (number, label, _) -> number ?: label }
    val version = versionName.ifEmpty { "a new version" }
    if (lastViewed == null) {
        // A fresh install, or settings restored from another app: the latest few changes
        val recent = sections.take(FORK_NOTES_FIRST_TIME)
        if (recent.isEmpty()) return ""
        val list = recent.joinToString("\n\n") { (_, label, body) -> "#### $label\n\n$body" }
        return "### Thumb-Key (Fork) $version\n\nRecent changes:\n\n$list\n\n---\n\n"
    }
    val unseen = sections.filter { (number, _, _) -> number != null && number > lastViewed }
    val title = "### Thumb-Key (Fork) updated to $version\n\n"
    if (unseen.isEmpty()) return title + "Small fixes, with nothing new to try.\n\n---\n\n"
    val list = unseen.joinToString("\n\n") { (_, label, body) -> "#### $label\n\n$body" }
    return title + "What changed since the version you last opened:\n\n" + list + "\n\n---\n\n"
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ShowChangelog(appSettingsViewModel: AppSettingsViewModel) {
    val ctx = LocalContext.current
    val lastVersionCodeViewed =
        appSettingsViewModel.appSettings
            .observeAsState()
            .value
            ?.lastVersionCodeViewed

    // Make sure its initialized
    lastVersionCodeViewed?.also { lastViewed ->
        val currentVersionCode = ctx.getVersionCode()
        val viewed = lastViewed == currentVersionCode

        var whatsChangedDialogOpen by remember { mutableStateOf(!viewed) }

        if (whatsChangedDialogOpen) {
            val scrollState = rememberScrollState()
            val markdown by appSettingsViewModel.changelog.collectAsState()
            val forkMarkdown = remember { forkNotes(ctx, lastViewed) }
            LaunchedEffect(appSettingsViewModel) {
                appSettingsViewModel.updateChangelog(ctx)
            }

            AlertDialog(
                text = {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState),
                    ) {
                        val upstream = if (forkMarkdown.isEmpty()) "" else "#### About the original Thumb-Key\n\n"
                        val markdownText = forkMarkdown + upstream + DONATION_MARKDOWN + markdown
                        MarkdownText(
                            markdown = markdownText,
                            linkColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            whatsChangedDialogOpen = false
                            appSettingsViewModel.updateLastVersionCodeViewed(currentVersionCode)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.done))
                    }
                },
                onDismissRequest = {
                    whatsChangedDialogOpen = false
                    appSettingsViewModel.updateLastVersionCodeViewed(currentVersionCode)
                },
                modifier = Modifier.semantics { testTagsAsResourceId = true },
            )
        }
    }
}
