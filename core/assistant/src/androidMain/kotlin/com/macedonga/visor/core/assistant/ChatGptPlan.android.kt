package com.macedonga.visor.core.assistant

import android.content.Context

fun ChatGptPlan(context: Context, store: AssistantConfigStore): ChatGptPlan =
    ChatGptPlan(context.getSharedPreferences("chatgpt_plan", Context.MODE_PRIVATE), store)
