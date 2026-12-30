package com.macedonga.visor.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.import_alone
import com.macedonga.visor.res.import_alone_by_hand
import com.macedonga.visor.res.import_alone_same_wifi
import com.macedonga.visor.res.import_title
import com.macedonga.visor.res.keep_on_glasses
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.ui.stringResource

/** The import that starts on its own, and whether captures stay on the glasses. */
@Composable
fun ImportAloneRows(model: ImportAlone) {
    val on by model.on.collectAsStateWithLifecycle()
    val keep by model.keep.collectAsStateWithLifecycle()
    val sub = when (if (on) model.needs() else AloneNeeds.NOTHING) {
        AloneNeeds.NOTHING -> Res.string.import_alone
        AloneNeeds.ONE_BY_HAND -> Res.string.import_alone_by_hand
        AloneNeeds.SAME_WIFI -> Res.string.import_alone_same_wifi
    }
    Rows(
        { ToggleRow(stringResource(Res.string.import_title), on, model::set, sub = stringResource(sub)) },
        { ToggleRow(stringResource(Res.string.keep_on_glasses), keep, model::setKeep) },
    )
}
