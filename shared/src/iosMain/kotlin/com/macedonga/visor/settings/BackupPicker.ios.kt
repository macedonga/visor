@file:OptIn(ExperimentalForeignApi::class)

package com.macedonga.visor.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.macedonga.visor.shared.toByteArray
import com.macedonga.visor.shared.toData
import com.macedonga.visor.shared.topController
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeJSON
import platform.UniformTypeIdentifiers.UTTypePlainText
import platform.darwin.NSObject

/** The iPhone's Files: a new backup is saved where the person puts it, a saved one is picked from there. */
@Composable
actual fun rememberBackupPicker(onCreate: (BackupPlace?) -> Unit, onOpen: (BackupPlace?) -> Unit): BackupPicker {
    val created by rememberUpdatedState(onCreate)
    val opened by rememberUpdatedState(onOpen)
    return remember {
        BackupPicker(
            create = { name -> created(ExportedFile(name)) },
            open = {
                present(UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeJSON, UTTypePlainText, UTTypeData), asCopy = true)) { url ->
                    opened(url?.let { PickedFile(readFile(it)) })
                }
            },
        )
    }
}

/** A file picked in Files, read while the picker still lends it. */
private class PickedFile(private val bytes: ByteArray?) : BackupPlace {
    override suspend fun write(bytes: ByteArray) = error("a picked backup is only read")
    override suspend fun read(): ByteArray = bytes ?: error("the file did not read")
}

/** A new backup: written under [name], then handed to Files to keep where the person says. */
private class ExportedFile(private val name: String) : BackupPlace {
    override suspend fun write(bytes: ByteArray) {
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + name)
        check(bytes.toData().writeToURL(url, atomically = true)) { "the backup did not write" }
        try {
            val kept = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { done ->
                    present(UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)) { done.resume(it != null) }
                }
            }
            // Put away without a place: nothing was saved, and nothing to say.
            if (!kept) throw CancellationException("not kept")
        } finally {
            NSFileManager.defaultManager.removeItemAtURL(url, null)
        }
    }

    override suspend fun read(): ByteArray = error("a new backup is only written")
}

private fun readFile(url: NSURL): ByteArray? {
    val scoped = url.startAccessingSecurityScopedResource()
    try {
        return NSData.dataWithContentsOfURL(url)?.toByteArray()
    } finally {
        if (scoped) url.stopAccessingSecurityScopedResource()
    }
}

private fun present(picker: UIDocumentPickerViewController, onPicked: (NSURL?) -> Unit) {
    val top = topController() ?: return onPicked(null)
    picker.delegate = Answer(onPicked)
    top.presentViewController(picker, animated = true, completion = null)
}

// The picker holds its delegate weakly: each is kept here until it answers.
private val waiting = mutableSetOf<Answer>()

private class Answer(private val onPicked: (NSURL?) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    init {
        waiting += this
    }

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        waiting -= this
        onPicked(didPickDocumentsAtURLs.firstOrNull() as? NSURL)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        waiting -= this
        onPicked(null)
    }
}
