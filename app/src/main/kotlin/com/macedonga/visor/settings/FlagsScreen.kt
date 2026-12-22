package com.macedonga.visor.settings

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.core.media.GlassesConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class FlagsViewModel @Inject constructor(
    private val config: GlassesConfig,
    @ApplicationContext private val context: Context,
) : ViewModel(), FlagsModel {
    override val view: StateFlow<FlagsView> = config.state.map(::flagsViewOf).stateIn(viewModelScope, SharingStarted.Eagerly, flagsViewOf(config.state.value))

    private val _notes = MutableStateFlow<Map<String, FlagNote>>(emptyMap())

    /** What each checked param does. */
    override val notes: StateFlow<Map<String, FlagNote>> = _notes.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _notes.value = runCatching { flagNotes(context.assets.open("mobileconfig_notes.json").bufferedReader().use { it.readText() }) }.getOrDefault(emptyMap())
        }
    }

    override fun read() = config.read(asked = true)
    override fun apply(changes: Map<String, Any>) = config.apply(changes)
    override fun restore() = config.restore()
}

/** The shared page over the glasses' configuration as Android reads it from a bug report, and Visor's notes on it. */
@Composable
fun FlagsScreen(model: FlagsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    FlagsPage(model) { at -> DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH) }
}
