package com.kitakkun.jetwhale.plugins.customviews.host

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.roundToLong

/** Shows values in the `format` a view asks for, with dates in [zoneId]. A value that does not fit its format is shown as it is. */
internal class ValueFormatter(private val zoneId: ZoneId) {
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zoneId)

    fun format(value: JsonElement?, format: String?): String = when (format) {
        "json" -> value?.let(prettyJson::encodeToString).orEmpty()
        "datetime" -> dateTimeText(value) ?: value.toDisplayText()
        "duration" -> (value as? JsonPrimitive)?.doubleOrNull?.let(::durationText) ?: value.toDisplayText()
        "bytes" -> (value as? JsonPrimitive)?.longOrNull?.let(::bytesText) ?: value.toDisplayText()
        else -> value.toDisplayText()
    }

    /** As [format], but on one line, for a place that shows a single line: `json` written compactly, and other text with its line breaks turned into spaces. */
    fun formatOnOneLine(value: JsonElement?, format: String?): String = if (format == "json") value?.toString().orEmpty() else format(value, format).replace(lineBreak, " ")

    /** Objects and arrays as indented JSON; anything else as text. */
    fun formatBlock(value: JsonElement?): String = if (value is JsonObject || value is JsonArray) prettyJson.encodeToString(value) else value.toDisplayText()

    /** Epoch milliseconds or an ISO-8601 instant, as a local date and time. */
    private fun dateTimeText(value: JsonElement?): String? {
        val primitive = value as? JsonPrimitive ?: return null
        val instant = if (primitive.isString) {
            try {
                Instant.parse(primitive.content)
            } catch (_: DateTimeParseException) {
                return null
            }
        } else {
            Instant.ofEpochMilli(primitive.longOrNull ?: return null)
        }
        return dateTimeFormatter.format(instant)
    }

    private companion object {
        val prettyJson = Json { prettyPrint = true }
        val lineBreak = Regex("\r\n|\r|\n")
    }
}

/** Milliseconds as the largest units that read naturally: `350 ms`, `1.5 s`, `2 min 5 s`, `1 h 2 min`. */
private fun durationText(millis: Double): String {
    val seconds = millis / 1000
    return when {
        millis < 1000 -> "${millis.roundToLong()} ms"
        seconds < 60 -> "${"%.1f".format(Locale.ROOT, seconds).removeSuffix(".0")} s"
        seconds < 3600 -> "${(seconds / 60).toLong()} min ${(seconds % 60).toLong()} s"
        else -> "${(seconds / 3600).toLong()} h ${((seconds % 3600) / 60).toLong()} min"
    }
}

private fun bytesText(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unitIndex = 0
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    return "${"%.1f".format(Locale.ROOT, value).removeSuffix(".0")} ${units[unitIndex]}"
}
