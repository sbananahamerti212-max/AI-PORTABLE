package eu.kanade.tachiyomi.ui.manga

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.roundedfilled.Cancel
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Per-manga path choice, explicit about what is active: the manga's own
 * local folder (absolute local path or complete FTP URL, typed/pasted as
 * text) or the global library path. The local path can be used, kept saved
 * without being used, or removed completely; the last two use the global
 * path. Saving applies immediately, with no restart or cache to clear.
 */
@Composable
fun DownloadPathOverrideDialog(
    initialPath: String,
    initialUseLocalPath: Boolean,
    globalPath: String,
    onDismissRequest: () -> Unit,
    onSave: (path: String, useLocalPath: Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    var path by remember(initialPath) { mutableStateOf(initialPath) }
    var useLocalPath by remember(initialPath, initialUseLocalPath) {
        mutableStateOf(initialUseLocalPath && initialPath.isNotBlank())
    }
    val localActiveNow = initialUseLocalPath && initialPath.isNotBlank()
    val canSave = path.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.download_path_override_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(
                        when {
                            localActiveNow -> MR.strings.download_path_active_local
                            globalPath.isNotBlank() -> MR.strings.download_path_active_global
                            else -> MR.strings.download_path_active_default
                        },
                    ),
                    fontWeight = FontWeight.Bold,
                )
                if (globalPath.isNotBlank()) {
                    Text(stringResource(MR.strings.download_path_global_value, globalPath))
                } else {
                    Text(stringResource(MR.strings.download_path_global_unset))
                }
                PathChoiceRow(
                    selected = useLocalPath,
                    label = stringResource(MR.strings.download_path_use_local),
                    onClick = { useLocalPath = true },
                )
                PathChoiceRow(
                    selected = !useLocalPath,
                    label = stringResource(
                        if (globalPath.isNotBlank()) {
                            MR.strings.download_path_keep_saved_use_global
                        } else {
                            MR.strings.download_path_keep_saved_use_default
                        },
                    ),
                    onClick = { useLocalPath = false },
                )
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(MR.strings.download_path_override_label)) },
                    trailingIcon = {
                        if (path.isNotEmpty()) {
                            IconButton(onClick = { path = "" }) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.Cancel,
                                    contentDescription = stringResource(MR.strings.action_clear_path),
                                )
                            }
                        }
                    },
                    minLines = 2,
                    maxLines = 4,
                )
                Text(stringResource(MR.strings.download_path_override_help))
                if (initialPath.isNotBlank()) {
                    TextButton(onClick = onRemove) {
                        Text(stringResource(MR.strings.download_path_remove_completely))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(path, useLocalPath) },
                enabled = canSave,
            ) {
                Text(stringResource(MR.strings.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun PathChoiceRow(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}
