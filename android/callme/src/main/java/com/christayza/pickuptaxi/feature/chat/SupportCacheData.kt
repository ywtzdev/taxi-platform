package com.christayza.pickuptaxi.feature.chat

import java.io.*
import java.security.MessageDigest

/** CALLME_SUPPORT_CACHE_DELTA_V1. Versioned, account/scope-bound local snapshot; never auth data. */
data class SupportCacheImage(
    val rows: List<ChatWireRow> = emptyList(),
    val complete: Boolean = false,
    val cursor: String = ""
)
data class SupportCacheState(
    val rows: List<ChatWireRow> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val complete: Boolean = false,
    val sessionEpoch: String = ""
)

/** Only allowlisted scalar document fields reach disk. No JSON reflection or new dependencies. */
object SupportCacheCodec {
    const val MAX_BYTES = 64 * 1024 * 1024
    private const val MAGIC = 0x434d5331
    private fun putText(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 8 * 1024 * 1024) { "Cache field exceeds bound" }
        out.writeInt(bytes.size); out.write(bytes)
    }
    private fun text(input: DataInputStream): String {
        val size = input.readInt()
        require(size in 0..(8 * 1024 * 1024) && size <= input.available()) { "Invalid cache text" }
        return ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
    }
    fun encode(ownerAndScope: String, image: SupportCacheImage): ByteArray {
        require(image.rows.size <= 100_000)
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeInt(MAGIC); putText(out, ownerAndScope)
            out.writeBoolean(image.complete); putText(out, image.cursor); out.writeInt(image.rows.size)
            image.rows.forEach { row ->
                putText(out, row.id); putText(out, row.updatedAt)
                require(row.data.size <= 32); out.writeInt(row.data.size)
                row.data.toSortedMap().forEach { (key, value) ->
                    putText(out, key)
                    when (value) {
                        is String -> { out.writeByte(1); putText(out, value) }
                        is Boolean -> { out.writeByte(2); out.writeBoolean(value) }
                        is Byte, is Short, is Int, is Long -> { out.writeByte(3); out.writeLong((value as Number).toLong()) }
                        is Float, is Double -> { out.writeByte(4); out.writeDouble((value as Number).toDouble()) }
                        else -> error("Unsupported cache scalar")
                    }
                }
                require(buffer.size() <= MAX_BYTES - 32) { "Cache snapshot exceeds bound" }
            }
        }
        val body = buffer.toByteArray()
        return body + MessageDigest.getInstance("SHA-256").digest(body)
    }
    fun decode(ownerAndScope: String, bytes: ByteArray): SupportCacheImage {
        require(bytes.size in 36..MAX_BYTES) { "Invalid cache size" }
        val body = bytes.copyOfRange(0, bytes.size - 32)
        require(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(body), bytes.takeLast(32).toByteArray())) { "Cache checksum mismatch" }
        return DataInputStream(ByteArrayInputStream(body)).use { input ->
            require(input.readInt() == MAGIC && text(input) == ownerAndScope) { "Cache owner/scope mismatch" }
            val complete = input.readBoolean(); val cursor = text(input); val count = input.readInt()
            require(count in 0..100_000)
            val ids = mutableSetOf<String>()
            val rows = (0 until count).map {
                val id = text(input); val updated = text(input); val fields = input.readInt()
                require(id.isNotBlank() && ids.add(id) && fields in 0..32)
                val data = linkedMapOf<String, Any>()
                repeat(fields) {
                    val key = text(input); require(key !in data)
                    data[key] = when (input.readByte().toInt()) {
                        1 -> text(input); 2 -> input.readBoolean(); 3 -> input.readLong(); 4 -> input.readDouble()
                        else -> error("Invalid cache scalar type")
                    }
                }
                ChatWireRow(id, data, updated)
            }
            require(input.available() == 0) { "Trailing cache payload" }
            SupportCacheImage(rows, complete, cursor)
        }
    }
}

/** Synchronous reducer; the feed serializes all calls on its IO mutex. */
class SupportCacheBook(image: SupportCacheImage = SupportCacheImage(), private val preserveRead: Boolean = false) {
    val rows = linkedMapOf<String, ChatWireRow>().apply { image.rows.forEach { put(it.id, it) } }
    var complete = image.complete; private set
    var cursor = image.cursor; private set
    private var scanning = false
    private val journal = linkedMapOf<String, ChatWireRow?>()
    fun begin() { check(!scanning); scanning = true; journal.clear() }
    private fun merge(row: ChatWireRow): Boolean {
        val old = rows[row.id]
        if (old != null && old.updatedAt > row.updatedAt) return false
        val next = if (preserveRead && old?.data?.get("isRead") == true && row.data["isRead"] != true)
            row.copy(data = row.data + ("isRead" to true)) else row
        if (old == next) return false
        rows[row.id] = next; return true
    }
    fun event(id: String, row: ChatWireRow?): Boolean {
        if (scanning) {
            val previous = journal[id]
            if (row == null || previous == null || row.updatedAt >= previous.updatedAt) journal[id] = row
        }
        return if (row == null) rows.remove(id) != null else merge(row)
    }
    fun page(page: List<ChatWireRow>): Boolean {
        var changed = false
        page.forEach { row ->
            if (journal.containsKey(row.id)) {
                val current = journal[row.id]
                if (current != null) changed = merge(current) || changed
            } else changed = merge(row) || changed
        }
        return changed
    }
    /** An ID inventory is used ONLY after a connection gap/manual repair, never for rendering. */
    fun finish(newCursor: String, inventory: Set<String>? = null) {
        if (inventory != null) rows.keys.toList().filter { it !in inventory && it !in journal }.forEach(rows::remove)
        journal.forEach { (id, row) -> if (row == null) rows.remove(id) else merge(row) }
        cursor = maxOf(cursor, newCursor); complete = true; scanning = false; journal.clear()
    }
    fun failed() { scanning = false; journal.clear() /* keep prior checkpoint and usable cached rows */ }
    fun image() = SupportCacheImage(rows.values.toList(), complete, cursor)
}
