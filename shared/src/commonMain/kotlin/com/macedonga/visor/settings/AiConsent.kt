package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.assistant.AiService
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.CODEX_VOICE
import com.macedonga.visor.core.assistant.services
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource

/**
 * Asks once for each service set up to answer that the person has not answered for yet: at each phone's root, so it
 * comes when a provider is set or changed, and for a setup made before the question existed, at the next open.
 */
@Composable
fun AiConsentAsk(store: AssistantConfigStore) {
    val config by store.config.collectAsStateWithLifecycle()
    val consent by store.consent.collectAsStateWithLifecycle()
    val asked = config.services.firstOrNull { it.id !in consent }?.takeIf { config.enabled } ?: return
    AiConsentSheet(asked) { store.answer(asked, it) }
}

/** What goes to [service] with each question, and the person's answer: Allow, or Not now. */
@Composable
fun AiConsentSheet(service: AiService, onAnswer: (Boolean) -> Unit) {
    VisorSheet({ onAnswer(false) }) {
        SheetBody {
            val voice = service == CODEX_VOICE
            SheetTitle(
                stringResource(Res.string.ai_consent_title, service.name),
                if (voice) stringResource(Res.string.ai_codex_voice_sub) else stringResource(Res.string.ai_consent_text, service.name),
            )
            Column(Modifier.padding(horizontal = SIDE).padding(bottom = 12.dp)) {
                if (!voice) for (what in listOf(Res.string.ai_consent_words, Res.string.ai_consent_photo, Res.string.ai_consent_memory, Res.string.ai_consent_tools)) {
                    Text("•  " + stringResource(what), style = Visor.type.body, color = Visor.colors.textPrimary, modifier = Modifier.padding(bottom = 8.dp))
                }
                Text(
                    stringResource(Res.string.ai_consent_terms, service.name), style = Visor.type.body, color = Visor.colors.textSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        SheetAnswers(stringResource(Res.string.allow), { onAnswer(true) }, stringResource(Res.string.ai_consent_not_now), { onAnswer(false) })
    }
}

/** Whether [service] gets questions: turned on, the sheet says what goes first; turned off, nothing goes to it. */
@Composable
internal fun ConsentRow(store: AssistantConfigStore, service: AiService) {
    val consent by store.consent.collectAsStateWithLifecycle()
    val allowed = consent[service.id] == true
    var asking by remember { mutableStateOf(false) }
    ToggleRow(
        stringResource(Res.string.ai_consent_row, service.name), allowed,
        onChange = { on -> if (on) asking = true else store.answer(service, false) },
        sub = if (allowed) null else stringResource(Res.string.ai_consent_row_off, service.name),
    )
    if (asking) {
        AiConsentSheet(service) {
            store.answer(service, it)
            asking = false
        }
    }
}
