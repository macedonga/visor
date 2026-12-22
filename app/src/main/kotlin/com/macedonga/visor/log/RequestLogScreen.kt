package com.macedonga.visor.log

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.macedonga.visor.connection.RequestLog
import com.macedonga.visor.ui.copy
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class RequestLogViewModel @Inject constructor(val log: RequestLog) : ViewModel()

/** The shared page over the app's request log; a tap puts the link on Android's clipboard. */
@Composable
fun RequestLogScreen(model: RequestLogViewModel = hiltViewModel()) {
    val context = LocalContext.current
    RequestLogPage(model.log) { copy(context, it, "url") }
}
