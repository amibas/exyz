package net.exyz.app.data

import android.content.Context
import net.exyz.app.model.Note
import net.exyz.app.model.Post
import net.exyz.app.model.Site
import net.exyz.app.model.normalizeNotes

internal data class OfflineNotesRecord(
    val site: String,
    val postId: Long,
    val notes: List<Note>,
    val updatedAt: Long,
)

internal fun encodeOfflineNotes(notes: List<Note>): String = buildString {
    append('[')
    notes.forEachIndexed { index, note ->
        if (index > 0) append(',')
        append("{\"id\":").append(note.id)
        append(",\"postId\":").append(note.postId)
        append(",\"x\":").append(note.x)
        append(",\"y\":").append(note.y)
        append(",\"width\":").append(note.width)
        append(",\"height\":").append(note.height)
        append(",\"isActive\":").append(if (note.isActive) "true" else "false")
        append(",\"body\":")
        appendJsonString(note.body)
        append(",\"creatorName\":")
        if (note.creatorName == null) append("null") else appendJsonString(note.creatorName)
        append('}')
    }
    append(']')
}

internal fun decodeOfflineNotes(raw: String): List<Note> {
    if (raw.isBlank()) return emptyList()
    return runCatching { NoteJsonReader(raw).readNotes() }.getOrDefault(emptyList())
}

internal interface OfflineNotesStore {
    suspend fun load(site: String, postId: Long): OfflineNotesRecord?
    suspend fun loadBatch(site: String, postIds: List<Long>): List<OfflineNotesRecord>
    suspend fun save(record: OfflineNotesRecord)
    suspend fun delete(site: String, postId: Long)
    suspend fun deleteBatch(site: String, postIds: List<Long>)
    suspend fun clear(site: String)
}

internal class RoomOfflineNotesStore(
    private val dao: OfflineNoteDao,
) : OfflineNotesStore {
    override suspend fun load(site: String, postId: Long): OfflineNotesRecord? =
        dao.load(site, postId)?.toRecord()

    override suspend fun loadBatch(site: String, postIds: List<Long>): List<OfflineNotesRecord> {
        val ids = postIds.distinct()
        if (ids.isEmpty()) return emptyList()
        return dao.loadBatch(site, ids).map { it.toRecord() }
    }

    override suspend fun save(record: OfflineNotesRecord) {
        dao.upsert(
            OfflineNoteEntity(
                site = record.site,
                postId = record.postId,
                notesJson = encodeOfflineNotes(record.notes),
                updatedAt = record.updatedAt,
            ),
        )
    }

    override suspend fun delete(site: String, postId: Long) = dao.delete(site, postId)

    override suspend fun deleteBatch(site: String, postIds: List<Long>) = dao.deleteBatch(site, postIds)

    override suspend fun clear(site: String) = dao.clear(site)
}

internal class OfflineNotesRepository(
    private val store: OfflineNotesStore,
    private val site: Site,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Returns null when no Notes have ever been stored for [postId] on this Site. */
    suspend fun load(postId: Long): OfflineNotesRecord? =
        store.load(site.id, postId)?.takeIf { it.site == site.id && it.postId == postId }

    suspend fun loadMany(postIds: Collection<Long>): Map<Long, OfflineNotesRecord> {
        val ids = postIds.distinct()
        if (ids.isEmpty()) return emptyMap()
        return store.loadBatch(site.id, ids)
            .filter { it.site == site.id && it.postId in ids }
            .associateBy { it.postId }
    }

    /** Stores already-normalized Notes, keeping [OfflineNotesRecord.updatedAt] monotonic. */
    suspend fun save(postId: Long, notes: List<Note>): OfflineNotesRecord {
        val previous = store.load(site.id, postId)?.updatedAt
        val updatedAt = maxOf(now(), previous ?: Long.MIN_VALUE)
        val record = OfflineNotesRecord(site.id, postId, notes, updatedAt)
        store.save(record)
        return record
    }

    /** Normalizes Notes against the Post's original dimensions before storing them. */
    suspend fun save(post: Post, notes: List<Note>): OfflineNotesRecord =
        save(post.id, normalizeNotes(post.width, post.height, notes))

    suspend fun delete(postId: Long) = store.delete(site.id, postId)

    suspend fun deleteMany(postIds: Collection<Long>) {
        val ids = postIds.distinct()
        if (ids.isEmpty()) return
        store.deleteBatch(site.id, ids)
    }

    suspend fun clear() = store.clear(site.id)
}

/** Loads raw stored offline Notes for a downloaded Post without any network request. */
internal suspend fun loadStoredOfflineNotes(context: Context, site: Site, postId: Long): List<Note>? =
    OfflineNotesRepository(
        RoomOfflineNotesStore(AppDatabase.get(context).offlineNoteDao()),
        site,
    ).load(postId)?.notes

