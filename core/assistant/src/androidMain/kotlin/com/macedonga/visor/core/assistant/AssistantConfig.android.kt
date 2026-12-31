package com.macedonga.visor.core.assistant

import android.content.Context
import android.util.AtomicFile
import com.macedonga.visor.core.identity.SealLostException
import com.macedonga.visor.core.identity.Sealer
import java.io.FileNotFoundException

fun AssistantConfigStore(context: Context, sealer: Sealer): AssistantConfigStore =
    AssistantConfigStore(context.getSharedPreferences("assistant", Context.MODE_PRIVATE), object : CodexPlatform {
        private val file = AtomicFile(context.noBackupFilesDir.resolve("codex-voice.sealed"))

        override fun read(): ByteArray? = try {
            sealer.unseal(file.readFully())
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SealLostException) {
            null
        }

        override fun write(data: ByteArray?) {
            if (data == null) return file.delete()
            val bytes = sealer.seal(data)
            val out = file.startWrite()
            try {
                out.write(bytes)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }

        override fun peer(receive: (String) -> Unit): CodexPeer = AndroidCodexPeer(context, receive)
    })
