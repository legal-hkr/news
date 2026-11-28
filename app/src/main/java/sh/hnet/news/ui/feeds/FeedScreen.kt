@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package sh.hnet.news.ui.feeds

import androidx.compose.ui.text.AnnotatedString
import sh.hnet.news.ui.components.SingleChoiceDialog
import sh.hnet.news.ui.settings.keepName
import sh.hnet.news.KEEP_DAYS
import sh.hnet.news.DEFAULT_KEEP_DAYS
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import sh.hnet.news.ui.articles.shortDate
import sh.hnet.news.ui.articles.dayOf
import sh.hnet.news.ui.components.SettingsGroupHeader
import java.time.LocalDate
import java.time.ZoneId
import androidx.compose.ui.platform.LocalConfiguration
import android.content.ClipData
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import sh.hnet.news.NewsApplication
import sh.hnet.news.R
import sh.hnet.news.Look
import sh.hnet.news.data.ArticleRow
import sh.hnet.news.data.Feed
import sh.hnet.news.ui.articles.timeOfDay
import sh.hnet.news.ui.components.LookControls
import sh.hnet.news.feed.Addresses
import sh.hnet.news.feed.Opml
import sh.hnet.news.ui.components.DestructiveButton
import sh.hnet.news.ui.components.NameDialog
import sh.hnet.news.ui.components.RowIcon
import sh.hnet.news.ui.components.SettingsGroup
import sh.hnet.news.ui.components.SettingsPage
import sh.hnet.news.ui.components.SettingsRadioRow
import sh.hnet.news.ui.components.SettingsSwitchRow
import sh.hnet.news.ui.components.settingsRowColors
import sh.hnet.news.ui.components.DialogConfirmButton
import sh.hnet.news.ui.components.DialogDismissButton

/**
 * A feed's page (SPEC §8): its name, address and folder, its content source, whether its images are
 * stored and whether it refreshes in the background; Unsubscribe at the end, at once with Undo.
 * How long its articles are kept is its own or the app's (§13.1).
 */
