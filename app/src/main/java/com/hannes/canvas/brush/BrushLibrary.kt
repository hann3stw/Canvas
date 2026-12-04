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

/** A stored (imported) brush set. */
@Serializable
data class StoredBrushSet(val id: String, val name: String, val brushIds: List<String>)

@Serializable
private data class BrushStore(
    val user: List<Brush> = emptyList(),
    val overrides: List<Brush> = emptyList(),
    val favorites: List<String>? = null,
    /** Display order of built-in and own brushes (own brushes are inserted after their source). */
    val order: List<String> = emptyList(),
    val sets: List<StoredBrushSet> = emptyList(),
)

/** A group of brushes as shown in the library. */
data class BrushSetView(
    val id: String,
    /** User-visible name; empty for the built-in groups (localized in the UI). */
    val name: String,
    val brushes: List<Brush>,
    val imported: Boolean,
)

/**
 * All brushes (built-ins, possibly edited, own brushes and imported sets) and the favorite order.
 * Main thread only; persisted as JSON in the app's files directory.
 */
class BrushLibrary(context: Context) {
    private val file = File(context.filesDir, "brushes.json")
    private val io = Executors.newSingleThreadExecutor()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private var user = mutableListOf<Brush>()
    private val overrides = LinkedHashMap<String, Brush>()
    private var order = mutableListOf<String>()
    private var sets = mutableListOf<StoredBrushSet>()

    private val _brushes = MutableStateFlow<List<Brush>>(emptyList())
    val brushes: StateFlow<List<Brush>> = _brushes.asStateFlow()

    private val _sets = MutableStateFlow<List<BrushSetView>>(emptyList())
    val brushSets: StateFlow<List<BrushSetView>> = _sets.asStateFlow()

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
                sets = s.sets.toMutableList()
            }
        }
        publish()
    }

    private fun importedIds(): Set<String> = sets.flatMapTo(HashSet()) { it.brushIds }

    private fun publish() {
        val byId = LinkedHashMap<String, Brush>()
        for (b in BuiltinBrushes.all) byId[b.id] = overrides[b.id] ?: b
        for (b in user) byId[b.id] = b
        val inSets = importedIds()
        // built-in + own brushes keep the stored order, anything new is appended
        val ids = order.filter { it in byId && it !in inSets }.toMutableList()
        for (id in byId.keys) if (id !in ids && id !in inSets) ids.add(id)
        order = ids
        sets = sets.map { s -> s.copy(brushIds = s.brushIds.filter { it in byId }) }.toMutableList()

        val builtinIds = BuiltinBrushes.all.map { it.id }.toSet()
        val views = ArrayList<BrushSetView>()
        views.add(BrushSetView(SET_BUILTIN, "", ids.filter { it in builtinIds }.map { byId.getValue(it) }, false))
        val mine = ids.filter { it !in builtinIds }.map { byId.getValue(it) }
        if (mine.isNotEmpty()) views.add(BrushSetView(SET_MINE, "", mine, false))
        for (s in sets) views.add(BrushSetView(s.id, s.name, s.brushIds.map { byId.getValue(it) }, true))

        _brushes.value = ids.map { byId.getValue(it) } + sets.flatMap { s -> s.brushIds.map { byId.getValue(it) } }
        _sets.value = views
        _favorites.value = _favorites.value.filter { it in byId }
    }

    private fun save() {
        val store = BrushStore(user.toList(), overrides.values.toList(), _favorites.value, order.toList(), sets.toList())
        val text = json.encodeToString(BrushStore.serializer(), store)
        io.execute { runCatching { file.writeText(text) } }
    }

    fun byId(id: String?): Brush? = _brushes.value.firstOrNull { it.id == id }

    fun isModified(id: String) = overrides.containsKey(id)

    /** Id of the set that contains the brush. */
    fun setOf(brushId: String): String =
        sets.firstOrNull { brushId in it.brushIds }?.id
            ?: if (BuiltinBrushes.all.any { it.id == brushId }) SET_BUILTIN else SET_MINE

    /** Saves changed settings (built-ins are stored as overrides and can be reset). */
    fun update(b: Brush) {
        if (BuiltinBrushes.all.any { it.id == b.id }) overrides[b.id] = b
        else user.replaceAll { if (it.id == b.id) b else it }
        publish(); save()
    }

    fun duplicate(b: Brush, newName: String): Brush {
        val copy = b.copy(id = "u_" + UUID.randomUUID().toString().take(8), name = newName, builtinKey = null)
        user.add(copy)
        val set = sets.indexOfFirst { b.id in it.brushIds }
        if (set >= 0) {
            val s = sets[set]
            val list = s.brushIds.toMutableList()
            list.add(list.indexOf(b.id) + 1, copy.id)
            sets[set] = s.copy(brushIds = list)
        } else {
            val idx = order.indexOf(b.id)
            if (idx >= 0) order.add(idx + 1, copy.id) else order.add(copy.id)
        }
        publish(); save()
        return copy
    }

    fun rename(id: String, name: String) {
        val b = byId(id) ?: return
        update(b.copy(name = name.trim()))
    }

    fun delete(id: String) {
        val removed = user.firstOrNull { it.id == id } ?: return
        user.remove(removed)
        _favorites.value = _favorites.value - id
        order.remove(id)
        sets = sets.map { s -> s.copy(brushIds = s.brushIds - id) }.toMutableList()
        releaseTextures(listOf(removed))
        publish(); save()
    }

    fun reset(id: String) {
        if (overrides.remove(id) != null) {
            publish(); save()
        }
    }

    // ------------------------------------------------------------ sets

    /** Adds imported brushes as a new set and returns its id. */
    fun importSet(name: String, brushes: List<Brush>): String {
        val existing = sets.map { it.name }.toSet()
        var unique = name
        var n = 2
        while (unique in existing) unique = "$name ($n)".also { n++ }
        val id = "set_" + UUID.randomUUID().toString().take(8)
        user.addAll(brushes)
        sets.add(StoredBrushSet(id, unique, brushes.map { it.id }))
        publish(); save()
        return id
    }

    fun renameSet(id: String, name: String) {
        val i = sets.indexOfFirst { it.id == id }
        if (i < 0 || name.isBlank()) return
        sets[i] = sets[i].copy(name = name.trim())
        publish(); save()
    }

    fun deleteSet(id: String) {
        val s = sets.firstOrNull { it.id == id } ?: return
        sets.remove(s)
        val removed = user.filter { it.id in s.brushIds }
        user.removeAll { it.id in s.brushIds }
        _favorites.value = _favorites.value - s.brushIds.toSet()
        releaseTextures(removed)
        publish(); save()
    }

    /** Deletes imported textures no remaining brush uses. */
    private fun releaseTextures(removed: List<Brush>) {
        val stillUsed = HashSet<String>()
        for (b in user) { stillUsed.add(b.shape); b.grain?.let(stillUsed::add) }
        for (b in overrides.values) { stillUsed.add(b.shape); b.grain?.let(stillUsed::add) }
        for (b in removed) {
            for (t in listOfNotNull(b.shape, b.grain)) {
                if (t.startsWith("img:") && t !in stillUsed) BrushTextures.delete(t)
            }
        }
    }

    // ------------------------------------------------------- favorites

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

    companion object {
        const val SET_BUILTIN = "builtin"
        const val SET_MINE = "mine"
        const val SET_FAVORITES = "favorites"
    }
}
