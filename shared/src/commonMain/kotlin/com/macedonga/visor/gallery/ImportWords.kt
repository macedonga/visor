package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.stringResource

/** Why the last import fell short, in the phone's language. */
@Composable
fun importProblemText(problem: ImportProblem): String = stringResource(
    when (problem.kind) {
        ImportProblem.Kind.WIFI_STUCK -> Res.string.import_problem_stuck
        ImportProblem.Kind.WIFI_FAILED -> Res.string.import_problem_wifi
        ImportProblem.Kind.GLASSES_DID_NOT_JOIN -> Res.string.import_problem_join
        ImportProblem.Kind.NO_WIFI_SESSION -> Res.string.import_problem_session
        ImportProblem.Kind.WIFI_OFF -> Res.string.import_problem_wifi_off
        ImportProblem.Kind.NOT_ALLOWED -> Res.string.import_problem_not_allowed
        ImportProblem.Kind.FAILED -> Res.string.import_problem_failed
        ImportProblem.Kind.QUEUE_EMPTY -> Res.string.import_problem_queue_empty
        ImportProblem.Kind.CUT_OFF -> Res.string.import_problem_cut_off
        ImportProblem.Kind.DAMAGED -> Res.string.import_problem_damaged
        ImportProblem.Kind.NOT_SAVED -> Res.string.import_problem_not_saved
        ImportProblem.Kind.WIFI_BUSY -> Res.string.live_problem_wifi_busy
    },
)
