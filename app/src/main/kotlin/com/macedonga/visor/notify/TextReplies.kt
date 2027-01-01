package com.macedonga.visor.notify

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Each chat's reply action, by the thread the glasses answer with, while its notification is up. */
@Singleton
class TextReplies @Inject constructor() {
    private val byThread = ConcurrentHashMap<String, Pair<String, Notification.Action>>()
    // A reply sent and not yet seen taken: the app updates or removes its notification when it takes one.
    private val awaiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    // Chats of other apps the glasses got as phone messages, newest last.
    private val chats = LinkedHashSet<String>()

    fun put(thread: String, key: String, action: Notification.Action) {
        byThread[thread] = key to action
    }

    /** [thread] is a chat of another app, though the glasses take it for a phone message (#296). */
    fun chat(thread: String) = synchronized(chats) {
        chats.remove(thread)
        chats.add(thread)
        if (chats.size > MAX_CHATS) chats.remove(chats.first())
    }

    fun isChat(thread: String) = synchronized(chats) { thread in chats }

    /** The notification [key] is gone, and its reply with it. */
    fun remove(key: String) {
        touched(key)
        byThread.values.removeIf { it.first == key }
    }

    /** The app posted the notification [key] again. */
    fun touched(key: String) {
        byThread.forEach { (thread, entry) -> if (entry.first == key) awaiting.remove(thread)?.complete(Unit) }
    }

    /** Whether the app took the last reply sent in [thread] within [ms]. Firing its reply says nothing about that (#105). */
    suspend fun taken(thread: String, ms: Long): Boolean {
        val wait = awaiting[thread] ?: return true
        return withTimeoutOrNull(ms) { wait.await() } != null
    }

    fun has(thread: String) = byThread.containsKey(thread)

    /** The reply action of the notification [key], while it is up. */
    fun byKey(key: String): Notification.Action? = byThread.values.firstOrNull { it.first == key }?.second

    /** Sends [text] in [thread] through the app's reply; null when it went, else why not. */
    fun reply(context: Context, thread: String, text: String): String? {
        val action = byThread[thread]?.second ?: return "No reply in that conversation"
        awaiting[thread] = CompletableDeferred()
        return send(context, action, text)
    }

    /** Sends [text] through [action]; null when it went, else why not. */
    fun send(context: Context, action: Notification.Action, text: String): String? {
        val inputs = action.remoteInputs ?: return "The app gives no reply field"
        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val fill = Intent()
        RemoteInput.addResultsToIntent(inputs, fill, results)
        return runCatching { action.actionIntent.send(context, 0, fill) }.exceptionOrNull()?.let { it.message ?: it.toString() }
    }

    private companion object {
        const val MAX_CHATS = 300
    }
}
