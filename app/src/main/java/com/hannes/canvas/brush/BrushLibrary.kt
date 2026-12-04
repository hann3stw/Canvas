package com.hannes.canvas.brush

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

@Serializable
private data class BrushStore(
    val user: List<Brush> = emptyList(),
    val overrides: List<Brush> = emptyList(),
    val favorites: List<String>? = null,
    /** Display order of all brush ids (user brushes are inserted after their source). */
    val order: List<String> = emptyList(),
)

/**
 * All brushes (built-ins, possibly edited, plus user brushes) and the favorite order.
 * Main thread only; persisted as JSON in the app's files directory.
 */
class BrushLibrary(context: Context) {
    private val file = File(context.filesDir, "brushes.json")
    private val io = Executors.newSingleThreadExecutor()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private var user = mutableListOf<Brush>()
    private val overrides = LinkedHashMap<String, Brush>()
    private var order = mutableListOf<String>()

    private val _brushes = MutableStateFlow<List<Brush>>(emptyList())
    val brushes: StateFlow<List<Brush>> = _brushes.asStateFlow()

    private val _favorites = MutableStateFlow(BuiltinBrushes.defaultFavorites)
    val favorites: StateFlow<List<String>> = _favorites.asStateFlow()

    init {
        runCatching {
            if (file.exists()) {
                val s = json.decodeFromString<BrushStore>(file.readText())
                user = s.user.toMutableList()
                s.overrides.forEach { overrides[it.id] = it }
                s.favorites?.let { _favorites.value = it }
                order = s.order.toMutableList()
            }
        }
        publish()
    }

    private fun publish() {
        val all = LinkedHashMap<String, Brush>()
        for (b in BuiltinBrushes.all) all[b.id] = overrides[b.id] ?: b
        for (b in user) all[b.id] = b
        // keep stored order, append anything new
        val ids = order.filter { it in all }.toMutableList()
        for (id in all.keys) if (id !in ids) ids.add(id)
        order = ids
        _brushes.value = ids.map { all.getValue(it) }
        _favorites.value = _favorites.value.filter { it in all }
    }

    private fun save() {
        val store = BrushStore(user.toList(), overrides.values.toList(), _favorites.value, order.toList())
        val text = json.encodeToString(BrushStore.serializer(), store)
        io.execute { runCatching { file.writeText(text) } }
    }

    fun byId(id: String?): Brush? = _brushes.value.firstOrNull { it.id == id }

    fun isModified(id: String) = overrides.containsKey(id)

    /** Saves changed settings (built-ins are stored as overrides and can be reset). */
    fun update(b: Brush) {
        if (BuiltinBrushes.all.any { it.id == b.id }) overrides[b.id] = b
        else user.replaceAll { if (it.id == b.id) b else it }
        publish(); save()
    }

    fun duplicate(b: Brush, newName: String): Brush {
        val copy = b.copy(id = "u_" + UUID.randomUUID().toString().take(8), name = newName, builtinKey = null)
        user.add(copy)
        val idx = order.indexOf(b.id)
        if (idx >= 0) order.add(idx + 1, copy.id) else order.add(copy.id)
        publish(); save()
        return copy
    }

    fun rename(id: String, name: String) {
        val b = byId(id) ?: return
        update(b.copy(name = name.trim()))
    }

    fun delete(id: String) {
        if (user.removeAll { it.id == id }) {
            _favorites.value = _favorites.value - id
            order.remove(id)
            publish(); save()
        }
    }

    fun reset(id: String) {
        if (overrides.remove(id) != null) {
            publish(); save()
        }
    }

    fun isFavorite(id: String) = id in _favorites.value

    fun toggleFavorite(id: String) {
        _favorites.value = if (id in _favorites.value) _favorites.value - id else _favorites.value + id
        save()
    }

    fun moveFavorite(id: String, delta: Int) {
        val list = _favorites.value.toMutableList()
        val i = list.indexOf(id)
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list.removeAt(i)
        list.add(j, id)
        _favorites.value = list
        save()
    }
}
