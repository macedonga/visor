package com.macedonga.visor.display

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.PrompterLook
import com.macedonga.visor.core.connection.Teleprompter
import com.macedonga.visor.ui.paste
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The one script and how it shows, kept on the phone. */
@Singleton
class PrompterScript @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("teleprompter", Context.MODE_PRIVATE)
    private val _text = MutableStateFlow(prefs.getString(TEXT, "").orEmpty())
    val text: StateFlow<String> = _text.asStateFlow()
    private val _look = MutableStateFlow(
        PrompterLook().let { d ->
            PrompterLook(
                sizeSp = prefs.getFloat(SIZE, d.sizeSp.toFloat()).toDouble(),
                speed = prefs.getFloat(SPEED, d.speed.toFloat()).toDouble(),
                paged = prefs.getBoolean(PAGED, d.paged),
            )
        },
    )
    val look: StateFlow<PrompterLook> = _look.asStateFlow()

    fun setText(text: String) {
        _text.value = text
        prefs.edit().putString(TEXT, text).apply()
    }

    fun setLook(look: PrompterLook) {
        _look.value = look
        prefs.edit().putFloat(SIZE, look.sizeSp.toFloat()).putFloat(SPEED, look.speed.toFloat())
            .putBoolean(PAGED, look.paged).apply()
    }

    private companion object {
        const val TEXT = "text"
        const val SIZE = "size"
        const val SPEED = "speed"
        const val PAGED = "paged"
    }
}

/** The teleprompter's page, answered by the script kept here and the glasses' teleprompter. */
@HiltViewModel
class PrompterPageModel @Inject constructor(
    private val script: PrompterScript,
    private val prompter: Teleprompter,
    connection: GlassesConnection,
) : ViewModel(), PrompterModel {
    override val text = script.text
    override val look = script.look
    override val state = prompter.state
    override val glasses = connection.state
    override fun setText(text: String) = script.setText(text)
    override fun setLook(look: PrompterLook) = script.setLook(look)
    override fun show(text: String, look: PrompterLook) = prompter.show(text, look)
    override fun close() = prompter.close()
}

@Composable
fun PrompterRoute(model: PrompterPageModel = hiltViewModel()) {
    val context = LocalContext.current
    PrompterScreen(model, paste = { paste(context) })
}
