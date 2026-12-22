package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.res.*
import com.macedonga.visor.res.Res
import com.macedonga.visor.ui.pluralStringResource
import com.macedonga.visor.ui.stringResource
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.StringResource

/** A backup file as read: plain settings, or an envelope only its passphrase opens. */
sealed interface BackupOpened {
    data class Plain(val data: JsonObject) : BackupOpened
    data class Locked(val envelope: JsonObject, val savedAt: Long?) : BackupOpened
}

/** How a restore ended: the glasses' settings left unwritten, the voice check, and whether keys and pairs came back. */
data class BackupOutcome(
    val notWritten: Int,
    val voiceChecked: Boolean,
    val credentialsRestored: Boolean = false,
    val identitiesRestored: Int = 0,
)

/** A file the person chose with the phone's own picker. */
interface BackupPlace {
    suspend fun write(bytes: ByteArray)
    suspend fun read(): ByteArray
}

/** What the Backup page asks of the phone: Visor's settings and the pair's, out to a file and back. */
interface PhoneBackup {
    /** When a backup was last saved, if ever. */
    val last: StateFlow<Long?>

    /** The glasses' settings written and to write while a restore runs, null when none does. */
    val restoring: StateFlow<Pair<Int, Int>?>

    /** How the last restore of this run ended. */
    val restored: StateFlow<Result<BackupOutcome>?>

    /** Writes the settings to [to], or with [passphrase] everything with the keys, sealed; clears [passphrase]. */
    suspend fun save(to: BackupPlace, passphrase: CharArray?)

    /** The file at [from], or null when it is not a Visor backup. */
    suspend fun read(from: BackupPlace): BackupOpened?

    /** Opens a sealed backup; clears [passphrase]. Throws [WrongPassphraseException] or [InvalidBackupException]. */
    suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject

    /** Restores [backup] in the phone's own scope, so leaving the page does not stop it; one restore at a time. */
    fun startRestore(backup: JsonObject, encrypted: Boolean)
}

/** The phone's own file picker: where a new backup goes, and which file comes back. */
class BackupPicker(val create: (name: String) -> Unit, val open: () -> Unit)

/** The picker, its answers to [onCreate] and [onOpen]: null when the person chose nothing. */
@Composable
expect fun rememberBackupPicker(onCreate: (BackupPlace?) -> Unit, onOpen: (BackupPlace?) -> Unit): BackupPicker

/** The time a backup says it was saved. */
@OptIn(ExperimentalTime::class)
fun backupSavedAt(json: JsonObject): Long? = runCatching { Instant.parse(json.optText("saved")).toEpochMilliseconds() }.getOrNull()

/** A backup waiting for the person's confirmation before restore starts. */
private data class PendingRestore(val data: JsonObject, val encrypted: Boolean)

/**
 * Save every setting to a file, or put a saved file back; [today] names the file, [dateWords] writes a day. [keys] lists
 * what a sealed backup holds, and [pairHint] says the glasses need pairing once keys came back while they are away.
 */
