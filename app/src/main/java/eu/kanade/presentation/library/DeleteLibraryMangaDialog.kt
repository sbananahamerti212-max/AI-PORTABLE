package eu.kanade.presentation.library

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun DeleteLibraryMangaDialog(
    allowFileDeletion: Boolean,
    onAllowFileDeletionChange: (Boolean) -> Unit,
    onDismissRequest: () -> Unit,
    onConfirm: (Boolean, Boolean) -> Unit,
) {
    var deleteFromLibrary by remember { mutableStateOf(false) }
    var deleteChapters by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                enabled = deleteFromLibrary || (allowFileDeletion && deleteChapters),
                onClick = {
                    onDismissRequest()
                    onConfirm(
                        deleteFromLibrary,
                        // Files are only ever deleted with the emergency
                        // toggle manually enabled, local manga included.
                        allowFileDeletion && deleteChapters,
                    )
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        title = {
            Text(text = stringResource(MR.strings.action_remove))
        },
        text = {
            Column {
                LabeledCheckbox(
                    label = stringResource(MR.strings.manga_from_library),
                    checked = deleteFromLibrary,
                    onCheckedChange = { deleteFromLibrary = it },
                )
                // Emergency button: off by default, never automatic. While
                // off, no file or folder is deleted; while on, deleting the
                // manga/index may delete its complete path.
                LabeledCheckbox(
                    label = "Permitir exclusão",
                    checked = allowFileDeletion,
                    onCheckedChange = onAllowFileDeletionChange,
                )
                Text(
                    text = if (allowFileDeletion) {
                        "Exclusão permitida: apagar os capítulos exclui o caminho " +
                            "completo do mangá (local ou FTP), incluindo capa e metadados."
                    } else {
                        "Exclusão desativada: nenhum arquivo ou pasta será apagado."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (allowFileDeletion) {
                    LabeledCheckbox(
                        label = stringResource(MR.strings.downloaded_chapters),
                        checked = deleteChapters,
                        onCheckedChange = { deleteChapters = it },
                    )
                }
            }
        },
    )
}
