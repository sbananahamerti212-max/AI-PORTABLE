package eu.kanade.tachiyomi.ui.library

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.Cancel
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun AddLocalMangaDialog(
    viewModel: CustomMangaViewModel,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Two coexisting modes: add one manga manually, or paste the global
    // library path (extension folder) and mount every manga inside it.
    var globalMode by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    // Deliberately not prefilled with the saved global path: reopening this
    // dialog must not restore a value the user cleared, so the field always
    // starts empty. The saved global path itself is only replaced by adding
    // a new one here, or cleared in Settings > Downloads.
    var globalPath by remember { mutableStateOf("") }
    val activePath = if (globalMode) globalPath else path
    val isFtp = activePath.startsWith("ftp://", ignoreCase = true)
    val isSmb = activePath.startsWith("smb://", ignoreCase = true)
    val isRemote = isFtp || isSmb

    AlertDialog(
        onDismissRequest = { if (!state.isBusy) onDismissRequest() },
        title = { Text(stringResource(MR.strings.add_local_manga_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !globalMode,
                        onClick = { globalMode = false },
                        label = { Text(stringResource(MR.strings.add_manga_single_mode)) },
                        enabled = !state.isBusy,
                    )
                    FilterChip(
                        selected = globalMode,
                        onClick = { globalMode = true },
                        label = { Text(stringResource(MR.strings.add_manga_global_mode)) },
                        enabled = !state.isBusy,
                    )
                }
                if (globalMode) {
                    // Explicit about which global path is active now; the
                    // field below stays empty on purpose (see globalPath).
                    val activeGlobalPath = viewModel.globalPath
                    if (activeGlobalPath.isNotBlank()) {
                        Text(stringResource(MR.strings.download_path_global_value, activeGlobalPath))
                    } else {
                        Text(stringResource(MR.strings.download_path_global_unset))
                    }
                }
                if (!globalMode) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(stringResource(MR.strings.local_manga_name)) },
                        singleLine = true,
                        enabled = !state.isBusy,
                    )
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = description,
                        onValueChange = { description = it },
                        label = { Text(stringResource(MR.strings.local_manga_description)) },
                        minLines = 2,
                        maxLines = 4,
                        enabled = !state.isBusy,
                    )
                }
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = activePath,
                    onValueChange = { if (globalMode) globalPath = it else path = it },
                    label = {
                        Text(
                            stringResource(
                                when {
                                    globalMode -> MR.strings.global_library_path
                                    isFtp -> MR.strings.ftp_manga_url
                                    isSmb -> MR.strings.smb_manga_url
                                    else -> MR.strings.local_manga_path
                                },
                            ),
                        )
                    },
                    trailingIcon = {
                        if (activePath.isNotEmpty()) {
                            IconButton(
                                onClick = { if (globalMode) globalPath = "" else path = "" },
                                enabled = !state.isBusy,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.Cancel,
                                    contentDescription = stringResource(MR.strings.action_clear_path),
                                )
                            }
                        }
                    },
                    minLines = 2,
                    maxLines = 4,
                    enabled = !state.isBusy,
                )
                Text(
                    stringResource(
                        when {
                            globalMode && isFtp -> MR.strings.global_library_path_ftp_help
                            globalMode -> MR.strings.global_library_path_help
                            isFtp -> MR.strings.ftp_manga_url_help
                            isSmb -> MR.strings.smb_manga_url_help
                            else -> MR.strings.local_manga_path_help
                        },
                    ),
                )
                state.error?.let { Text(it) }
                if (state.isBusy) {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(MR.strings.local_manga_syncing))
                }
                if (!isRemote && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    TextButton(
                        onClick = {
                            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                            try {
                                context.startActivity(intent)
                            } catch (_: ActivityNotFoundException) {
                                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                            }
                        },
                        enabled = !state.isBusy,
                    ) {
                        Text(stringResource(MR.strings.local_manga_grant_access))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (globalMode) {
                        viewModel.addGlobal(globalPath)
                    } else {
                        viewModel.add(title, description, path)
                    }
                },
                enabled = !state.isBusy && (globalMode || (activePath.isNotBlank() && title.isNotBlank())),
            ) {
                Text(stringResource(MR.strings.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest, enabled = !state.isBusy) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}
