@file:OptIn(KitInternal::class)

package com.macedonga.visor.outside

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import com.macedonga.visor.core.assistant.AppAnswer
import com.macedonga.visor.core.assistant.AppClaim
import com.macedonga.visor.computers.ToolOffers
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.VoiceLaunch
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.Notice
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.VoiceRequest
import com.macedonga.visor.kit.server.Phrases
import com.macedonga.visor.notify.GlassesNotification
import com.macedonga.visor.programs.ProgramVoices
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The questions VDK apps answer. An app that is not running is started for a phrase its activity declares
 * ([VoiceLaunch]), as DAT's voice invocations start one.
 */
@Singleton
class KitVoices @Inject constructor(
    @ApplicationContext private val context: Context,
    private val grants: KitGrants,
) : ProgramVoices(grants::labelOf) {
    /** An activity that declares phrases, in an app granted the voice scope. */
    private class Declared(val app: String, val label: String, val activity: ComponentName, val phrases: List<String>) {
        val words = phrases.map(Phrases::words)
    }

    /** The [AppClaim.key] of a question that starts an app. */
    private class Launch(val declared: Declared, val phrase: String)

    // Read again at most every 30 seconds: claim runs for every question and must stay quick.
    @Volatile
    private var declared: List<Declared> = emptyList()

    @Volatile
    private var declaredAt = 0L

    override fun claim(question: String): AppClaim? {
        super.claim(question)?.let { return it }
        val words = Phrases.words(question)
        // An app that listens now answers its own phrases; the declared ones start an app that does not.
        val listening = listening()
        val (launch, phrase) = declared().filter { it.app !in listening }
            .mapNotNull { d -> Phrases.best(words, d.words)?.let { d to it } }
            .maxByOrNull { (d, i) -> d.words[i].size } ?: return null
        return AppClaim(launch.label, Launch(launch, launch.phrases[phrase]))
    }

    override suspend fun answer(claim: AppClaim, id: String, question: String, intent: String, budgetMs: Long): AppAnswer? {
        val key = claim.key as? Launch ?: return super.answer(claim, id, question, intent, budgetMs)
        return await(key.declared.app, id, budgetMs) { start(key.declared.activity, VoiceRequest(id, question, key.phrase, intent.ifEmpty { null })) }
    }

    // Visor's companion device association lets it start an activity from the background.
    private fun start(activity: ComponentName, request: VoiceRequest): Boolean = try {
        context.startActivity(
            Intent(VoiceLaunch.ACTION).setComponent(activity).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(VoiceLaunch.EXTRA_REQUEST, KitJson.encodeToString(VoiceRequest.serializer(), request)),
        )
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }

    private fun declared(): List<Declared> {
        val now = System.currentTimeMillis()
        if (now - declaredAt < DECLARED_TTL_MS) return declared
        val pm = context.packageManager
        declared = pm.queryIntentActivities(Intent(VoiceLaunch.ACTION), PackageManager.GET_META_DATA).mapNotNull { info ->
            val activity = info.activityInfo
            if (Scope.VOICE !in grants.scopesOf(activity.packageName)) return@mapNotNull null
            val array = activity.metaData?.getInt(VoiceLaunch.PHRASES)?.takeIf { it != 0 } ?: return@mapNotNull null
            val phrases = try {
                pm.getResourcesForApplication(activity.applicationInfo).getStringArray(array).toList()
            } catch (e: Resources.NotFoundException) {
                // The meta-data names something that is not a string array.
                return@mapNotNull null
            }
            Declared(activity.packageName, grants.labelOf(activity.packageName), ComponentName(activity.packageName, activity.name), phrases)
        }
        declaredAt = now
        return declared
    }

    private companion object {
        const val DECLARED_TTL_MS = 30_000L
    }
}

/** The tools VDK apps offer the assistant's model, while they offer them, and the answers to their calls. */
@Singleton
class KitTools @Inject constructor(grants: KitGrants) : ToolOffers(grants::labelOf)

/** VDK apps' notifications on the Display; glasses without a display show none of an app's. */
@Singleton
class KitNotices @Inject constructor(private val connection: GlassesConnection, private val grants: KitGrants) {
    // What each shown notification was sent with, which its removal must name.
    private val shown = ConcurrentHashMap<String, String>()

    fun post(app: String, notice: Notice) {
        ready()
        val key = keyOf(app, notice.id)
        val note = GlassesNotification(
            key = key,
            pkg = app,
            appName = grants.labelOf(app),
            title = notice.title,
            text = notice.text,
            postTime = System.currentTimeMillis(),
            type = GlassesNotification.TYPE_MIRRORED,
            provider = GlassesNotification.PROVIDER_MIRRORED,
        )
        shown[key] = note.uuid
        val envelope = note.envelope()
        connection.submit { it.sendOnService(GlassesNotification.SVC, GlassesNotification.MT_UPSERT_CHUNK, envelope) }
    }

    fun remove(app: String, id: String) {
        ready()
        val key = keyOf(app, id)
        val uuid = shown.remove(key) ?: return
        val removal = GlassesNotification.removal(key, GlassesNotification.PROVIDER_MIRRORED, uuid)
        connection.submit { it.sendOnService(GlassesNotification.SVC, GlassesNotification.MT_REMOVE, removal) }
    }

    private fun ready() {
        val state = connection.state.value
        if (state.link != LinkState.READY) throw KitException(ErrorCode.NOT_CONNECTED, "The glasses are not connected.")
        if (!isDisplayBuild(state.info?.build)) throw KitException(ErrorCode.UNSUPPORTED, "Glasses without a display show no notifications of apps.")
    }

    private fun keyOf(app: String, id: String) = "kit:$app:$id"
}
