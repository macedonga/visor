package com.macedonga.visor.core.assistant.agents

import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.agents.AgentError.Why
import com.macedonga.visor.core.assistant.objects
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** ChatGPT's own page in a web view of this app's, where the wearer signed in. It holds the sign-in; Visor never reads it. */
interface DotPage {
    /** Runs [script], the body of an async function, on chatgpt.com: the JSON it returned. Throws when the page cannot load. */
    suspend fun run(script: String): String

    /** Signs out and forgets the page. */
    fun forget()
}

object ChatGptPage {
    const val HOME = "https://chatgpt.com/"

    /** Where a sign-in starts: [HOME] lets anyone chat signed out, and asks nobody to log in. */
    const val LOGIN = "https://chatgpt.com/auth/login"

    /** The body of an async function telling whether somebody is signed in on the page it runs on. */
    const val SIGNED_IN = "if (location.origin !== 'https://chatgpt.com') return { yes: false };" +
        "const r = await fetch('/api/auth/session', { cache: 'no-store' }); const s = r.ok ? await r.json() : {}; return { yes: !!s.accessToken };"
}

/** A dot of the signed-in account. */
data class Dot(val id: String, val name: String, val account: String)

/**
 * A ChatGPT dot. OpenAI has no API for one, so Visor writes in its chat as ChatGPT's page does, from that page. It can
 * stop working whenever the page changes.
 */
internal class DotLink(private val agent: Agent, private val page: DotPage, private val events: AgentEvents) : AgentLink {
    // A reply names no question, so two at once could swap answers.
    private val turn = Mutex()

    override suspend fun check() {
        page.call(agent.name, "const d = await api('/tbo/' + a.dot); return { ok: d.id === a.dot };", arguments()).also { events.phase(AgentStatus.Phase.READY) }
    }

    private fun arguments() = JSONObject().put("dot", agent.dot).put("account", agent.account)

    override suspend fun ask(task: AgentTask): String = turn.withLock {
        try {
            val sent = page.call(agent.name, SEND, arguments().put("text", "${task.how}\n\n${task.text}").put("id", Uuid.random().toString()).apply { task.image?.let { put("image", Base64.encode(it)) } })
            events.phase(AgentStatus.Phase.READY)
            val at = arguments().put("room", sent.getString("room")).put("message", sent.getString("message"))
            var wait = 700L
            var lost = 0
            while (true) {
                delay(wait)
                wait = (wait * 5 / 4).coerceAtMost(4_000)
                val heard = try {
                    page.call(agent.name, READ, at).also { lost = 0 }
                } catch (e: AgentError) {
                    if (e.why != Why.UNREACHABLE || ++lost > 30) throw e
                    continue
                }
                heard.optString("text").trim().takeIf { it.isNotEmpty() }?.let { return it }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        } catch (e: AgentError) {
            events.phase(
                when (e.why) {
                    Why.SIGN_IN -> AgentStatus.Phase.SIGN_IN
                    Why.REFUSED -> AgentStatus.Phase.REFUSED
                    else -> AgentStatus.Phase.UNREACHABLE
                },
            )
            throw e
        }
    }

    companion object {
        /** The dots of the account signed in on [page]. */
        suspend fun list(page: DotPage): List<Dot> =
            page.call("", "const l = await api('/tbo?limit=25&include_room_preview=false'); return { account: s.account.id, items: (l.items || []).map(i => ({ id: i.id, name: i.display_name || '' })) };", JSONObject())
                .let { found ->
                    found.optJSONArray("items")?.objects().orEmpty().filter { it.optString("id").isNotEmpty() }
                        .map { Dot(it.getString("id"), it.optString("name").trim().take(40).ifEmpty { "Dot" }, found.optString("account")) }
                }

        /** Runs [body] with `s`, the page's session, `a`, the [arguments], and `api`, a request to ChatGPT as its page makes them. */
        private suspend fun DotPage.call(name: String, body: String, arguments: JSONObject): JSONObject {
            // A slash in "</script>" or a line separator would end the literal early.
            val literal = arguments.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
            val answer = try {
                JSONObject(run("const a = $literal;\n$PREPARE\ntry { $body } catch (e) { return { error: e.status ? 'http' : 'network', status: e.status || 0 }; }"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AgentError(Why.UNREACHABLE, name, e.message ?: "ChatGPT's page did not load")
            }
            val status = answer.optInt("status")
            when (answer.optString("error")) {
                "" -> return answer
                "login" -> throw AgentError(Why.SIGN_IN, name, "signed out of ChatGPT")
                "http" -> throw AgentError(if (status == 401) Why.SIGN_IN else if (status == 403 || status == 404) Why.REFUSED else Why.FAILED, name, "ChatGPT answered $status")
                else -> throw AgentError(Why.UNREACHABLE, name, "no connection to ChatGPT")
            }
        }

        private val PREPARE = """
            if (location.origin !== 'https://chatgpt.com') return { error: 'network' };
            let s;
            try {
              const r = await fetch('/api/auth/session', { cache: 'no-store' });
              if (!r.ok) return { error: 'http', status: r.status };
              s = await r.json();
            } catch (e) { return { error: 'network' }; }
            if (!s || !s.accessToken || !s.account || !s.account.id) return { error: 'login' };
            if (a.account && a.account !== s.account.id) return { error: 'login' };
            const api = async (path, body) => {
              const headers = { Authorization: 'Bearer ' + s.accessToken, 'ChatGPT-Account-Id': s.account.id };
              const form = body instanceof FormData;
              if (body && !form) headers['Content-Type'] = 'application/json';
              const r = await fetch('/backend-api' + path, { method: body ? 'POST' : 'GET', headers, cache: 'no-store', body: body ? (form ? body : JSON.stringify(body)) : undefined });
              if (!r.ok) throw { status: r.status };
              return r.json();
            };
        """.trimIndent()

        private val SEND = """
            const d = await api('/tbo/' + a.dot);
            const room = d.messaging_room_id;
            if (!room) return { error: 'http', status: 404 };
            const files = [];
            if (a.image) {
              const form = new FormData();
              form.append('file', new Blob([Uint8Array.from(atob(a.image), c => c.charCodeAt(0))], { type: 'image/jpeg' }), 'glasses.jpg');
              files.push({ type: 'file', file_id: (await api('/messaging/rooms/' + room + '/files', form)).id });
            }
            const m = await api('/messaging/rooms/' + room + '/messages', { content: { text: a.text, attachments: files }, request_id: a.id, idempotency_token: a.id });
            return { room, message: m.id || m.message_id };
        """.trimIndent()

        // The dot's rows after the question, the first with words; one in reply to another message is not for it.
        private val READ = """
            const l = await api('/messaging/rooms/' + a.room + '/messages?limit=32&after=' + encodeURIComponent(a.message));
            for (const m of l.items || l.data || []) {
              if ((m.id || m.message_id) === a.message) continue;
              if (m.role !== 'assistant' && !String(m.account_user_id || '').startsWith('calpico-member-')) continue;
              const to = m.reply_to_message_id || (m.message_metadata || {}).reply_to_message_id;
              if (to && to !== a.message) continue;
              const text = ((m.content || {}).text || m.text || '').trim();
              if (text) return { text };
            }
            return {};
        """.trimIndent()
    }
}
