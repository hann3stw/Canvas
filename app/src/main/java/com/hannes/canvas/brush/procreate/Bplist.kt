package com.hannes.canvas.brush.procreate

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reference to another object in a keyed archive. */
data class Uid(val index: Int)

/**
 * Minimal reader for Apple binary property lists ("bplist00").
 * Returns Map<String, Any?>, List<Any?>, String, Long, Double, Boolean, ByteArray, Uid or null.
 */
class Bplist private constructor(private val b: ByteArray) {
    private val offsetSize: Int
    private val refSize: Int
    private val offsets: LongArray
    private val top: Int
    private var depth = 0

    init {
        require(b.size >= 40 && String(b, 0, 8, Charsets.US_ASCII).startsWith("bplist")) { "not a binary plist" }
        val t = b.size - 32
        offsetSize = b[t + 6].toInt() and 0xFF
        refSize = b[t + 7].toInt() and 0xFF
        val numObjects = readUInt(t + 8, 8)
        top = readUInt(t + 16, 8).toInt()
        val tableOffset = readUInt(t + 24, 8)
        require(numObjects in 1..5_000_000 && tableOffset + numObjects * offsetSize <= b.size) { "corrupt plist" }
        offsets = LongArray(numObjects.toInt()) { readUInt((tableOffset + it * offsetSize).toInt(), offsetSize) }
    }

    private fun readUInt(pos: Int, n: Int): Long {
        require(pos >= 0 && pos + n <= b.size) { "out of bounds" }
        var v = 0L
        for (i in 0 until n) v = (v shl 8) or (b[pos + i].toLong() and 0xFF)
        return v
    }

    private fun lengthAt(pos: Int, low: Int): Pair<Int, Int> {
        if (low != 0xF) return low to pos + 1
        val m = b[pos + 1].toInt() and 0xFF
        val n = 1 shl (m and 0xF)
        return readUInt(pos + 2, n).toInt() to pos + 2 + n
    }

    fun obj(index: Int): Any? {
        require(index in offsets.indices) { "bad object ref" }
        require(++depth < 64) { "plist too deep" }
        try {
            val pos = offsets[index].toInt()
            val marker = b[pos].toInt() and 0xFF
            val hi = marker shr 4
            val low = marker and 0xF
            return when (hi) {
                0x0 -> when (low) { 0x8 -> false; 0x9 -> true; else -> null }
                0x1 -> {
                    val n = 1 shl low
                    if (n == 8) ByteBuffer.wrap(b, pos + 1, 8).long else readUInt(pos + 1, n)
                }
                0x2 -> {
                    val n = 1 shl low
                    if (n == 4) ByteBuffer.wrap(b, pos + 1, 4).order(ByteOrder.BIG_ENDIAN).float.toDouble()
                    else ByteBuffer.wrap(b, pos + 1, 8).order(ByteOrder.BIG_ENDIAN).double
                }
                0x3 -> ByteBuffer.wrap(b, pos + 1, 8).double
                0x4 -> { val (n, p) = lengthAt(pos, low); b.copyOfRange(p, p + n) }
                0x5 -> { val (n, p) = lengthAt(pos, low); String(b, p, n, Charsets.US_ASCII) }
                0x6 -> { val (n, p) = lengthAt(pos, low); String(b, p, n * 2, Charsets.UTF_16BE) }
                0x8 -> Uid(readUInt(pos + 1, low + 1).toInt())
                0xA, 0xC -> {
                    val (n, p) = lengthAt(pos, low)
                    List(n) { obj(readUInt(p + it * refSize, refSize).toInt()) }
                }
                0xD -> {
                    val (n, p) = lengthAt(pos, low)
                    val m = LinkedHashMap<String, Any?>(n * 2)
                    for (i in 0 until n) {
                        val k = obj(readUInt(p + i * refSize, refSize).toInt())
                        val v = obj(readUInt(p + (n + i) * refSize, refSize).toInt())
                        m[k.toString()] = v
                    }
                    m
                }
                else -> null
            }
        } finally {
            depth--
        }
    }

    companion object {
        fun parse(bytes: ByteArray): Any? = Bplist(bytes).let { it.obj(it.top) }
    }
}

/** Resolves NSKeyedArchiver object graphs on top of [Bplist]. */
class KeyedArchive(bytes: ByteArray) {
    private val objects: List<Any?>
    val root: Map<String, Any?>

    init {
        val top = Bplist.parse(bytes) as? Map<*, *> ?: error("not a keyed archive")
        @Suppress("UNCHECKED_CAST")
        objects = top["\$objects"] as? List<Any?> ?: error("no objects")
        val rootRef = (top["\$top"] as? Map<*, *>)?.get("root")
        @Suppress("UNCHECKED_CAST")
        root = resolve(rootRef) as? Map<String, Any?> ?: error("no root")
    }

    /** Follows a [Uid]; "$null" becomes null. */
    fun resolve(v: Any?): Any? {
        val r = if (v is Uid) objects.getOrNull(v.index) else v
        return if (r == "\$null") null else r
    }

    fun get(key: String): Any? = resolve(root[key])

    fun num(key: String, def: Float): Float = when (val v = get(key)) {
        is Double -> v.toFloat()
        is Long -> v.toFloat()
        is Boolean -> if (v) 1f else 0f
        else -> def
    }

    fun bool(key: String, def: Boolean = false): Boolean = when (val v = get(key)) {
        is Boolean -> v
        is Long -> v != 0L
        is Double -> v != 0.0
        else -> def
    }

    fun string(key: String): String? = get(key) as? String

    /** Curve points ("{x, y}" strings in an NSArray) flattened to x0, y0, x1, y1, ... */
    fun curve(key: String): List<Float> {
        val c = get(key) as? Map<*, *> ?: return emptyList()
        val arr = resolve(c["points"]) as? Map<*, *> ?: return emptyList()
        val items = arr["NS.objects"] as? List<*> ?: return emptyList()
        val out = ArrayList<Float>()
        for (it in items) {
            val s = resolve(it) as? String ?: continue
            val nums = s.trim('{', '}', ' ').split(',').mapNotNull { n -> n.trim().toFloatOrNull() }
            if (nums.size == 2) { out.add(nums[0]); out.add(nums[1]) }
        }
        return out
    }
}
