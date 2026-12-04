package com.hannes.canvas

import com.hannes.canvas.brush.procreate.Uid
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Tiny binary plist writer for test fixtures (1-byte refs, 2-byte offsets). */
object KeyedArchiveFixture {
    private class Writer {
        val objs = ArrayList<ByteArray>()

        fun add(v: Any?): Int {
            val idx = objs.size
            objs.add(ByteArray(0))
            objs[idx] = when (v) {
                is String -> (
                    if (v.length < 15) byteArrayOf((0x50 or v.length).toByte())
                    else byteArrayOf(0x5F, 0x10, v.length.toByte())
                    ) + v.toByteArray()
                is Long -> byteArrayOf(0x10, v.toByte())
                is Double -> byteArrayOf(0x23) + ByteBuffer.allocate(8).putDouble(v).array()
                is Boolean -> byteArrayOf(if (v) 0x09 else 0x08)
                is Uid -> byteArrayOf(0x80.toByte(), v.index.toByte())
                is List<*> -> {
                    val refs = v.map { add(it).toByte() }
                    byteArrayOf((0xA0 or refs.size).toByte()) + refs.toByteArray()
                }
                is Map<*, *> -> {
                    val keys = v.keys.map { add(it.toString()).toByte() }
                    val vals = v.values.map { add(it).toByte() }
                    byteArrayOf((0xD0 or keys.size).toByte()) + keys.toByteArray() + vals.toByteArray()
                }
                else -> byteArrayOf(0x00)
            }
            return idx
        }

        fun bytes(): ByteArray {
            val out = ByteArrayOutputStream()
            out.write("bplist00".toByteArray())
            val offsets = objs.map { val o = out.size(); out.write(it); o }
            val table = out.size()
            for (o in offsets) { out.write(o shr 8); out.write(o and 0xFF) }
            val t = ByteBuffer.allocate(32)
            t.position(6); t.put(2); t.put(1)
            t.putLong(objs.size.toLong()); t.putLong(0); t.putLong(table.toLong())
            out.write(t.array())
            return out.toByteArray()
        }
    }

    fun build(): ByteArray {
        val objects = listOf(
            "\$null",
            mapOf("name" to Uid(2), "size" to 0.25, "curve" to Uid(3)),
            "Test",
            mapOf("points" to Uid(4)),
            mapOf("NS.objects" to listOf(Uid(5), Uid(6))),
            "{0.000000, 0.000000}",
            "{1.000000, 0.500000}",
        )
        val w = Writer()
        w.add(
            mapOf(
                "\$version" to 100000L,
                "\$archiver" to "NSKeyedArchiver",
                "\$top" to mapOf("root" to Uid(1)),
                "\$objects" to objects,
            )
        )
        return w.bytes()
    }
}