@Composable
fun FeedScreen(feedId: Long, onBack: () -> Unit, snackbars: SnackbarHostState, messageScope: CoroutineScope) {
    val app = LocalContext.current.applicationContext as NewsApplication
    val scope = rememberCoroutineScope()
    val loaded by remember(feedId) { app.feeds.feed(feedId) }.collectAsStateWithLifecycle(null)
    val folders by app.feeds.folders.collectAsStateWithLifecycle(emptyList())
    // The feed as last seen, so the page stays drawn while it closes after Unsubscribe
    var shown by remember { mutableStateOf<Feed?>(null) }
    loaded?.let { shown = it }
    val feed = shown ?: return
    var renaming by rememberSaveable { mutableStateOf(false) }
    var editingAddress by rememberSaveable { mutableStateOf(false) }
    var pickingFolder by rememberSaveable { mutableStateOf(false) }
    var pickingKeep by rememberSaveable { mutableStateOf(false) }
    val appKeepDays by app.preferences.keepDays.collectAsStateWithLifecycle(DEFAULT_KEEP_DAYS)
    val unsubscribed = stringResource(R.string.msg_unsubscribed)
    val undo = stringResource(R.string.button_undo)
    val folder = folders.firstOrNull { it.id == feed.folderId }
    val context = LocalContext.current
    val appLook by app.preferences.look.collectAsStateWithLifecycle(Look.THUMBNAIL)
    val appLines by app.preferences.previewLines.collectAsStateWithLifecycle(0)
    // This feed's newest article
    val sample by produceState<ArticleRow?>(null, feedId) { value = app.articles.sample(feedId, preferImage = false) }

    SettingsPage(title = feed.title, onBack = onBack) {
        SettingsGroup(stringResource(R.string.title_feed)) {
            row { shapes -> ValueRow(shapes, R.drawable.ic_label, stringResource(R.string.label_name), feed.title) { renaming = true } }
            row { shapes -> ValueRow(shapes, R.drawable.ic_link, stringResource(R.string.label_address), feed.url, middle = true) { editingAddress = true } }
            row { shapes -> ValueRow(shapes, R.drawable.ic_folder, stringResource(R.string.label_folder), folder?.name ?: stringResource(R.string.label_no_folder)) { pickingFolder = true } }
        }
        Column(Modifier.selectableGroup()) {
            SettingsGroup(stringResource(R.string.label_content)) {
                row { shapes ->
                    SettingsRadioRow(shapes, stringResource(R.string.label_full_page), selected = feed.fullPage, onSelect = { scope.launch { app.feeds.setFullPage(feed.id, true) } }, supporting = stringResource(R.string.desc_full_page))
                }
                row { shapes ->
                    SettingsRadioRow(shapes, stringResource(R.string.label_feed_content), selected = !feed.fullPage, onSelect = { scope.launch { app.feeds.setFullPage(feed.id, false) } }, supporting = stringResource(R.string.desc_feed_content))
                }
            }
        }
        SettingsGroup {
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_image, stringResource(R.string.label_store_images), feed.storeImages, { on -> scope.launch { app.feeds.setStoreImages(feed.id, on) } })
            }
            row { shapes ->
                SettingsSwitchRow(shapes, R.drawable.ic_sync, stringResource(R.string.label_refresh_in_background), feed.backgroundRefresh, { on -> scope.launch { app.feeds.setBackgroundRefresh(feed.id, on) } })
            }
            row { shapes ->
                ValueRow(shapes, R.drawable.ic_history, stringResource(R.string.label_keep_articles), feed.keepDays?.let { keepName(it) } ?: stringResource(R.string.label_keep_as_in_app, keepName(appKeepDays).lowercase())) { pickingKeep = true }
            }
        }
        // The feed's rows follow the app's look until it gets its own (SPEC §4.10)
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsGroup(stringResource(R.string.title_on_the_list)) {
                row { shapes ->
                    SettingsSwitchRow(shapes, R.drawable.ic_list, stringResource(R.string.label_look_as_in_app), !feed.ownLook, { asApp ->
                        // Its own look starts from the app's
                        scope.launch { app.feeds.setLook(feed.id, !asApp, feed.look ?: appLook.name, if (feed.look == null) appLines else feed.previewLines) }
                    }, supporting = stringResource(R.string.desc_look_as_in_app))
                }
            }
            if (feed.ownLook) {
                val look = Look.entries.firstOrNull { it.name == feed.look } ?: appLook
                LookControls(
                    look, feed.previewLines,
                    onLook = { scope.launch { app.feeds.setLook(feed.id, true, it.name, feed.previewLines) } },
                    onPreviewLines = { scope.launch { app.feeds.setLook(feed.id, true, look.name, it) } },
                    sample = sample, sampleTime = sample?.let { timeOfDay(context, it.article.published) }.orEmpty(),
                )
            }
        }
        LastRefresh(feed, onEditAddress = { editingAddress = true })
        // At once, with Undo (SPEC §8): the feed is gone for good when the snackbar goes without it
        DestructiveButton(stringResource(R.string.button_unsubscribe), R.drawable.ic_delete, {
            messageScope.launch {
                app.feeds.unsubscribe(feed.id)
                onBack()
                snackbars.currentSnackbarData?.dismiss()
                if (snackbars.showSnackbar(unsubscribed.format(feed.title), actionLabel = undo, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                    app.feeds.restore(feed.id)
                } else {
                    app.feeds.purge(feed.id)
                }
            }
        }, Modifier.padding(top = 8.dp))
    }

    if (renaming) {
        NameDialog(title = stringResource(R.string.label_name), fieldLabel = stringResource(R.string.label_name), initial = feed.title, onDismiss = { renaming = false }) { name ->
            renaming = false
            scope.launch { app.feeds.rename(feed.id, name) }
        }
    }
    if (editingAddress) AddressDialog(feed, onDismiss = { editingAddress = false })
    if (pickingKeep) {
        // "As in the app (a month)" first, then the periods of Settings › Storage (SPEC §8)
        val asInApp = stringResource(R.string.label_keep_as_in_app, keepName(appKeepDays).lowercase())
        SingleChoiceDialog(
            title = AnnotatedString(stringResource(R.string.label_keep_articles)),
            options = listOf<Int?>(null) + KEEP_DAYS,
            initial = feed.keepDays,
            label = { days -> if (days == null) asInApp else keepName(days) },
            confirmLabel = stringResource(R.string.button_save),
            onConfirm = { days ->
                pickingKeep = false
                scope.launch {
                    app.feeds.setKeepDays(feed.id, days)
                    app.storage.removeOld()
                }
            },
            onDismiss = { pickingKeep = false },
        )
    }
    if (pickingFolder) {
        FolderPicker(folders, folder?.let { FolderChoice.Existing(it) } ?: FolderChoice.None, onDismiss = { pickingFolder = false }) { choice ->
            pickingFolder = false
            scope.launch {
                when (choice) {
                    FolderChoice.None -> app.feeds.setFolder(feed.id, null)
                    is FolderChoice.Existing -> app.feeds.setFolder(feed.id, choice.folder.id)
                    is FolderChoice.New -> app.feeds.moveToNewFolder(feed.id, choice.name)
                }
            }
        }
    }
}

