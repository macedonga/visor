package com.macedonga.visor.settings

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android's document picker: a new file where the person says, or a file they pick. */
@Composable
actual fun rememberBackupPicker(onCreate: (BackupPlace?) -> Unit, onOpen: (BackupPlace?) -> Unit): BackupPicker {
    val resolver = LocalContext.current.contentResolver
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> onCreate(uri?.let { DocumentPlace(resolver, it) }) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> onOpen(uri?.let { DocumentPlace(resolver, it) }) }
    return remember(create, open) { BackupPicker(create = { create.launch(it) }, open = { open.launch(arrayOf("application/json", "text/plain", "*/*")) }) }
}

private class DocumentPlace(private val resolver: ContentResolver, private val uri: Uri) : BackupPlace {
    override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
        (resolver.openOutputStream(uri, "wt") ?: error("no stream")).use { it.write(bytes) }
    }

    override suspend fun read(): ByteArray = withContext(Dispatchers.IO) {
        (resolver.openInputStream(uri) ?: error("no stream")).use { it.readBytes() }
    }
}