@Composable
fun BackupPage(
    model: PhoneBackup,
    today: () -> String,
    dateWords: (Long) -> String,
    onboarding: Boolean = false,
    onContinue: () -> Unit = {},
    keys: StringResource = Res.string.backup_keys_warn_items,
    pairHint: Boolean = true,
) {
    val deck = LocalSettingsDeck.current
    val scope = rememberCoroutineScope()
    val glasses by deck.glasses.collectAsStateWithLifecycle()
    val settings by deck.settings.state.collectAsStateWithLifecycle()
    val last by model.last.collectAsStateWithLifecycle()
    val restoring by model.restoring.collectAsStateWithLifecycle()
    val restored by model.restored.collectAsStateWithLifecycle()
    // Off every time this page opens so keys are never exported by accident.
    var includeKeys by remember { mutableStateOf(false) }
    var showKeysWarning by remember { mutableStateOf(false) }
    var askingCreatePassphrase by remember { mutableStateOf(false) }
    var pendingSavePassphrase by remember { mutableStateOf<CharArray?>(null) }
    var locked by remember { mutableStateOf<BackupOpened.Locked?>(null) }
    var pending by remember { mutableStateOf<PendingRestore?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val ready = glasses.link == LinkState.READY
    val busy = restoring != null
    val steps = restoring?.takeIf { it.second > 0 }?.let { (done, total) -> stringResource(Res.string.backup_restoring, done, total) }
    // The last restore's outcome, until this page says something newer.
    val outcome = restored?.takeIf { !busy && problem == null }
    val done = outcome?.getOrNull()
    val saveFailed = stringResource(Res.string.backup_save_failed)
    val notOurs = stringResource(Res.string.backup_not_ours)

    DisposableEffect(Unit) {
        onDispose {
            pendingSavePassphrase?.fill('\u0000')
            pendingSavePassphrase = null
        }
    }

    val picker = rememberBackupPicker(
        onCreate = { place ->
            val passphrase = pendingSavePassphrase
            pendingSavePassphrase = null
            if (place == null) {
                passphrase?.fill('\u0000')
            } else {
                scope.launch {
                    saving = true
                    try {
                        model.save(place, passphrase)
                        if (passphrase != null) includeKeys = false
                        problem = null
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        problem = saveFailed
                    } finally {
                        passphrase?.fill('\u0000')
                        saving = false
                    }
                }
            }
        },
        onOpen = { place ->
            if (place != null) scope.launch {
                val file = try {
                    model.read(place)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    null
                }
                when (file) {
                    is BackupOpened.Plain -> {
                        problem = null
                        pending = PendingRestore(file.data, encrypted = false)
                    }
                    is BackupOpened.Locked -> {
                        problem = null
                        locked = file
                    }
                    null -> problem = notOurs
                }
            }
        },
    )

    SettingsPage(stringResource(Res.string.backup_title), light = 0.35f) {
        item(key = "save") {
            Column {
                Rows(
                    {
                        ToggleRow(
                            stringResource(Res.string.backup_include_keys),
                            on = includeKeys,
                            onChange = { on ->
                                if (on) showKeysWarning = true else includeKeys = false
                            },
                            locked = saving,
                        )
                    },
                    {
                        ValueRow(
                            stringResource(Res.string.backup_save),
                            when {
                                includeKeys -> stringResource(Res.string.backup_encrypted)
                                settings.readAt == null -> stringResource(Res.string.backup_visor_only)
                                else -> null
                            },
                            onClick = if (saving) null else ({
                                if (includeKeys) askingCreatePassphrase = true else picker.create("visor-settings-${today()}.json")
                            }),
                            busy = saving,
                            sub = last?.let { stringResource(Res.string.backup_sum_last, dateWords(it)) } ?: stringResource(Res.string.backup_sum_never),
                        )
                    },
                    {
                        ValueRow(
                            stringResource(Res.string.backup_restore), null,
                            onClick = if (busy) null else picker.open,
                            sub = when {
                                busy -> steps
                                done?.credentialsRestored == true -> stringResource(Res.string.backup_restored_with_keys)
                                done?.notWritten == 0 -> stringResource(Res.string.backup_restored)
                                else -> null
                            },
                            busy = busy,
                        )
                    },
                )
            }
        }
        item(key = "state") {
            Column {
                problem?.let { Footnote(it, color = Visor.colors.signal) }
                if (done != null && done.notWritten > 0) Footnote(pluralStringResource(Res.plurals.backup_settings_not_restored, done.notWritten, done.notWritten), color = Visor.colors.signal)
                if (done != null && !done.voiceChecked) Footnote(stringResource(Res.string.language_recognition_unknown), color = Visor.colors.signal)
                if (outcome?.isFailure == true) Footnote(stringResource(Res.string.backup_restore_failed), color = Visor.colors.signal)
                if (pairHint && done != null && done.identitiesRestored > 0 && !ready) {
                    Footnote(stringResource(Res.string.backup_restored_pair_hint))
                }
                if (onboarding && done != null && done.identitiesRestored > 0) {
                    Spacer(Modifier.height(16.dp))
                    WidePill(stringResource(Res.string.onboard_continue), onContinue, Modifier.fillMaxWidth().padding(horizontal = SIDE))
                }
            }
        }
    }

    if (showKeysWarning) {
        KeysWarningSheet(
            keys,
            onConfirm = {
                showKeysWarning = false
                includeKeys = true
            },
            onDismiss = { showKeysWarning = false },
        )
    }

    if (askingCreatePassphrase) {
        PassphraseCreateSheet(
            onConfirm = { passphrase ->
                askingCreatePassphrase = false
                pendingSavePassphrase?.fill('\u0000')
                pendingSavePassphrase = passphrase
                picker.create("visor-backup-${today()}.json")
            },
            onDismiss = { askingCreatePassphrase = false },
        )
    }

    locked?.let { file ->
        PassphraseUnlockSheet(
            savedAt = file.savedAt,
            dateWords = dateWords,
            onUnlock = { passphrase -> model.decrypt(file.envelope, passphrase) },
            onUnlocked = { data ->
                locked = null
                pending = PendingRestore(data, encrypted = true)
            },
            onDismiss = { locked = null },
        )
    }

    pending?.let { item ->
        val backup = item.data
        val count = (backup["glasses"] as? JsonObject)?.size ?: 0
        val pairsCount = if (item.encrypted) ((backup["credentials"] as? JsonObject)?.get("identities") as? JsonArray)?.size ?: 0 else 0
        val savedAt = backupSavedAt(backup)
        val text = if (!item.encrypted) {
            when {
                count == 0 -> null
                ready -> stringResource(Res.string.backup_restore_text, count)
                else -> stringResource(Res.string.backup_restore_away, count)
            }
        } else {
            val parts = mutableListOf<String>()
            parts += if (pairsCount > 0) {
                pluralStringResource(Res.plurals.backup_restore_keys_pairs, pairsCount, pairsCount)
            } else {
                stringResource(Res.string.backup_restore_keys_only)
            }
            if (count > 0) {
                parts += if (ready) stringResource(Res.string.backup_restore_text, count) else stringResource(Res.string.backup_restore_away, count)
            }
            parts.joinToString("\n\n")
        }
        ConfirmSheet(
            savedAt?.let { stringResource(Res.string.backup_restore_title, dateWords(it)) } ?: stringResource(Res.string.backup_restore),
            text,
            stringResource(Res.string.backup_restore),
            onConfirm = {
                problem = null
                model.startRestore(backup, encrypted = item.encrypted)
            },
            onDismiss = { pending = null },
        )
    }
}

/** Warning interstitial shown before enabling credential export. */
@Composable
private fun KeysWarningSheet(keys: StringResource, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(stringResource(Res.string.backup_keys_warn_title), stringResource(Res.string.backup_keys_warn_intro))
            Column(Modifier.padding(horizontal = SIDE).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(keys), style = Visor.type.body, color = Visor.colors.textPrimary)
                Text(stringResource(Res.string.backup_keys_warn_risk), style = Visor.type.body, color = Visor.colors.signal)
            }
        }
        SheetAnswers(
            answer = stringResource(Res.string.backup_keys_warn_confirm),
            onAnswer = onConfirm,
            back = stringResource(Res.string.cancel),
            onBack = onDismiss,
        )
    }
}

