package com.macedonga.visor.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.design.VisorTheme
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.demo_leave
import com.macedonga.visor.res.demo_mark
import com.macedonga.visor.res.demo_text
import com.macedonga.visor.settings.ConfirmSheet
import com.macedonga.visor.ui.stringResource

/**
 * The app on made-up glasses, for a look around without a pair: nothing reaches the phone's radios, its Settings or the
 * network, and nothing is kept. A pill at the top says so and leads out, to [onLeave].
 */
@Composable
fun DemoApp(host: PhoneHost, onLeave: () -> Unit) {
    val phone = remember { FakePhone(FakePhone.DEMO) }
    VisorTheme {
        Box(Modifier.fillMaxSize()) {
            PhoneApp(phone, host, mark = false)
            DemoPill(onLeave, Modifier.align(Alignment.TopCenter))
        }
    }
}

/** "Demo", over every screen; a tap offers the way out. */
@Composable
private fun DemoPill(onLeave: () -> Unit, modifier: Modifier) {
    var asking by remember { mutableStateOf(false) }
    // Under an island or a notch, it rides the status bar's lower edge, clear of the page's own bar; with neither, just below it.
    val bar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val top = if (bar >= 40.dp) bar - 13.dp else bar + 2.dp
    Box(
        modifier
            .padding(top = top)
            .heightIn(min = 26.dp)
            .clip(RoundedCornerShape(50))
            .background(Visor.colors.control)
            .clickable(role = Role.Button) { asking = true }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(Res.string.demo_mark), style = Visor.type.label, color = Visor.colors.textPrimary)
    }
    if (asking) {
        ConfirmSheet(
            stringResource(Res.string.demo_mark), stringResource(Res.string.demo_text), stringResource(Res.string.demo_leave),
            onConfirm = onLeave, onDismiss = { asking = false },
        )
    }
}
