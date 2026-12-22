package net.exyz.app.data

import net.exyz.app.model.Site
import kotlin.enums.enumEntries

/** JSON syntax for Backup files. File content is never included in error messages. */
internal class BackupJsonObject(val entries: Map<String, Any?>) {
    fun fieldsAre(vararg keys: String) = entries.keys == keys.toSet()
    fun field(key: String): Any? = if (entries.containsKey(key)) entries[key] else malformedBackup()
    fun objectField(key: String) = field(key).asBackupObject()
    fun optionalObject(key: String) = entries[key]?.asBackupObject()
    fun array(key: String) = field(key).asBackupArray()
    fun string(key: String) = field(key).asBackupString()
    fun nullableString(key: String) = field(key)?.asBackupString()
    fun long(key: String) = field(key).asBackupLong()
    fun nullableLong(key: String) = field(key)?.asBackupLong()
    fun int(key: String) = field(key).asBackupInt()
    fun boolean(key: String) = field(key) as? Boolean ?: malformedBackup()
    fun float(key: String): Float = (field(key) as? BackupJsonNumber)?.value?.toFloatOrNull()
        ?.takeIf(Float::isFinite) ?: malformedBackup()
}

internal fun String.resolveBackupSite(skippedSiteIds: MutableSet<String>): Site? =
    Site.fromId(this).also { if (it == null) skippedSiteIds.add(this) }

internal inline fun <T> BackupJsonObject.readSiteValues(
    skippedSiteIds: MutableSet<String>,
    decode: (Site, BackupJsonObject) -> T,
): Map<Site, T> = buildMap {
    for ((id, raw) in this@readSiteValues.entries) {
        val value = raw.asBackupObject()
        val site = id.resolveBackupSite(skippedSiteIds) ?: continue
        put(site, decode(site, value))
    }
}

internal fun Any?.asBackupObject() = this as? BackupJsonObject ?: malformedBackup()
internal fun Any?.asBackupString() = this as? String ?: malformedBackup()
internal fun Any?.asBackupArray() = this as? List<*> ?: malformedBackup()
internal fun Any?.asBackupLong() = (this as? BackupJsonNumber)?.value?.toLongOrNull() ?: malformedBackup()
internal fun Any?.asBackupInt() = (this as? BackupJsonNumber)?.value?.toIntOrNull() ?: malformedBackup()

internal inline fun <reified T : Enum<T>> BackupJsonObject.enum(key: String): T {
    val name = string(key)
    return enumEntries<T>().firstOrNull { it.name == name } ?: malformedBackup()
}

internal fun backupObject(vararg fields: Pair<String, Any?>) = BackupJsonObject(mapOf(*fields))

internal fun writeBackupJson(value: Any?) = buildString { appendValue(value) }

private fun StringBuilder.appendValue(value: Any?) {
    when (value) {
        null -> append("null")
        is Boolean, is Int, is Long -> append(value)
        is Float -> {
            if (!value.isFinite()) malformedBackup()
            append(value)
        }
        is String -> appendString(value)
        is BackupJsonObject -> {
            append('{')
            for ((index, field) in value.entries.entries.withIndex()) {
                if (index > 0) append(',')
                appendString(field.key)
                append(':')
                appendValue(field.value)
            }
            append('}')
        }
        is List<*> -> {
            append('[')
            for ((index, item) in value.withIndex()) {
                if (index > 0) append(',')
                appendValue(item)
            }
            append(']')
        }
        else -> error("Unsupported Backup JSON value")
    }
}

private fun StringBuilder.appendString(value: String) {
    append('"')
    for (ch in value) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            // Escape surrogates too, so encrypted UTF-8 preserves every UTF-16 code unit.
            else -> if (ch < ' ' || ch.isSurrogate()) {
                append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
    append('"')
}

private class BackupJsonNumber(val value: String)

internal fun readBackupJson(text: String) = BackupJsonReader(text).read()

private class BackupJsonReader(private val text: String) {
    private var index = 0

    fun read(): BackupJsonObject {
        val value = readValue(depth = 0).asBackupObject()
        skipWhitespace()
        if (index != text.length) malformedBackup()
        return value
    }

    private fun readValue(depth: Int): Any? {
        if (depth > 64) malformedBackup()
        skipWhitespace()
        return when (peek()) {
            '{' -> readObject(depth + 1)
            '[' -> readArray(depth + 1)
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            '-', in '0'..'9' -> readNumber()
            else -> malformedBackup()
        }
    }

    private fun readObject(depth: Int): BackupJsonObject {
        expect('{')
        val fields = linkedMapOf<String, Any?>()
        skipWhitespace()
        if (!take('}')) {
            do {
                skipWhitespace()
                val key = readString()
                if (fields.containsKey(key)) malformedBackup()
                skipWhitespace()
                expect(':')
                fields[key] = readValue(depth)
                skipWhitespace()
            } while (take(','))
            expect('}')
        }
        return BackupJsonObject(fields)
    }

    private fun readArray(depth: Int): List<Any?> {
        expect('[')
        skipWhitespace()
        if (take(']')) return emptyList()
        return buildList {
            do {
                add(readValue(depth))
                skipWhitespace()
            } while (take(','))
            expect(']')
        }
    }

    private fun readString(): String {
        expect('"')
        val start = index
        while (index < text.length) {
            when (val ch = text[index++]) {
                '"' -> return text.substring(start, index - 1)
                '\\' -> return readEscapedString(start)
                else -> if (ch < ' ') malformedBackup()
            }
        }
        malformedBackup()
    }

    private fun readEscapedString(start: Int): String = buildString {
        append(text, start, index - 1)
        append(readEscape())
        while (index < text.length) {
            when (val ch = text[index++]) {
                '"' -> return@buildString
                '\\' -> append(readEscape())
                else -> if (ch >= ' ') append(ch) else malformedBackup()
            }
        }
        malformedBackup()
    }

    private fun readEscape(): Char = when (val ch = next()) {
        '"', '\\', '/' -> ch
        'b' -> '\b'
        'f' -> '\u000C'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'u' -> {
            var code = 0
            repeat(4) {
                val digit = when (val hex = next()) {
                    in '0'..'9' -> hex - '0'
                    in 'a'..'f' -> hex - 'a' + 10
                    in 'A'..'F' -> hex - 'A' + 10
                    else -> malformedBackup()
                }
                code = code * 16 + digit
            }
            code.toChar()
        }
        else -> malformedBackup()
    }

    private fun readNumber(): BackupJsonNumber {
        val start = index
        take('-')
        if (!take('0')) readDigits()
        if (take('.')) readDigits()
        if (take('e') || take('E')) {
            if (!take('+')) take('-')
            readDigits()
        }
        return BackupJsonNumber(text.substring(start, index))
    }

    private fun readDigits() {
        val start = index
        while (peek() in '0'..'9') index++
        if (start == index) malformedBackup()
    }

    private fun <T> readLiteral(literal: String, value: T): T {
        if (!text.startsWith(literal, index)) malformedBackup()
        index += literal.length
        return value
    }

    private fun skipWhitespace() {
        while (true) {
            when (peek()) {
                ' ', '\n', '\r', '\t' -> index++
                else -> return
            }
        }
    }

    private fun peek(): Char = text.getOrElse(index) { '\u0000' }
    private fun next(): Char = if (index < text.length) text[index++] else malformedBackup()
    private fun take(ch: Char): Boolean = (peek() == ch).also { if (it) index++ }
    private fun expect(ch: Char) { if (!take(ch)) malformedBackup() }
}
