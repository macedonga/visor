@file:OptIn(KitInternal::class)

package com.macedonga.visor.phone

import android.content.Context
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.dat.ToolkitSession
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutAlign
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.settings.ConfirmOnDisplay
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Asks on the Display before the assistant calls or texts someone, when the wearer chose that (#106). */
@Singleton
class DisplayConfirm @Inject constructor(
    @ApplicationContext private val context: Context,
    private val choice: ConfirmOnDisplay,
    private val toolkit: Provider<ToolkitSession>,
    private val glasses: Provider<GlassesConnection>,
    private val cards: DisplayCards,
    private val log: EventLog,
) {
    /**
     * Null when the call or text may go: the wearer tapped [go], or confirming is off or the glasses have no display.
     * Otherwise what the model is told instead.
     */
    suspend fun ask(title: String, detail: String, go: String, subject: String): HandsetDone? {
        if (!choice.on.value || !isDisplayBuild(glasses.get().state.value.info?.build)) return null
        val screen = Layout {
            padding = 48
            gap = 16
            text(title) { style = LayoutStyle.HEADING; maxLines = 2 }
            text(detail) { style = LayoutStyle.BODY; maxLines = 6 }
            buttons {
                align = LayoutAlign.CENTER
                button(CANCEL, context.getString(R.string.confirm_cancel)) { style = LayoutStyle.SECONDARY }
                button(GO, go) { primary = true }
            }
        }
        // A calendar or weather card would hold the screen, and its end would take this one down.
        cards.dismiss()
        val session = toolkit.get()
        val answer = try {
            withTimeoutOrNull(WAIT_MS) {
                coroutineScope {
                    // Listening before the card shows, so a quick tap is not missed.
                    val tap = async(start = CoroutineStart.UNDISPATCHED) { session.clicks(APP).first { it.id == GO || it.id == CANCEL } }
                    session.show(APP, screen)
                    tap.await().id
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.add("Phone: the confirm card did not show on the Display: ${e.message}")
            return HandsetDone(
                "The confirm card could not show on the Display (${e.message}), so nothing went. The wearer can turn off " +
                    "Confirm calls and texts on the Display in Visor's Meta AI settings.",
                failed = true, subject = subject,
            )
        } finally {
            withContext(NonCancellable) { runCatching { session.close(APP) } }
        }
        log.add("Phone: ${if (answer == GO) "confirmed" else if (answer == CANCEL) "cancelled" else "no answer to"} \"$title\" on the Display")
        return when (answer) {
            GO -> null
            CANCEL -> HandsetDone("The wearer cancelled it on the Display. Say only that, in a few words.", subject = subject)
            else -> HandsetDone("The wearer did not confirm it on the Display in time, so nothing went. Say so briefly.", subject = subject)
        }
    }

    private companion object {
        const val APP = "com.macedonga.visor"
        const val GO = "go"
        const val CANCEL = "cancel"
        // Inside the glasses' wait for an answer, with time left for the model to speak after.
        const val WAIT_MS = 20_000L
    }
}
