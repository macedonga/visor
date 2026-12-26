package com.macedonga.visor.connection

import android.content.Context
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Finds the field in which the Display's chat list takes a chat's picture, which nobody has written down. Each opening of
 * the list puts the picture's link in a few unknown fields of SgThread and of its Participant, marked with the field; the
 * link the Display then asks svc9000 for names the one it read, which is kept and used from then on.
 */
@Singleton
class PictureProbe @Inject constructor(@ApplicationContext context: Context, private val log: EventLog) {
    private val kept = context.getSharedPreferences("picture_probe", Context.MODE_PRIVATE)
    private var step = -1
    private var steppedAt = 0L

    /** The fields to fill in this answer: "t7" is SgThread's 7, "p2" its Participant's 2. */
    @Synchronized
    fun fields(): List<String> {
        kept.getString(FOUND, null)?.let { return listOf(it) }
        val now = System.currentTimeMillis()
        // One opening of the list asks twice, for 10 chats and then 30: both carry the same fields.
        if (now - steppedAt > STEP_MS) {
            step = (step + 1) % STEPS.size
            log.add("Picture test ${step + 1} of ${STEPS.size}: fields ${STEPS[step].joinToString(", ")}")
        }
        steppedAt = now
        return STEPS[step]
    }

    /** The Display asked for a link marked [field]. */
    @Synchronized
    fun asked(field: String) {
        if (kept.getString(FOUND, null) == field || STEPS.none { field in it }) return
        kept.edit().putString(FOUND, field).apply()
        log.add("Picture test: FOUND, the Display reads a chat's picture from field $field")
    }

    private companion object {
        const val FOUND = "field"
        const val STEP_MS = 5_000L
        val STEPS = listOf(
            listOf("t7", "t8", "t9", "p2"),
            listOf("t10", "t11", "t12", "p3"),
            listOf("t13", "t14", "t15", "p4"),
            listOf("t16", "t17", "t18", "p5"),
            listOf("t19", "t20", "t21", "p6", "p7"),
        )
    }
}
