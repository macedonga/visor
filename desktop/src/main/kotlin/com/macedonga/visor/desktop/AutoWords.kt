package com.macedonga.visor.desktop

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What automations are called on screen: every trigger, condition, step and value by its name. */
object AutoWords {
    fun trigger(kind: String): String = when (kind) {
        Auto.CAPTURED -> T.onCaptured
        Auto.ON_PHONE -> T.onOnPhone
        Auto.IMPORTED -> T.onImported
        Auto.IMPORT_FAILED -> T.onImportFailed
        Auto.CONNECTED -> T.onConnected
        Auto.DISCONNECTED -> T.onDisconnected
        Auto.WORN -> T.onWorn
        Auto.TAKEN_OFF -> T.onTakenOff
        Auto.BATTERY -> T.onBattery
        Auto.BATTERY_ABOVE -> T.onBatteryAbove
        Auto.CHARGING -> T.onCharging
        Auto.UNPLUGGED -> T.onUnplugged
        Auto.FOLDED -> T.onFolded
        Auto.OPENED -> T.onOpened
        Auto.RECORDING -> T.onRecording
        Auto.RECORDED -> T.onRecorded
        Auto.SETTING -> T.onSetting
        Auto.PAIR -> T.onPair
        Auto.PHONE -> T.onPhone
        Auto.PHONE_LOST -> T.onPhoneLost
        Auto.LIVE -> T.onLive
        Auto.LIVE_ENDED -> T.onLiveEnded
        Auto.STARTED -> T.onStarted
        Auto.ASSISTANT -> T.onAssistant
        Auto.DAILY -> T.onDaily
        Auto.EVERY -> T.onEvery
        Auto.MANUAL -> T.byHand
        Auto.TEST -> T.autoTry
        else -> kind
    }

    /** What a trigger is set to, when it is set to something: "20%", "22:00", "15 min". */
    fun set(trigger: Trigger): String? = when (trigger.kind) {
        Auto.BATTERY, Auto.BATTERY_ABOVE -> "${trigger.number}%"
        Auto.DAILY -> trigger.text
        Auto.EVERY -> span(trigger.number)
        else -> null
    }

    fun said(trigger: Trigger): String =
        if (trigger.kind == Auto.DAILY) T.atTime.fill(trigger.text) else listOfNotNull(trigger(trigger.kind), set(trigger)).joinToString(" ")

    /** So many minutes, in hours when they are whole hours. */
    fun span(minutes: Int): String = if (minutes >= 60 && minutes % 60 == 0) T.hoursShort.fill(minutes / 60) else T.minutesShort.fill(minutes)

    fun step(kind: String): String = when (kind) {
        Auto.PHOTO -> T.doPhoto
        Auto.VIDEO_START -> T.doVideoStart
        Auto.VIDEO_STOP -> T.doVideoStop
        Auto.IMPORT -> T.importAll
        Auto.LIVE_START -> T.doLiveStart
        Auto.LIVE_STOP -> T.stopLive
        Auto.LIVE_PHOTO -> T.doLivePhoto
        Auto.SET -> T.doSet
        Auto.USE -> T.doUse
        Auto.MOVE -> T.doMove
        Auto.COPY -> T.doCopy
        Auto.RENAME -> T.doRename
        Auto.LINE -> T.doLine
        Auto.RUN -> T.doRun
        Auto.OPEN -> T.actOpen
        Auto.NOTIFY -> T.actNotify
        Auto.CLIPBOARD -> T.doClipboard
        Auto.SOUND -> T.doSound
        Auto.WEB -> T.doWeb
        Auto.IF -> T.doIf
        Auto.WAIT -> T.doWait
        Auto.REPLY -> T.doReply
        Auto.END -> T.doEnd
        else -> kind
    }

    fun subject(subject: String): String = when (subject) {
        Auto.CONNECTED -> T.ifConnected
        Auto.WORN -> T.ifWorn
        Auto.CHARGING -> T.charging
        Auto.FOLDED -> T.ifFolded
        Auto.RECORDING -> T.recording
        Auto.BATTERY -> T.battery
        Auto.PAIR -> T.inUse
        Auto.SETTING -> T.ifSetting
        Auto.CLOCK -> T.ifClock
        Auto.WEEKDAY -> T.ifWeekday
        Auto.PHONE_ON -> T.onPhone
        Auto.LIVE_ON -> T.liveNow
        Auto.VALUE -> T.ifValue
        else -> subject
    }

    fun op(op: String): String = when (op) {
        Auto.IS -> T.opIs
        Auto.IS_NOT -> T.opIsNot
        Auto.CONTAINS -> T.opContains
        Auto.STARTS -> T.opStarts
        Auto.ENDS -> T.opEnds
        Auto.EMPTY -> T.opEmpty
        Auto.BELOW -> T.opBelow
        Auto.ABOVE -> T.opAbove
        Auto.EQUALS -> T.opEquals
        Auto.BETWEEN -> T.opBetween
        else -> op
    }

    /** A value by the last part of its name: `file`, `battery`, `code`. */
    fun value(name: String): String = when (name) {
        "file" -> T.file
        "text" -> T.fText
        "name" -> T.fName
        "folder" -> T.folder
        "type" -> T.fKind
        "size" -> T.size
        "width" -> T.valWidth
        "height" -> T.valHeight
        "duration" -> T.length
        "taken" -> T.valTaken
        "id" -> T.valCapture
        "reason" -> T.valReason
        "key" -> T.valKey
        "label" -> T.ifSetting
        "value" -> T.ifValue
        "before" -> T.valBefore
        "serial" -> T.serial
        "phone" -> T.phone
        "address" -> T.apiAddress
        "time" -> T.valTime
        "glasses" -> T.glasses
        "battery" -> T.battery
        "event" -> T.groupEvent
        "count" -> T.valCount
        "output" -> T.output
        "last" -> T.valLast
        "code" -> T.valCode
        "status" -> T.valStatus
        "body" -> T.valBody
        "field" -> T.valField
        else -> name
    }

    /** A date form by an example of it, written with this moment. */
    fun form(form: String, at: Long = System.currentTimeMillis()): String = Automations.shown("time", at.toString(), form)

    /** A moment in a list, as the app's language writes it: the hour today, the day with it before. */
    fun moment(at: Long): String {
        val then = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault())
        val today = then.toLocalDate() == LocalDateTime.now().toLocalDate()
        val hour = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(WRITTEN).format(then)
        return if (today) hour else dayNoYear(then.toLocalDate()) + " " + hour
    }
}

/** What [one] is called: its own name, or one made of what starts it and what it does first. */
fun title(one: Automation): String = one.name.ifBlank {
    val first = one.triggers.firstOrNull()?.let(AutoWords::said) ?: T.byHand
    one.steps.firstOrNull()?.let { "$first → ${AutoWords.step(it.kind)}" } ?: first
}
