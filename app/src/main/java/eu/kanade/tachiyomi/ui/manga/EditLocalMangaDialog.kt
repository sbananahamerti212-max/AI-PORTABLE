package eu.kanade.tachiyomi.ui.manga

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun EditLocalMangaDialog(
    manga: Manga,
    onDismissRequest: () -> Unit,
    onSave: (title: String, description: String, path: String) -> Unit,
) {
    val context = LocalContext.current
    var title by remember(manga.id) { mutableStateOf(manga.title) }
    var description by remember(manga.id) { mutableStateOf(manga.description.orEmpty()) }
    var path by remember(manga.id) { mutableStateOf(manga.url) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.edit_local_manga_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(MR.strings.local_manga_name)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(stringResource(MR.strings.local_manga_description)) },
                    minLines = 2,
                    maxLines = 4,
                )
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(stringResource(MR.strings.local_manga_path)) },
                    minLines = 2,
                    maxLines = 4,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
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
                    ) {
                        Text(stringResource(MR.strings.local_manga_grant_access))
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, description, path) },
                enabled = title.isNotBlank() && path.isNotBlank(),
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
