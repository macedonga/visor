package com.macedonga.visor.core.assistant.mcp

import android.content.Context

fun McpStore(context: Context): McpStore = McpStore(context.getSharedPreferences("mcp", Context.MODE_PRIVATE))