/** Prompts for a new passphrase and confirmation before encrypting a backup with credentials. */
@Composable
private fun PassphraseCreateSheet(onConfirm: (CharArray) -> Unit, onDismiss: () -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    val tooShort = passphrase.isNotEmpty() && passphrase.length < BackupCrypto.MIN_PASSPHRASE_LENGTH
    val mismatch = confirm.isNotEmpty() && passphrase != confirm
    val valid = passphrase.length >= BackupCrypto.MIN_PASSPHRASE_LENGTH && passphrase == confirm

    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(stringResource(Res.string.backup_encrypt_title), stringResource(Res.string.backup_encrypt_text))
            SheetField(
                value = passphrase,
                onValue = { passphrase = it },
                hint = stringResource(Res.string.backup_passphrase_hint, BackupCrypto.MIN_PASSPHRASE_LENGTH),
                secret = !reveal,
                keyboard = KeyboardType.Password,
                focus = true,
            )
            Spacer(Modifier.height(10.dp))
            SheetField(
                value = confirm,
                onValue = { confirm = it },
                hint = stringResource(Res.string.backup_passphrase_confirm_hint),
                secret = !reveal,
                keyboard = KeyboardType.Password,
            )
            if (tooShort) {
                Footnote(stringResource(Res.string.backup_passphrase_short, BackupCrypto.MIN_PASSPHRASE_LENGTH), color = Visor.colors.signal)
            } else if (mismatch) {
                Footnote(stringResource(Res.string.backup_passphrase_mismatch), color = Visor.colors.signal)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 10.dp)) {
                ActionPill(
                    stringResource(if (reveal) Res.string.backup_hide_passphrase else Res.string.backup_show_passphrase),
                    onClick = { reveal = !reveal },
                    quiet = true,
                )
            }
        }
        SheetAnswers(
            answer = stringResource(Res.string.settings_save),
            onAnswer = { onConfirm(passphrase.toCharArray()) },
            back = stringResource(Res.string.cancel),
            onBack = onDismiss,
            enabled = valid,
        )
    }
}

