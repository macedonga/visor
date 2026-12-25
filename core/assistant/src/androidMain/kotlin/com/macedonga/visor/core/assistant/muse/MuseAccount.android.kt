package com.macedonga.visor.core.assistant.muse

import android.content.Context
import com.macedonga.visor.core.assistant.AssistantConfigStore

fun MuseAccount(context: Context, store: AssistantConfigStore, login: MetaAiLogin): MuseAccount =
    MuseAccount(context.getSharedPreferences("muse", Context.MODE_PRIVATE), store, login)
