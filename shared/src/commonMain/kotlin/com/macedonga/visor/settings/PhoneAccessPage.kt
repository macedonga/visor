package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.stringResource

/** One thing Visor asks of the phone, as the phone reads it now: [steps] says how to unblock it where the phone blocks it. */
class AccessRow(val id: String, val title: String, val why: String, val granted: Boolean, val steps: String? = null)

/** The keys of the person's own Spotify app, kept by the phone. */
interface SpotifyKeys {
    var clientId: String
    var clientSecret: String
}

/** The person's own YouTube Data API v3 key, kept by the phone. */
interface YouTubeMusicKeys {
    var apiKey: String
}

/** Everything Visor asks of the phone, in one place: what is given, why each is wanted, one tap for the rest. */
@Composable
fun PhoneAccessPage(needs: List<AccessRow>, onAllow: (AccessRow) -> Unit, spotify: SpotifyKeys, youtubeMusic: YouTubeMusicKeys) {
    var sheet by remember { mutableStateOf<String?>(null) }

    SettingsPage(stringResource(Res.string.topic_phone), light = 0.35f) {
        item(key = "needs") {
            Rows(
                *needs.map { need ->
                    @Composable {
                        RowFrame(need.title, onClick = null, sub = if (need.granted) null else need.steps?.let { "${need.why}\n$it" } ?: need.why) {
                            if (need.granted) {
                                Icon(VisorIcons.Check, stringResource(Res.string.access_allowed), Modifier.padding(start = 12.dp).size(20.dp), tint = Visor.colors.textSecondary)
                            } else {
                                ActionPill(stringResource(Res.string.allow), { onAllow(need) }, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }.toTypedArray(),
            )
        }
        item(key = "spotify") {
            val id = remember(sheet) { spotify.clientId }
            val secret = remember(sheet) { spotify.clientSecret }
            Column {
                SectionLabel(stringResource(Res.string.spotify_title))
                Rows(
                    { ValueRow(stringResource(Res.string.spotify_client_id), id.ifEmpty { null }, onClick = { sheet = "id" }) },
                    { ValueRow(stringResource(Res.string.spotify_client_secret), if (secret.isEmpty()) null else "••••••", onClick = { sheet = "secret" }) },
                )
            }
        }
        item(key = "youtube_music") {
            val key = remember(sheet) { youtubeMusic.apiKey }
            Column {
                SectionLabel(stringResource(Res.string.youtube_music_title))
                Rows(
                    { ValueRow(stringResource(Res.string.youtube_music_api_key), if (key.isEmpty()) null else "••••••", onClick = { sheet = "yt_key" }) },
                )
            }
        }
    }

    when (sheet) {
        "id" -> TextSheet(
            stringResource(Res.string.spotify_client_id), spotify.clientId,
            onSave = { spotify.clientId = it }, onDismiss = { sheet = null },
        )
        "secret" -> TextSheet(
            stringResource(Res.string.spotify_client_secret), spotify.clientSecret,
            onSave = { spotify.clientSecret = it }, onDismiss = { sheet = null },
            secret = true, keyboard = KeyboardType.Password,
        )
        "yt_key" -> TextSheet(
            stringResource(Res.string.youtube_music_api_key), youtubeMusic.apiKey,
            onSave = { youtubeMusic.apiKey = it }, onDismiss = { sheet = null },
            secret = true, keyboard = KeyboardType.Password,
        )
    }
}
