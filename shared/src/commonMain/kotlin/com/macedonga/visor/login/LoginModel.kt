package com.macedonga.visor.login

import kotlinx.coroutines.flow.StateFlow

/** A piece of text in a line; [onClick] when Meta made it a link. */
class LoginSpan(val text: String, val onClick: (() -> Unit)?)

/** One thing on a step of Meta's login, in the order Meta lays them out. */
sealed interface LoginItem {
    class Heading(val text: String) : LoginItem

    /** A line of text; [error] when it says what went wrong. */
    class Paragraph(val spans: List<LoginSpan>, val error: Boolean) : LoginItem

    /**
     * A field: its [label], else the [hint] Meta gives, and Meta's [keyboard] ("email", "password", "passcode", "phone").
     * [onText] takes each change; [onSubmit] is the field's own go, when it has one; [onFocus] hears it gain and lose focus.
     */
    class Field(
        val label: String,
        val text: String,
        val hint: String,
        val keyboard: String,
        val secret: Boolean,
        val maxLength: Int,
        val enabled: Boolean,
        val onText: (String) -> Unit,
        val onSubmit: (() -> Unit)?,
        val onFocus: (Boolean) -> Unit,
    ) : LoginItem

    /** The [primary] one is the step's own way on; the others are the other ways (another code, a password instead). */
    class Button(val label: String, val primary: Boolean, val enabled: Boolean, val onClick: () -> Unit) : LoginItem
}

/** A question Meta puts over the step; its answers in Meta's order, the main one last. */
class LoginDialog(val title: String?, val message: String?, val failed: Boolean, val answers: List<Pair<String, () -> Unit>>)

/**
 * The step of Meta's login on screen. [version] moves on every change; a field keeps its own text for as long as
 * [depth] stays. [back] is the step's own way back, when it has one. [toastCount] moves on every new [toast].
 */
class LoginStep(
    val version: Long,
    val depth: Int,
    val items: List<LoginItem>,
    val busy: Boolean,
    val back: (() -> Unit)?,
    val dialog: LoginDialog?,
    val toast: String?,
    val toastCount: Int,
    val toastMillis: Long,
)

/** What the login page reads and asks; each phone answers with its own login to Meta. */
interface LoginModel {
    /** The step on screen; null until Meta sends the first. */
    val step: StateFlow<LoginStep?>

    /** One step back, or out of the login on the first. */
    fun back()

    /** The step has shown nothing for a while, with nothing on its way. */
    fun stuck()

    fun dismissDialog()
}