/** Prompts for the passphrase to unlock an encrypted backup file. */
@Composable
private fun PassphraseUnlockSheet(
    savedAt: Long?,
    dateWords: (Long) -> String,
    onUnlock: suspend (CharArray) -> JsonObject,
    onUnlocked: (JsonObject) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val wrong = stringResource(Res.string.backup_wrong_passphrase)
    val notOurs = stringResource(Res.string.backup_not_ours)

    VisorSheet(onDismiss = { if (!unlocking) onDismiss() }) {
        SheetBody {
            SheetTitle(
                stringResource(Res.string.backup_decrypt_title),
                savedAt?.let { stringResource(Res.string.backup_decrypt_text_dated, dateWords(it)) } ?: stringResource(Res.string.backup_decrypt_text),
            )
            SheetField(
                value = passphrase,
                onValue = {
                    passphrase = it
                    error = null
                },
                hint = stringResource(Res.string.backup_passphrase_enter_hint),
                secret = !reveal,
                keyboard = KeyboardType.Password,
                focus = true,
            )
            error?.let { Footnote(it, color = Visor.colors.signal) }
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 10.dp)) {
                ActionPill(
                    stringResource(if (reveal) Res.string.backup_hide_passphrase else Res.string.backup_show_passphrase),
                    onClick = { reveal = !reveal },
                    quiet = true,
                    enabled = !unlocking,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WidePill(stringResource(Res.string.cancel), onDismiss, Modifier.weight(1f), quiet = true, enabled = !unlocking)
            WidePill(
                stringResource(Res.string.backup_unlock),
                onClick = {
                    scope.launch {
                        unlocking = true
                        error = null
                        try {
                            val data = onUnlock(passphrase.toCharArray())
                            onUnlocked(data)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (wrongPassphrase: WrongPassphraseException) {
                            error = wrong
                        } catch (invalid: Exception) {
                            error = notOurs
                        } finally {
                            unlocking = false
                        }
                    }
                },
                Modifier.weight(1f),
                enabled = passphrase.isNotEmpty(),
                busy = unlocking,
            )
        }
    }
}
