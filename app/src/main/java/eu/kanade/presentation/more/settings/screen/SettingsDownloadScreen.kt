package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.util.fastMap
import androidx.compose.ui.window.DialogProperties
import eu.kanade.presentation.category.visualName
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TriStateListDialog
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.Cancel
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Serializable
data object SettingsDownloadScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_downloads

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val getCategories = remember { context.appGraph.getCategories }
        val allCategories by getCategories.subscribe().collectAsState(initial = emptyList())

        val downloadPreferences = remember { context.appGraph.downloadPreferences }
        val destinationResolver = remember { context.appGraph.downloadDestinationResolver }
        val libraryCoverSynchronizer = remember { context.appGraph.libraryCoverSynchronizer }
        val globalLibraryPath by downloadPreferences.libraryGlobalPath.collectAsState()
        var showGlobalPathDialog by rememberSaveable { mutableStateOf(false) }
        if (showGlobalPathDialog) {
            // Not rememberTextFieldState: that state is saveable and would
            // restore the previously typed text when the dialog reopens,
            // even after the saved path was cleared. A plain remember is
            // discarded on close, so reopening shows the current value
            // (empty after clearing) and nothing older.
            val textFieldState = remember { TextFieldState(globalLibraryPath) }
            var showInvalidPath by remember { mutableStateOf(false) }
            val input = textFieldState.text.toString()
            AlertDialog(
                onDismissRequest = { showGlobalPathDialog = false },
                title = { Text(stringResource(MR.strings.pref_global_library_path)) },
                text = {
                    Column {
                        Text(stringResource(MR.strings.pref_global_library_path_summary))
                        OutlinedTextField(
                            state = textFieldState,
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                            modifier = Modifier.fillMaxWidth(),
                            isError = showInvalidPath,
                            trailingIcon = {
                                if (input.isNotEmpty()) {
                                    IconButton(onClick = { textFieldState.clearText() }) {
                                        Icon(
                                            imageVector = MaterialSymbols.RoundedFilled.Cancel,
                                            contentDescription = stringResource(
                                                MR.strings.pref_global_library_path_clear,
                                            ),
                                        )
                                    }
                                }
                            },
                        )
                        if (showInvalidPath) {
                            Text(stringResource(MR.strings.pref_global_library_path_invalid))
                        }
                    }
                },
                properties = DialogProperties(usePlatformDefaultWidth = true),
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (destinationResolver.configureGlobal(input)) {
                                showInvalidPath = false
                                showGlobalPathDialog = false
                                // Populate/import cover.jpg, sinopse.txt and
                                // others.txt under the new default destination.
                                libraryCoverSynchronizer.enqueueEnsureCoverForLibrary()
                            } else {
                                showInvalidPath = true
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showGlobalPathDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
        val ftpDownloadUrl by downloadPreferences.ftpDownloadDestinationUrl.collectAsState()
        var showFtpDestinationDialog by rememberSaveable { mutableStateOf(false) }
        if (showFtpDestinationDialog) {
            val scope = rememberCoroutineScope()
            // Same as the global path dialog above: no saveable text state,
            // so a cleared FTP destination cannot reappear on reopen.
            val textFieldState = remember { TextFieldState(ftpDownloadUrl) }
            var showInvalidUrl by remember { mutableStateOf(false) }
            val input = textFieldState.text.toString()
            AlertDialog(
                onDismissRequest = { showFtpDestinationDialog = false },
                title = { Text(stringResource(MR.strings.pref_ftp_download_destination)) },
                text = {
                    Column {
                        Text(stringResource(MR.strings.pref_ftp_download_destination_summary))
                        OutlinedTextField(
                            state = textFieldState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            modifier = Modifier.fillMaxWidth(),
                            isError = showInvalidUrl,
                            trailingIcon = {
                                if (input.isNotEmpty()) {
                                    IconButton(onClick = { textFieldState.clearText() }) {
                                        Icon(
                                            imageVector = MaterialSymbols.RoundedFilled.Cancel,
                                            contentDescription = stringResource(
                                                MR.strings.pref_ftp_download_destination_clear,
                                            ),
                                        )
                                    }
                                }
                            },
                        )
                        if (showInvalidUrl) {
                            Text(stringResource(MR.strings.pref_ftp_download_destination_invalid))
                        }
                    }
                },
                properties = DialogProperties(usePlatformDefaultWidth = true),
                confirmButton = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                // Through the resolver, not the legacy
                                // preference directly: saving an explicit FTP
                                // destination clears the global library path,
                                // so only one destination is ever kept.
                                if (destinationResolver.configureFtpDestination(input)) {
                                    showInvalidUrl = false
                                    showFtpDestinationDialog = false
                                    if (input.isNotBlank()) {
                                        // Populate/import cover.jpg,
                                        // sinopse.txt and others.txt under the
                                        // new default destination.
                                        libraryCoverSynchronizer.enqueueEnsureCoverForLibrary()
                                    }
                                } else {
                                    showInvalidUrl = true
                                }
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showFtpDestinationDialog = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }
        return listOf(
            Preference.PreferenceItem.SwitchPreference(
                preference = downloadPreferences.downloadOnlyOverWifi,
                title = stringResource(MR.strings.connected_to_wifi),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = downloadPreferences.saveChaptersAsCBZ,
                title = stringResource(MR.strings.save_chapter_as_cbz),
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_global_library_path),
                subtitle = if (globalLibraryPath.isEmpty()) {
                    stringResource(MR.strings.pref_global_library_path_summary)
                } else {
                    stringResource(MR.strings.download_path_global_value, globalLibraryPath)
                },
                onClick = { showGlobalPathDialog = true },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_global_library_path_clear),
                visible = globalLibraryPath.isNotEmpty(),
                onClick = { destinationResolver.configureGlobal("") },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_ftp_download_destination),
                subtitle = ftpDownloadUrl.ifEmpty {
                    stringResource(MR.strings.pref_ftp_download_destination_summary)
                },
                onClick = { showFtpDestinationDialog = true },
            ),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(MR.strings.pref_ftp_download_destination_clear),
                visible = ftpDownloadUrl.isNotEmpty(),
                onClick = { destinationResolver.configureFtpDestination("") },
            ),
            Preference.PreferenceItem.SliderPreference(
                preference = downloadPreferences.parallelSourceLimit,
                valueRange = 1..10,
                title = stringResource(MR.strings.pref_download_concurrent_sources),
            ),
            Preference.PreferenceItem.SliderPreference(
                preference = downloadPreferences.parallelPageLimit,
                valueRange = 1..15,
                title = stringResource(MR.strings.pref_download_concurrent_pages),
                subtitle = stringResource(MR.strings.pref_download_concurrent_pages_summary),
            ),
            getDeleteChaptersGroup(
                downloadPreferences = downloadPreferences,
                categories = allCategories,
            ),
            getAutoDownloadGroup(
                downloadPreferences = downloadPreferences,
                allCategories = allCategories,
            ),
            getDownloadAheadGroup(downloadPreferences = downloadPreferences),
        )
    }

    @Composable
    private fun getDeleteChaptersGroup(
        downloadPreferences: DownloadPreferences,
        categories: List<Category>,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_delete_chapters),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeAfterMarkedAsRead,
                    title = stringResource(MR.strings.pref_remove_after_marked_as_read),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.removeAfterReadSlots,
                    entries = mapOf(
                        -1 to stringResource(MR.strings.disabled),
                        0 to stringResource(MR.strings.last_read_chapter),
                        1 to stringResource(MR.strings.second_to_last),
                        2 to stringResource(MR.strings.third_to_last),
                        3 to stringResource(MR.strings.fourth_to_last),
                        4 to stringResource(MR.strings.fifth_to_last),
                    ),
                    title = stringResource(MR.strings.pref_remove_after_read),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadPreferences.removeBookmarkedChapters,
                    title = stringResource(MR.strings.pref_remove_bookmarked_chapters),
                ),
                getExcludedCategoriesPreference(
                    downloadPreferences = downloadPreferences,
                    categories = { categories },
                ),
            ),
        )
    }

    @Composable
    private fun getExcludedCategoriesPreference(
        downloadPreferences: DownloadPreferences,
        categories: () -> List<Category>,
    ): Preference.PreferenceItem.MultiSelectListPreference<String> {
        return Preference.PreferenceItem.MultiSelectListPreference(
            preference = downloadPreferences.removeExcludeCategories,
            entries = categories()
                .associate { it.id.toString() to it.visualName },
            title = stringResource(MR.strings.pref_remove_exclude_categories),
        )
    }

    @Composable
    private fun getAutoDownloadGroup(
        downloadPreferences: DownloadPreferences,
        allCategories: List<Category>,
    ): Preference.PreferenceGroup {
        val downloadNewChaptersPref = downloadPreferences.downloadNewChapters
        val downloadNewUnreadChaptersOnlyPref = downloadPreferences.downloadNewUnreadChaptersOnly
        val downloadNewChapterCategoriesPref = downloadPreferences.downloadNewChapterCategories
        val downloadNewChapterCategoriesExcludePref = downloadPreferences.downloadNewChapterCategoriesExclude

        val downloadNewChapters by downloadNewChaptersPref.collectAsState()

        val included by downloadNewChapterCategoriesPref.collectAsState()
        val excluded by downloadNewChapterCategoriesExcludePref.collectAsState()
        var showDialog by rememberSaveable { mutableStateOf(false) }
        if (showDialog) {
            TriStateListDialog(
                title = stringResource(MR.strings.categories),
                message = stringResource(MR.strings.pref_download_new_categories_details),
                items = allCategories,
                initialChecked = included.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                initialInversed = excluded.mapNotNull { id -> allCategories.find { it.id.toString() == id } },
                itemLabel = { it.visualName },
                onDismissRequest = { showDialog = false },
                onValueChanged = { newIncluded, newExcluded ->
                    downloadNewChapterCategoriesPref.set(newIncluded.fastMap { it.id.toString() }.toSet())
                    downloadNewChapterCategoriesExcludePref.set(newExcluded.fastMap { it.id.toString() }.toSet())
                    showDialog = false
                },
            )
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_auto_download),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewChaptersPref,
                    title = stringResource(MR.strings.pref_download_new),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = downloadNewUnreadChaptersOnlyPref,
                    title = stringResource(MR.strings.pref_download_new_unread_chapters_only),
                    visible = downloadNewChapters,
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.categories),
                    subtitle = getCategoriesLabel(
                        allCategories = allCategories,
                        included = included,
                        excluded = excluded,
                    ),
                    visible = downloadNewChapters,
                    onClick = { showDialog = true },
                ),
            ),
        )
    }

    @Composable
    private fun getDownloadAheadGroup(
        downloadPreferences: DownloadPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.download_ahead),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = downloadPreferences.autoDownloadWhileReading,
                    entries = listOf(0, 2, 3, 5, 10)
                        .associateWith {
                            if (it == 0) {
                                stringResource(MR.strings.disabled)
                            } else {
                                pluralStringResource(MR.plurals.next_unread_chapters, count = it, it)
                            }
                        },
                    title = stringResource(MR.strings.auto_download_while_reading),
                ),
                Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.download_ahead_info)),
            ),
        )
    }
}
