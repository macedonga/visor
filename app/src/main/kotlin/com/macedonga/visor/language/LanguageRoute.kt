package com.macedonga.visor.language

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.connection.GlassesConnection
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** The language page, answered by the installer and the assistant's settings. */
@HiltViewModel
class LanguageViewModel @Inject constructor(
    private val installer: LanguageInstaller,
    connection: GlassesConnection,
    private val assistant: AssistantConfigStore,
) : ViewModel(), LanguageModel {
    override val glasses = connection.state
    override val work = installer.work
    override val installed = installer.installed
    override val offers = installer.offers
    override val offersProblem = installer.offersProblem
    override val voicePhotos get() = assistant.config.value.voicePhotos
    override fun allowVoicePhotos() = assistant.update { it.copy(voicePhotos = true) }
    override fun refreshOffers() = installer.refreshOffers()
    override fun install(language: GlassesLanguage) = installer.install(language)
    override fun use(voice: GlassesVoice) = installer.use(voice)
    override fun cancel() = installer.cancel()
    override fun dismiss() = installer.dismiss()
}

@Composable
fun LanguageRoute(model: LanguageViewModel = hiltViewModel()) = LanguageScreen(model)
