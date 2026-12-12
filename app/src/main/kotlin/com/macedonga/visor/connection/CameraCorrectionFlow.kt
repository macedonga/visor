package com.macedonga.visor.connection

import android.content.Context
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.media.AirshipReceiver
import com.macedonga.visor.core.media.CameraCorrection
import com.macedonga.visor.core.media.GlassesConfig
import com.macedonga.visor.core.media.ConfigWrites
import com.macedonga.visor.core.media.StaleRetirement
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.LinkState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * The assistant camera correction a person asks for by hand, in two steps: a check that asks the glasses for one
 * full report and reads it, then a separate confirmation that sends. Neither runs on its own, and a check never
 * sends: after a restart the same check says whether the switch took, and still waits for the person.
 *
 * The report it asks for is taken out of the airship stream before the ordinary reader and Downloads see it, so
 * the configuration cache is not filled from a report fetched for this one question, and nothing falls back to it
 * when the report is late or cannot be copied. A report is only taken when it was asked for, arrived whole, names
 * the pair this phone is paired with and is talking to, and was made after the request. The glasses' own tables
 * are kept before anything is sent, and a transfer only means the bytes arrived.
 */
@Singleton
class CameraCorrectionFlow @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val airship: AirshipReceiver,
    private val media: MediaImport,
    private val config: GlassesConfig,
) {
    enum class Phase { IDLE, CHECKING, CONFIRM, SENDING, NOT_PRESENT, ABSENT, ALREADY_OFF, SENT, FAILED }

    /** [detail] is the developer's reason for a failure, shown under the localized words. */
    data class State(val phase: Phase = Phase.IDLE, val detail: String = "")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    @Volatile
    private var generation = 0
    private var job: Job? = null

    private val dir = File(context.filesDir, "camera-correction")

    /** This flow's token for the one report request it may have outstanding, so its answer is not another's. */
    private val requestOwner = Any()

    /**
     * What a check found and a confirmation may send, tied to the link it was read on and to the configuration as
     * it stood: a write, a pair change or a reconnect between the two puts the report out of date.
     */
    private class Prepared(
        val loaded: CameraCorrection.Loaded,
        val fix: CameraCorrection.Correction.Change,
        val pair: String,
        val link: Any,
        val marker: List<Any?>,
        val at: Long,
    )

    private var prepared: Prepared? = null

    /** One full report, asked for only from here. It reads the report; it sends nothing. */
    fun check() {
        if (!running.compareAndSet(false, true)) return
        prepared = null
        val mine = ++generation
        _state.value = State(Phase.CHECKING)
        job = scope.launch {
            val report = File(dir, "report.zip")
            try {
                analyse(report, mine)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(error.message ?: error.javaClass.simpleName)
            } finally {
                report.delete()
                running.set(false)
            }
        }
    }

    /** The one send, and only for what a check read and a person confirmed. */
    fun confirm() {
        val plan = prepared ?: return
        if (_state.value.phase != Phase.CONFIRM || !running.compareAndSet(false, true)) return
        prepared = null
        _state.value = State(Phase.SENDING)
        job = scope.launch {
            try {
                deliver(plan)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(error.message ?: error.javaClass.simpleName)
            } finally {
                running.set(false)
            }
        }
    }

    fun cancel() {
        if (_state.value.phase !in listOf(Phase.CHECKING, Phase.CONFIRM, Phase.SENDING)) return
        prepared = null
        // A new check may start at once; this one is told to stop and can no longer write its state.
        generation++
        running.set(false)
        // Give up our interest; the request keeps its place, so its late answer is dropped rather than read elsewhere.
        media.cancelReport(requestOwner)
        job?.cancel()
        job = null
        _state.value = State()
    }

    /** Back to rest, for a sheet that has shown its result. */
    fun reset() {
        if (_state.value.phase in listOf(Phase.CHECKING, Phase.CONFIRM, Phase.SENDING)) return
        _state.value = State()
    }

    private suspend fun analyse(report: File, mine: Int): Unit {
        // Still the check the screen is showing? A cancel or a newer check makes this one silent.
        fun live() = mine == generation
        fun refuseLive(why: String) = run { if (live()) refuse(why) }
        val state = connection.state.value
        val pair = state.target?.serial ?: return refuseLive("no glasses are paired")
        if (state.info?.serial != pair) return refuseLive("the glasses have not named themselves as this pair")
        if (state.link != LinkState.READY) return refuseLive("the link is not ready")
        val link = connection.link ?: return refuseLive("the link is not ready")
        // A cache read or a write on its way would make two reports wait at once; this is a single quiet question.
        if (config.state.value.busy != null) return refuseLive("the configuration is being read or written")
        if (!dir.isDirectory && !dir.mkdirs()) return refuseLive("there is no room to keep the report")
        val before = marker()
        val armedAt = System.currentTimeMillis()
        // What the stale mark, the pair and the folder are now, taken under the writer's lock: a retirement later has
        // to find all of them unchanged.
        val staleAtCheck = ConfigWrites.lock.withLock {
            config.staleMark().let { StaleRetirement.Snapshot(it != null, it ?: 0L, pair, config.cacheFolder(), link) }
        }

        val arrival = CompletableDeferred<Pair<File?, String?>>()
        // One request at a time, owned by this flow: a report the glasses make for it comes here, and no other
        // request's answer can be mistaken for it. A copy, because the receiver deletes its spool file after this.
        val asked = media.requestBugReport(
            owner = requestOwner,
            mode = null,
            onReport = { file, verified ->
                val why = try {
                    when {
                        !verified -> "the report arrived damaged"
                        file.copyTo(report, overwrite = true).length() <= 0 -> "the report could not be kept"
                        else -> null
                    }
                } catch (error: Exception) {
                    "the report could not be kept: ${error.message}"
                }
                arrival.complete(if (why == null) report to null else null to why)
            },
            onRefused = { why -> arrival.complete(null to why) },
        )
        if (!asked) return refuseLive("another report was asked for just now")
        val arrived = withTimeoutOrNull(ARRIVAL_TIMEOUT_MS) { arrival.await() }
        if (!live()) return
        if (arrived == null) {
            // Give up our interest, but keep the request's place: a late report is dropped, not read by the cache.
            media.cancelReport(requestOwner)
            return refuseLive("the report did not arrive")
        }
        val (zip, why) = arrived
        if (why != null) return refuseLive(why)
        if (zip == null || !zip.isFile) return refuseLive("the report could not be kept")

        // Still the same pair, still talking, or the report is not one this phone may act on.
        val after = connection.state.value
        if (after.target?.serial != pair || after.info?.serial != pair) return refuseLive("the pair changed while the report came")
        if (after.link != LinkState.READY) return refuseLive("the link is not ready")
        if (marker() != before) return refuseLive("the configuration changed while the report came")

        val loaded = when (val read = CameraCorrection.read(zip, armedAt)) {
            is CameraCorrection.Read.Refused -> return refuseLive(read.why)
            is CameraCorrection.Read.Ok -> read.report
        }
        if (loaded.serial != pair) return refuseLive("the report is from another pair")
        if (!live()) return
        when (val fix = CameraCorrection.correct(loaded, System.currentTimeMillis(), lastStamp())) {
            CameraCorrection.Correction.NotPresent -> _state.value = State(Phase.NOT_PRESENT)
            CameraCorrection.Correction.Absent -> _state.value = State(Phase.ABSENT)
            CameraCorrection.Correction.AlreadyOff -> {
                // This whole, verified report from this pair is the fresh read the stale mark was waiting for. Retire
                // it under the writer's lock, and only if the live generation, pair, folder, session and mark are
                // still the ones this check started with; anything else means another check has to look again.
                val retired = ConfigWrites.lock.withLock {
                    val mark = config.staleMark()
                    if (!StaleRetirement.same(staleAtCheck, mark != null, mark ?: 0L, connection.state.value.target?.serial,
                            config.cacheFolder(), connection.link, live())) {
                        return@withLock false
                    }
                    config.retireStale()
                    true
                }
                if (staleAtCheck.stale && !retired) return refuseLive("the cache changed since the check; check again")
                _state.value = State(Phase.ALREADY_OFF)
            }
            is CameraCorrection.Correction.Refused -> return refuseLive(fix.why)
            is CameraCorrection.Correction.Change -> {
                prepared = Prepared(loaded, fix, pair, link, before, System.currentTimeMillis())
                _state.value = State(Phase.CONFIRM)
            }
        }
    }

    /**
     * The writer's archive, on the link the report was read on, after the pair and the tables are rechecked under the
     * same lock the ordinary writer takes: no write of its own can slip between the last check and the send.
     */
    private suspend fun deliver(plan: Prepared) = ConfigWrites.lock.withLock {
        if (System.currentTimeMillis() - plan.at > PREPARED_TTL_MS) return fail("the report is no longer fresh")
        val state = connection.state.value
        if (state.target?.serial != plan.pair || state.info?.serial != plan.pair) {
            return fail("the pair changed since the check")
        }
        if (state.link != LinkState.READY) return fail("the link is not ready")
        // The very link the report was read on, and the configuration as it stood: either moving means a new check.
        if (connection.link !== plan.link) return fail("the link changed since the check")
        if (config.state.value.busy != null) return fail("the configuration is being written")
        if (marker() != plan.marker) return fail("the configuration changed since the check")
        // The glasses' own tables and the stamp we are about to use, kept before a byte goes out.
        keep(plan)

        // The session only hands the connection back; the send below happens here, after everything is checked again.
        val handed = CompletableDeferred<DataXConnection>()
        connection.submit { handed.complete(it) }
        val mux = withTimeoutOrNull(MUX_TIMEOUT_MS) { handed.await() } ?: return fail("no session to send on")
        val now = connection.state.value
        if (connection.link !== plan.link || now.link != LinkState.READY ||
            now.target?.serial != plan.pair || now.info?.serial != plan.pair ||
            config.state.value.busy != null || marker() != plan.marker
        ) {
            return fail("something changed before the correction was sent")
        }
        // The stale mark goes down only now, with the tables kept and the link and pair rechecked: a failure above
        // leaves the ordinary path exactly as it was.
        config.markStale()
        val sent = withTimeoutOrNull(SEND_TIMEOUT_MS) {
            Sending(airship.send(mux, CameraCorrection.NAMESPACE, plan.fix.name, plan.fix.zip))
        }
        when {
            sent == null -> fail("the glasses did not answer")
            sent.why != null -> fail(sent.why)
            else -> _state.value = State(Phase.SENT)
        }
    }

    /**
     * The glasses' own tables from the report, before the send, under a key that is a digest of the pair rather
     * than the pair itself, along with the session the archive name needs and the stamp floor for the next one.
     * A failure here stops the send: a correction that cannot be rolled back is not made.
     */
    private fun keep(plan: Prepared) {
        val key = MessageDigest.getInstance("SHA-256").digest(plan.pair.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
        val originals = File(dir, "rollback/$key")
        if (!originals.isDirectory && !originals.mkdirs()) error("the rollback folder could not be made")
        File(originals, "sessionless.mctable").writeBytes(plan.loaded.sessionless)
        File(originals, "sessioned.mctable").writeBytes(plan.loaded.sessioned)
        File(originals, "session_info.json").writeText(JSONObject().put("session_id", plan.loaded.session).toString())
        File(dir, "last_stamp.txt").writeText(plan.fix.stamp.toString())
    }

    /** The configuration as the cache holds it: a read, a write or a report moves it, and a confirmation must see it still. */
    private fun marker(): List<Any?> {
        val state = config.state.value
        return listOf(state.readAt, state.reportedAt, state.note, state.busy, state.values.size, state.values.hashCode())
    }

    private fun lastStamp(): Long? = File(dir, "last_stamp.txt").takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()

    private fun refuse(why: String) {
        fail(why)
    }

    private fun fail(why: String) {
        _state.value = State(Phase.FAILED, why)
    }

    /** The send's own answer: no [why] is every byte transferred, and nothing about it being applied. */
    private class Sending(val why: String?)

    private companion object {
        // A full report is several megabytes and minutes over Bluetooth; the archive sent back is small.
        const val ARRIVAL_TIMEOUT_MS = 20 * 60_000L
        const val MUX_TIMEOUT_MS = 30_000L
        const val SEND_TIMEOUT_MS = 60_000L
        const val PREPARED_TTL_MS = 5 * 60_000L
    }
}