private fun OfflineNoteEntity.toRecord() = OfflineNotesRecord(
    site = site,
    postId = postId,
    notes = decodeOfflineNotes(notesJson),
    updatedAt = updatedAt,
)

private fun StringBuilder.appendJsonString(value: String): StringBuilder {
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
            else -> if (ch < ' ') {
                append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
    return append('"')
}

private class NoteJsonReader(private val text: String) {
    private var index = 0

    fun readNotes(): List<Note> {
        expect('[')
        skipWhitespace()
        if (peek() == ']') {
            index++
            return emptyList()
        }
        val notes = mutableListOf<Note>()
        while (true) {
            skipWhitespace()
            notes += readNote()
            skipWhitespace()
            when (next()) {
                ',' -> continue
                ']' -> return notes
                else -> error("Expected , or ]")
            }
        }
    }

    private fun readNote(): Note {
        expect('{')
        var id = 0L
        var postId = 0L
        var x = 0
        var y = 0
        var width = 0
        var height = 0
        var isActive = false
        var body = ""
        var creatorName: String? = null
        skipWhitespace()
        if (peek() == '}') {
            index++
        } else {
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                when (key) {
                    "id" -> id = readLong()
                    "postId" -> postId = readLong()
                    "x" -> x = readLong().toInt()
                    "y" -> y = readLong().toInt()
                    "width" -> width = readLong().toInt()
                    "height" -> height = readLong().toInt()
                    "isActive" -> isActive = readBoolean()
                    "body" -> body = readString()
                    "creatorName" -> creatorName = readNullableString()
                    else -> skipValue()
                }
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    '}' -> break
                    else -> error("Expected , or }")
                }
            }
        }
        return Note(
            id = id,
            postId = postId,
            x = x,
            y = y,
            width = width,
            height = height,
            isActive = isActive,
            body = body,
            creatorName = creatorName,
        )
    }

    private fun readString(): String {
        expect('"')
        val value = StringBuilder()
        while (true) {
            when (val ch = next()) {
                '"' -> return value.toString()
                '\\' -> when (val escaped = next()) {
                    '"' -> value.append('"')
                    '\\' -> value.append('\\')
                    '/' -> value.append('/')
                    'b' -> value.append('\b')
                    'f' -> value.append('\u000C')
                    'n' -> value.append('\n')
                    'r' -> value.append('\r')
                    't' -> value.append('\t')
                    'u' -> {
                        require(index + 4 <= text.length)
                        val hex = text.substring(index, index + 4)
                        index += 4
                        value.append(hex.toInt(16).toChar())
                    }
                    else -> error("Invalid escape: $escaped")
                }
                else -> value.append(ch)
            }
        }
    }

    private fun readNullableString(): String? = if (peek() == 'n') {
        readLiteral("null")
        null
    } else {
        readString()
    }

    private fun readLong(): Long {
        skipWhitespace()
        val start = index
        if (peek() == '-') index++
        while (index < text.length && text[index] in '0'..'9') index++
        require(index > start)
        return text.substring(start, index).toLong()
    }

    private fun readBoolean(): Boolean {
        skipWhitespace()
        return when {
            text.startsWith("true", index) -> {
                index += 4
                true
            }
            text.startsWith("false", index) -> {
                index += 5
                false
            }
            else -> error("Expected boolean")
        }
    }

    private fun skipValue() {
        skipWhitespace()
        when (peek()) {
            '"' -> readString()
            '{' -> skipNested('{', '}')
            '[' -> skipNested('[', ']')
            't' -> readLiteral("true")
            'f' -> readLiteral("false")
            'n' -> readLiteral("null")
            else -> {
                val start = index
                while (index < text.length && text[index] !in " \t\r\n,}]") index++
                require(index > start)
            }
        }
    }

    private fun skipNested(open: Char, close: Char) {
        expect(open)
        var depth = 1
        while (depth > 0) {
            when (next()) {
                '"' -> skipStringBody()
                open -> depth++
                close -> depth--
            }
        }
    }

    private fun skipStringBody() {
        while (true) {
            when (next()) {
                '"' -> return
                '\\' -> next()
            }
        }
    }

    private fun readLiteral(literal: String) {
        require(text.startsWith(literal, index))
        index += literal.length
    }

    private fun expect(char: Char) {
        skipWhitespace()
        require(next() == char)
    }

    private fun peek(): Char {
        require(index < text.length)
        return text[index]
    }

    private fun next(): Char {
        require(index < text.length)
        return text[index++]
    }

    private fun skipWhitespace() {
        while (index < text.length && text[index] in " \t\r\n") index++
    }
}
