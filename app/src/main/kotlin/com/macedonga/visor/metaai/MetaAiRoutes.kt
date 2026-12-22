package com.macedonga.visor.metaai

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel

/** Meta AI: the diary by day, newest first, with the composer at the foot. */
@Composable
fun MetaAiScreen(onSettings: () -> Unit, onMemories: () -> Unit, onSession: (String) -> Unit, model: MetaAiModel = hiltViewModel()) =
    WithAssistantPhone { MetaAiPage(model.diary, onSettings, onMemories, onSession) }

/** What the assistant keeps about the wearer. */
@Composable
fun MemoriesScreen(model: MetaAiModel = hiltViewModel()) = WithAssistantPhone { MemoriesPage(model.diary) }

/** One Live AI session in full. */
@Composable
fun LiveSessionScreen(conversation: String, onMemories: () -> Unit, model: MetaAiModel = hiltViewModel()) =
    WithAssistantPhone { LiveSessionPage(model.diary, conversation, onMemories) }
