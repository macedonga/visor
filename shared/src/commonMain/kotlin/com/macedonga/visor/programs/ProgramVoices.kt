@file:OptIn(KitInternal::class)

package com.macedonga.visor.programs

import com.macedonga.visor.core.assistant.AppAnswer
import com.macedonga.visor.core.assistant.AppClaim
import com.macedonga.visor.core.assistant.AppVoices
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.VoiceReply
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.macedonga.visor.kit.server.Phrases
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull

/** The questions programs and VDK apps answer: each one's phrases while it listens, and the answers it gives. [labelOf] names it. */
open class ProgramVoices(private val labelOf: (String) -> String) : AppVoices {
    private class Offer(val app: String, val label: String, val phrases: List<String>, val requests: SendChannel<VoiceRequest>) {
        val words = phrases.map(Phrases::words)
    }

    private class Waiting(val app: String, val reply: CompletableDeferred<AppAnswer>)

    /** The [AppClaim.key]: the offer that matched, and its phrase that did. */
    private class Claimed(val offer: Offer, val phrase: String)

    private val monitor = Monitor()
    private var offers: List<Offer> = emptyList()
    private val waiting = HashMap<String, Waiting>()

    /** The apps that listen now. */
    protected fun listening(): Set<String> = offered().mapTo(HashSet()) { it.app }

    /** [app]'s questions for as long as it collects them. */
    fun offer(app: String, phrases: List<String>): Flow<VoiceRequest> = channelFlow {
        val offer = Offer(app, labelOf(app), phrases, channel)
        if (offer.words.all { it.isEmpty() }) throw KitException(ErrorCode.INVALID_PARAMS, "No phrase has a word in it.")
        monitor.locked { offers = offers + offer }
        awaitClose { monitor.locked { offers = offers - offer } }
    }

    fun reply(app: String, reply: VoiceReply) {
        val question = monitor.locked { waiting[reply.request] }?.takeIf { it.app == app } ?: throw KitException(
            ErrorCode.INVALID_PARAMS, "No question ${reply.request} is waiting: it was answered, or the glasses gave up on it.", reason = "expired",
        )
        question.reply.complete(AppAnswer(reply.text, reply.listen))
    }

    override fun claim(question: String): AppClaim? {
        val words = Phrases.words(question)
        val (offer, phrase) = offered().mapNotNull { o -> Phrases.best(words, o.words)?.let { o to it } }.maxByOrNull { (o, i) -> o.words[i].size } ?: return null
        return AppClaim(offer.label, Claimed(offer, offer.phrases[phrase]))
    }

    override suspend fun answer(claim: AppClaim, id: String, question: String, intent: String, budgetMs: Long): AppAnswer? {
        val (offer, phrase) = (claim.key as Claimed).let { it.offer to it.phrase }
        return await(offer.app, id, budgetMs) { offer.requests.trySend(VoiceRequest(id, question, phrase, intent.ifEmpty { null })).isSuccess }
    }

    /** Hands [app] the question [id] with [send], and waits for its answer; null when it was not sent or none came. */
    protected suspend fun await(app: String, id: String, budgetMs: Long, send: () -> Boolean): AppAnswer? {
        val reply = CompletableDeferred<AppAnswer>()
        monitor.locked { waiting[id] = Waiting(app, reply) }
        try {
            if (!send()) return null
            return withTimeoutOrNull(budgetMs) { reply.await() }
        } finally {
            monitor.locked { waiting.remove(id) }
        }
    }

    private fun offered(): List<Offer> = monitor.locked { offers }
}
