package com.macedonga.visor.notify

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.macedonga.visor.core.identity.KeystoreSealer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The SMS app's conversations as its notifications show them, kept across restarts in a file sealed with a key of the
 * phone's keystore. Google Messages files RCS chats as restricted MMS rows that the phone's texts list cannot read, so
 * the Display's list takes these instead. Each chat keeps its newest messages, and the least recently updated chat goes
 * first.
 */
@Singleton
class RecentChats @Inject constructor(@ApplicationContext context: Context) {
    class Message(val text: String, val sender: String, val number: String, val time: Long, val outgoing: Boolean)

    class Chat(val id: String, val title: String, val group: Boolean, val numbers: List<String>, val messages: List<Message>)

    private val file = AtomicFile(File(context.filesDir, "recent_chats"))
    private val sealer = KeystoreSealer(alias = "visor.recent.chats")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var saving: Job? = null

    // Read under the lock on first use, so nothing is written over what an earlier run kept.
    private val chats: LinkedHashMap<String, Chat> by lazy(LazyThreadSafetyMode.NONE) { load() }

    /** Adds [incoming] (any order) to chat [id], newest first, without repeats. */
    @Synchronized
    fun remember(id: String, title: String, group: Boolean, numbers: List<String>, incoming: List<Message>) {
        val old = chats.remove(id)
        val messages = ((old?.messages.orEmpty()) + incoming)
            .distinctBy { it.time to it.text }
            .sortedByDescending { it.time }
            .take(MAX_MESSAGES)
        chats[id] = Chat(id, title, group, ((old?.numbers.orEmpty()) + numbers).distinct(), messages)
        while (chats.size > MAX_CHATS) chats.remove(chats.keys.first())
        // Notifications come in bursts: one write for each.
        saving?.cancel()
        saving = scope.launch {
            delay(SAVE_DELAY_MS)
            save()
        }
    }

    @Synchronized
    private fun save() {
        runCatching {
            val all = JSONArray(chats.values.map(::json))
            val sealed = sealer.seal(all.toString().encodeToByteArray())
            val out = file.startWrite()
            try {
                out.write(sealed)
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }.onFailure { Log.w("Visor", "Recent chats not saved: ${it.message}") }
    }

    private fun load(): LinkedHashMap<String, Chat> {
        val out = LinkedHashMap<String, Chat>()
        if (!file.baseFile.exists()) return out
        runCatching {
            val all = JSONArray(sealer.unseal(file.readFully()).decodeToString())
            for (i in 0 until all.length()) chat(all.getJSONObject(i)).let { out[it.id] = it }
        }.onFailure { Log.w("Visor", "Recent chats not read: ${it.message}") }
        return out
    }

    private fun json(c: Chat) = JSONObject().put("id", c.id).put("title", c.title).put("group", c.group).put("numbers", JSONArray(c.numbers))
        .put("messages", JSONArray(c.messages.map { JSONObject().put("text", it.text).put("sender", it.sender).put("number", it.number).put("time", it.time).put("out", it.outgoing) }))

    private fun chat(o: JSONObject): Chat {
        val numbers = o.getJSONArray("numbers")
        val messages = o.getJSONArray("messages")
        return Chat(
            o.getString("id"), o.getString("title"), o.getBoolean("group"), List(numbers.length()) { numbers.getString(it) },
            List(messages.length()) { i ->
                messages.getJSONObject(i).let { Message(it.getString("text"), it.getString("sender"), it.getString("number"), it.getLong("time"), it.getBoolean("out")) }
            },
        )
    }

    /** The chats, newest message first. */
    @Synchronized
    fun chats(): List<Chat> = chats.values.sortedByDescending { it.messages.firstOrNull()?.time ?: 0L }

    @Synchronized
    fun find(id: String): Chat? = chats[id]

    /** The one-to-one chat with the only one of [numbers], or the group of exactly them, if any. */
    @Synchronized
    fun withNumbers(numbers: List<String>): Chat? = chats.values.lastOrNull { it.isWith(numbers) }

    companion object {
        private const val MAX_CHATS = 60
        private const val MAX_MESSAGES = 100
        private const val SAVE_DELAY_MS = 2_000L

        /** Whether the chat's other side is [numbers], no more and no fewer: a group is not a chat with one of its members. */
        fun Chat.isWith(numbers: List<String>): Boolean =
            numbers.isNotEmpty() && this.numbers.isNotEmpty() && group == (numbers.size > 1) &&
                numbers.all { n -> this.numbers.any { sameNumber(n, it) } } && this.numbers.all { n -> numbers.any { sameNumber(n, it) } }

        /** Two numbers are one line when their last ten digits match. */
        fun sameNumber(a: String, b: String): Boolean {
            val x = a.filter(Char::isDigit).takeLast(10)
            return x.isNotEmpty() && x == b.filter(Char::isDigit).takeLast(10)
        }
    }
}
