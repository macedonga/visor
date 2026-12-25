package com.macedonga.visor.metaai

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Reminders
import com.macedonga.visor.core.connection.GlassesConnection
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The Meta AI pages' model on Android: the common diary, alive as long as the pages are. */
@HiltViewModel
class MetaAiModel @Inject constructor(
    assistant: Assistant,
    connection: GlassesConnection,
    store: AssistantConfigStore,
    reminders: Reminders,
    @ApplicationContext context: Context,
) : ViewModel() {

    private val prefs = context.getSharedPreferences("meta_ai", Context.MODE_PRIVATE)

    val diary = MetaAiDiary(
        assistant, reminders, connection.state, store.config, viewModelScope,
        object : MetaAiDiary.SpokenPace {
            override fun read(): Float = prefs.getFloat("speech_cps", 0f)
            override fun keep(cps: Float) = prefs.edit().putFloat("speech_cps", cps).apply()
        },
    )

    override fun onCleared() = diary.finishDelete()
}