/**
 * "Last refresh" (SPEC §8, §10): a plain line when the last one worked; after a failure – a single
 * one too, this is where it is recorded – a card saying what went wrong and since when, with Edit
 * address and Try again. Nothing before the feed's first refresh.
 */
@Composable
private fun LastRefresh(feed: Feed, onEditAddress: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as NewsApplication
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val progress by app.refresher.progress.collectAsStateWithLifecycle()
    val error = feed.lastError
    val refreshedAt = feed.refreshedAt
    if (error == null && refreshedAt == null) return
    Column {
        SettingsGroupHeader(stringResource(R.string.title_last_refresh))
        if (error == null && refreshedAt != null) {
            val time = timeOfDay(context, refreshedAt)
            val moment = if (dayOf(refreshedAt, zone) == LocalDate.now(zone)) time else stringResource(R.string.label_date_time, shortDate(locale, refreshedAt, zone), time)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.msg_refreshed, moment, feed.lastNew), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
            }
        } else {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(R.drawable.ic_error), contentDescription = null)
                        Column(Modifier.padding(end = 8.dp)) {
                            Text(stringResource(failureSentence(error)), style = MaterialTheme.typography.bodyLarge)
                            // Since the first of the failures in a row; the last success when there was one
                            (feed.failingSince ?: refreshedAt)?.let {
                                Text(stringResource(R.string.msg_not_refreshed_since, shortDate(locale, it, zone)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        val buttons = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)
                        if (progress != null) {
                            LoadingIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.onErrorContainer)
                            Text(stringResource(R.string.msg_refreshing_one), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp, end = 12.dp).heightIn(min = 48.dp).wrapContentHeight())
                        } else {
                            TextButton(onClick = onEditAddress, colors = buttons) { Text(stringResource(R.string.button_edit_address)) }
                            TextButton(onClick = { app.refresher.start(listOf(feed.id)) }, colors = buttons) { Text(stringResource(R.string.button_try_again)) }
                        }
                    }
                }
            }
        }
    }
}

/** A row showing a value and opening the dialog that changes it; [middle] cuts a long value in its middle (addresses). */
@Composable
fun ValueRow(shapes: ListItemShapes, @DrawableRes icon: Int, title: String, value: String, middle: Boolean = false, onClick: () -> Unit) {
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        colors = settingsRowColors(),
        leadingContent = { RowIcon(icon) },
        supportingContent = { Text(value, maxLines = 1, overflow = if (middle) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis) },
    ) {
        Text(title)
    }
}

/**
 * "Feed address" (SPEC §8): the address in a field, with Copy, Cancel and Save. Saving fetches the
 * new address and takes it only when a feed is there; what went wrong is said in the field.
 */
@Composable
private fun AddressDialog(feed: Feed, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as NewsApplication
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val copied = stringResource(R.string.msg_copied)
    var address by rememberSaveable { mutableStateOf(feed.url) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val alreadyText = stringResource(R.string.msg_already_subscribed_plain)
    val noFeed = stringResource(R.string.error_no_feed_found)
    val resources = androidx.compose.ui.platform.LocalResources.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val save = {
        val typed = address.trim()
        if (typed == feed.url) {
            onDismiss()
        } else if (!busy && typed.isNotEmpty()) {
            busy = true
            error = null
            scope.launch {
                try {
                    // Exactly this address: over HTTPS first when no scheme was typed
                    var failure: Exception? = null
                    var saved = false
                    for (candidate in Addresses.candidates(typed)) {
                        val found = try {
                            app.finder.load(candidate)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure = failure ?: e
                            continue
                        }
                        val other = app.feeds.subscribed(found.url)
                        if (other != null && other.id != feed.id) {
                            error = alreadyText.format(other.title)
                        } else {
                            app.feeds.setUrl(feed.id, found.url)
                            saved = true
                        }
                        failure = null
                        break
                    }
                    if (saved) onDismiss() else if (error == null) error = failure?.let { resources.getString(lookupError(it)) } ?: noFeed
                } finally {
                    busy = false
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.title_feed_address)) },
        text = {
            OutlinedTextField(
                value = address,
                onValueChange = { address = it; error = null },
                label = { Text(stringResource(R.string.label_address)) },
                singleLine = true,
                readOnly = busy,
                isError = error != null,
                supportingText = error?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DialogDismissButton(onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, address.trim())))
                        Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.button_copy)) }
                DialogDismissButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.button_cancel)) }
            }
        },
        confirmButton = { DialogConfirmButton(onClick = save, enabled = !busy && address.isNotBlank()) { Text(stringResource(R.string.button_save)) } },
    )
}
