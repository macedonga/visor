package com.macedonga.visor.core.link

import java.io.File
import kotlin.system.exitProcess
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor

/**
 * The link as the other side sees it: its numbers, its methods and the fields of what it sends. A released Visor on
 * the phone must go on talking to an older Visor on the computer and the other way round, so api/link.api keeps this
 * text, and a build whose link differs from it fails until the file is written again on purpose.
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun linkApi(): String = buildString {
    append("link ").append(Link.VERSION).append('\n')
    append("oldest ").append(Link.OLDEST).append('\n')
    append("port ").append(Link.PORT).append('\n')
    for ((name, version) in Link.METHODS.toSortedMap()) append("method ").append(name).append(' ').append(version).append('\n')
    for (type in WIRE) {
        append("type ").append(type.short()).append('\n')
        for (i in 0 until type.elementsCount) {
            append("  ").append(type.getElementName(i)).append(' ').append(type.getElementDescriptor(i).short())
            if (type.isElementOptional(i)) append(" optional")
            append('\n')
        }
    }
}

private fun SerialDescriptor.short(): String = serialName.substringAfterLast('.')

private val WIRE: List<SerialDescriptor> = listOf(
    Greeting.serializer(), Answer.serializer(), Refusal.serializer(), Changed.serializer(),
    LibraryQuery.serializer(), LibraryPage.serializer(), LibraryItem.serializer(), LibraryPart.serializer(),
    LibraryFetch.serializer(), LibraryFetching.serializer(),
    SettingsTopics.serializer(), SettingsTopic.serializer(), SettingsSection.serializer(), SettingNote.serializer(),
    HomeState.serializer(), SeenPair.serializer(), HomeFollow.serializer(), HomePose.serializer(),
    BlobRequest.serializer(), BlobHeader.serializer(), PhoneReport.serializer(),
).map { it.descriptor }

/** `dump <file>` writes the text; `check <file>` fails when the file says something else. */
fun main(args: Array<String>) {
    val file = File(args[1])
    val now = linkApi()
    if (args[0] == "dump") {
        file.parentFile.mkdirs()
        return file.writeText(now)
    }
    val kept = if (file.isFile) file.readText().replace("\r\n", "\n") else ""
    if (kept == now) return
    System.err.println("The link changed and ${file.name} does not say so.")
    val before = kept.lines().toSet()
    val after = now.lines().toSet()
    (before - after).forEach { System.err.println("  gone: ${it.trim()}") }
    (after - before).forEach { System.err.println("  new:  ${it.trim()}") }
    System.err.println("A line that is gone breaks every released Visor that used it: keep the old field or method version.")
    System.err.println("When the change is meant, run gradlew :core:link:linkApiDump and commit the file.")
    exitProcess(1)
}
