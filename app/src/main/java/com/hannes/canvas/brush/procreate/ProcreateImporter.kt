package com.hannes.canvas.brush.procreate

import com.hannes.canvas.brush.Brush
import com.hannes.canvas.brush.BrushTextures
import com.hannes.canvas.brush.GrayImage
import com.hannes.canvas.brush.RotationMode
import com.hannes.canvas.brush.TextureKind
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Decodes a PNG into "white = paint" grayscale (luminance times alpha). */
fun interface PngDecoder {
    fun decode(bytes: ByteArray): GrayImage?
}

class ImportException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NOT_A_BRUSH_FILE, TOO_LARGE, NO_BRUSHES }
}

/**
 * Reads Procreate .brushset / .brush files (ZIP archives with NSKeyedArchiver "Brush.archive"
 * files plus Shape.png / Grain.png) and converts them to Canvas brushes.
 */
class ProcreateImporter(private val decoder: PngDecoder) {

    class Result(val setName: String, val brushes: List<Brush>, val skipped: Int)

    fun read(input: InputStream, fileName: String): Result {
        val files = unzip(input)
        val archives = files.keys.filter { it == "Brush.archive" || (it.endsWith("/Brush.archive") && it.count { c -> c == '/' } == 1) }
        if (archives.isEmpty()) throw ImportException(ImportException.Reason.NOT_A_BRUSH_FILE)

        // brushset.plist gives the order and the set name
        var setName = fileName.substringBeforeLast('.').ifBlank { "Procreate" }
        var order: List<String> = emptyList()
        files["brushset.plist"]?.let { bytes ->
            parseSetPlist(bytes)?.let { (name, ids) ->
                if (!name.isNullOrBlank()) setName = name.trim()
                order = ids
            }
        }
        val dirs = archives.map { it.substringBeforeLast("/Brush.archive", "") }
        val sorted = dirs.sortedBy { d -> order.indexOf(d).let { if (it < 0) Int.MAX_VALUE else it } }

        val brushes = ArrayList<Brush>()
        var skipped = 0
        for ((n, d) in sorted.withIndex()) {
            val prefix = if (d.isEmpty()) "" else "$d/"
            val brush = runCatching {
                val archive = KeyedArchive(files.getValue(prefix + "Brush.archive"))
                convert(archive, files[prefix + "Shape.png"], files[prefix + "Grain.png"], n + 1)
            }.getOrNull()
            if (brush != null) brushes.add(brush) else skipped++
        }
        if (brushes.isEmpty()) throw ImportException(ImportException.Reason.NO_BRUSHES)
        return Result(setName, brushes, skipped)
    }

    // ------------------------------------------------------------ files

    private fun unzip(input: InputStream): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.replace('\\', '/').trimStart('/')
                if (e.isDirectory || name.contains("..") || name.startsWith("__MACOSX")) continue
                val base = name.substringAfterLast('/')
                val wanted = base == "Brush.archive" || base == "Shape.png" || base == "Grain.png" || name == "brushset.plist"
                if (!wanted || name.contains("/Reset/") || name.startsWith("Reset/")) continue
                val bos = ByteArrayOutputStream()
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    bos.write(buf, 0, n)
                    total += n
                    if (bos.size() > MAX_ENTRY || total > MAX_TOTAL) throw ImportException(ImportException.Reason.TOO_LARGE)
                }
                out[name] = bos.toByteArray()
            }
        }
        if (out.isEmpty()) throw ImportException(ImportException.Reason.NOT_A_BRUSH_FILE)
        return out
    }

    /** Name and brush folder order from brushset.plist (XML or binary). */
    private fun parseSetPlist(bytes: ByteArray): Pair<String?, List<String>>? = runCatching {
        if (bytes.size > 8 && String(bytes, 0, 6, Charsets.US_ASCII) == "bplist") {
            val m = Bplist.parse(bytes) as? Map<*, *> ?: return null
            (m["name"] as? String) to ((m["brushes"] as? List<*>)?.filterIsInstance<String>() ?: emptyList())
        } else {
            val xml = String(bytes, Charsets.UTF_8)
            val name = Regex("<key>name</key>\\s*<string>([^<]*)</string>").find(xml)?.groupValues?.get(1)?.let(::unescape)
            val arr = Regex("<key>brushes</key>\\s*<array>(.*?)</array>", RegexOption.DOT_MATCHES_ALL).find(xml)?.groupValues?.get(1) ?: ""
            name to Regex("<string>([^<]*)</string>").findAll(arr).map { it.groupValues[1] }.toList()
        }
    }.getOrNull()

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")

    // -------------------------------------------------------- conversion

    private fun texture(png: ByteArray?, kind: TextureKind, invert: Boolean, brightness: Float, contrast: Float): String? {
        val img = png?.let { decoder.decode(it) } ?: return null
        if (invert || brightness != 0f || contrast != 0f) {
            val k = 1f + contrast
            for (i in img.data.indices) {
                var v = (img.data[i].toInt() and 0xFF) / 255f
                if (invert) v = 1f - v
                v = ((v - 0.5f) * k + 0.5f + brightness).coerceIn(0f, 1f)
                img.data[i] = (v * 255f + 0.5f).toInt().toByte()
            }
        }
        val size = if (kind == TextureKind.SHAPE) SHAPE_SIZE else BrushTextures.GRAIN_SIZE
        return BrushTextures.addGray(img, kind, size)
    }

    private fun convert(a: KeyedArchive, shapePng: ByteArray?, grainPng: ByteArray?, index: Int): Brush {
        val name = a.string("name")?.trim()?.ifBlank { null } ?: "Brush $index"

        // --- size and opacity
        val minU = a.num("minSize", 0.01f).coerceAtLeast(0f)
        val maxU = a.num("maxSize", 1f).coerceAtLeast(minU + 0.001f)
        val paint = a.num("paintSize", 0.2f).coerceIn(0f, 1f)
        val minPx = (minU * SIZE_PX).coerceIn(1f, 400f)
        val maxPx = (maxU * SIZE_PX).coerceIn(minPx + 1f, 1000f)
        val defPx = ((minU + (maxU - minU) * paint) * SIZE_PX).coerceIn(minPx, maxPx)
        val minOp = a.num("minOpacity", 0f).coerceIn(0f, 1f)
        val maxOp = a.num("maxOpacity", 1f).coerceIn(minOp, 1f)
        val defOp = (minOp + (maxOp - minOp) * a.num("paintOpacity", 1f)).coerceIn(0.02f, 1f)

        // --- stroke path
        val rawSpacing = a.num("plotSpacing", 0.1f).coerceAtLeast(0.0005f)
        val spacing = max(rawSpacing, MIN_SPACING)
        // Procreate stacks ~1/spacing dabs per pixel; we emulate that saturation per dab.
        val boost = (BOOST_K / rawSpacing).coerceIn(1f, 64f)
        val smoothing = (a.num("plotSmoothing", 0f) * 0.9f + a.num("plotMovingAverageStabilization", 0f) * 0.5f)
            .coerceIn(0f, 1f)

        // --- shape
        val bundledShape = a.string("bundledShapePath")
        var shape = texture(shapePng, TextureKind.SHAPE, a.bool("shapeInverted"), 0f, 0f)
        var hardness = 1f
        var roundness = a.num("shapeRoundness", 1f).coerceIn(0.05f, 1f)
        if (shape == null) {
            val b = bundledShape?.lowercase() ?: ""
            shape = Brush.SHAPE_ROUND
            hardness = when {
                "soft" in b || "airbrush" in b -> 0f
                "hard" in b -> 0.95f
                else -> 0.85f
            }
            if ("oval" in b) roundness *= 0.55f
        }
        val rotationMode = when {
            a.bool("shapeAzimuth") -> RotationMode.PEN
            kotlin.math.abs(a.num("shapeRotation", 0f)) >= 0.5f -> RotationMode.DIRECTION
            else -> RotationMode.FIXED
        }
        val angleDeg = Math.toDegrees(a.num("shapeAngle", 0f).toDouble()).toFloat().let { ((it % 360f) + 360f) % 360f }
        val count = max(1, (a.num("shapeCount", 0f) * 16f).roundToInt())

        // --- grain
        val bundledGrain = a.string("bundledGrainPath")
        var grain = texture(
            grainPng, TextureKind.GRAIN, a.bool("textureInverted"),
            a.num("textureBrightness", 0f), a.num("textureContrast", 0f),
        )
        if (grain == null && bundledGrain != null) {
            val g = bundledGrain.lowercase()
            grain = when {
                "blank" in g -> null
                "canvas" in g -> "grain:canvas"
                "water" in g -> "grain:watercolor"
                "noise" in g -> "grain:noise"
                else -> "grain:paper"
            }
        }
        val texScale = a.num("textureScale", 1f).coerceIn(0.05f, 20f)
        val followSize = a.num("textureZoom", 0f) >= 0.5f
        val grainScale = if (followSize) (texScale * 0.25f).coerceIn(0.1f, 4f) else (GRAIN_SCALE_K / texScale).coerceIn(0.05f, 1f)

        // --- wet mix
        val dilution = a.num("dynamicsMix", 0f).coerceIn(0f, 1f)

        // Glaze rendering: a stroke never gets stronger than its strongest dab (MAX blending);
        // only with flow < 100 % do overlapping dabs build up.
        val flow = a.num("dynamicsGlazedFlow", 1f).coerceIn(0.01f, 1f)
        val buildUp = flow < 0.99f

        // Rendering mode. The "blending" modes (recursive mixing) mix the brush color with the
        // paint already on the canvas, like wet paint; they become our color mixing paint path.
        // Uniform blending (modulated transfer) mixes more, intense blending keeps more of its color.
        // Glaze modes stay plain strokes.
        val blending = a.bool("renderingRecursiveMixing")
        val uniform = a.bool("renderingModulatedTransfer")
        val pull = a.num("dynamicsWetAccumulation", 0.5f).coerceIn(0f, 1f)
        val charge = a.num("dynamicsLoad", 0f).coerceIn(0f, 1f)
        val pickup = if (!blending) 0f else ((0.12f + 0.2f * pull) * if (uniform) 1f else 0.75f).coerceIn(0f, 1f)
        val stretch = if (!blending) 0.3f else (0.2f + 0.4f * pull).coerceIn(0f, 1f)
        val reload = when {
            !blending -> 0.3f
            dilution > 0f -> (0.15f + 0.45f * charge).coerceIn(0f, 1f)
            else -> 0.35f
        }

        return Brush(
            id = "u_" + UUID.randomUUID().toString().take(8),
            name = name,
            minSize = minPx, maxSize = maxPx, defaultSize = defPx, defaultOpacity = defOp,
            spacing = spacing,
            scatter = a.num("plotJitter", 0f).coerceIn(0f, 2f),
            smoothing = smoothing,
            flow = flow,
            buildUp = buildUp,
            shape = shape,
            hardness = hardness,
            roundness = roundness,
            angle = angleDeg,
            rotationMode = rotationMode,
            rotationJitter = (a.num("shapeScatter", 0f) * 180f).coerceIn(0f, 180f),
            grain = grain,
            grainScale = grainScale,
            grainDepth = if (grain == null) 0f else a.num("grainDepth", 1f).coerceIn(0f, 1f),
            grainMoving = a.num("textureMovement", 1f) < 0.5f,
            pressureSize = a.num("dynamicsPressureSize", 0f).coerceIn(0f, 1f),
            pressureOpacity = a.num("dynamicsPressureOpacity", 0f).coerceIn(0f, 1f),
            tiltSize = a.num("dynamicsTiltSize", 0f).coerceIn(0f, 3f),
            tiltOpacity = a.num("dynamicsTiltOpacity", 0f).coerceIn(0f, 1f),
            sizeJitter = a.num("dynamicsJitterSize", 0f).coerceIn(0f, 1f),
            opacityJitter = a.num("dynamicsJitterOpacity", 0f).coerceIn(0f, 1f),
            speedSize = a.num("dynamicsSpeedSize", 0f).coerceIn(0f, 1f),
            speedOpacity = a.num("dynamicsSpeedOpacity", 0f).coerceIn(0f, 1f),
            pressureSizeCurve = a.curve("dynamicsPressureSizeCurve").takeUnless(::isIdentity) ?: emptyList(),
            pressureOpacityCurve = a.curve("dynamicsPressureOpacityCurve").takeUnless(::isIdentity) ?: emptyList(),
            shapeCount = count,
            shapeCountJitter = a.num("shapeCountJitter", 0f).coerceIn(0f, 1f),
            densityBoost = boost,
            grainRotation = a.num("textureRotation", 0f) * 180f,
            grainFollowSize = followSize,
            grainDepthJitter = a.num("grainDepthJitter", 0f).coerceIn(0f, 1f),
            grainOffsetJitter = a.bool("textureOffsetJitter"),
            taperStart = a.num("pencilTaperStartLength", 0f).coerceIn(0f, 1f),
            taperEnd = a.num("pencilTaperEndLength", 0f).coerceIn(0f, 1f),
            taperSize = a.num("pencilTaperSize", 0f).coerceIn(0f, 1f),
            taperOpacity = a.num("pencilTaperOpacity", 0f).coerceIn(0f, 1f),
            colorJitterHue = a.num("dynamicsJitterHue", 0f).coerceIn(0f, 1f),
            colorJitterSaturation = a.num("dynamicsJitterSaturation", 0f).coerceIn(0f, 1f),
            colorJitterLightness = a.num("dynamicsJitterLightness", 0f).coerceIn(0f, 1f),
            colorJitterDarkness = a.num("dynamicsJitterDarkness", 0f).coerceIn(0f, 1f),
            strokeJitterHue = a.num("dynamicsJitterStrokeHue", 0f).coerceIn(0f, 1f),
            strokeJitterSaturation = a.num("dynamicsJitterStrokeSaturation", 0f).coerceIn(0f, 1f),
            strokeJitterLightness = a.num("dynamicsJitterStrokeLightness", 0f).coerceIn(0f, 1f),
            strokeJitterDarkness = a.num("dynamicsJitterStrokeDarkness", 0f).coerceIn(0f, 1f),
            pressureHue = a.num("dynamicsPressureHue", 0f).coerceIn(0f, 1f),
            pressureSaturation = a.num("dynamicsPressureSaturation", 0f).coerceIn(0f, 1f),
            pressureBrightness = a.num("dynamicsPressureBrightness", 0f).coerceIn(0f, 1f),
            pressureSecondary = a.num("dynamicsPressureSecondaryColor", 0f).coerceIn(0f, 1f),
            tiltHue = a.num("dynamicsTiltHue", 0f).coerceIn(0f, 1f),
            tiltSaturation = a.num("dynamicsTiltSaturation", 0f).coerceIn(0f, 1f),
            tiltBrightness = a.num("dynamicsTiltBrightness", 0f).coerceIn(0f, 1f),
            tiltSecondary = a.num("dynamicsTiltSecondaryColor", 0f).coerceIn(0f, 1f),
            wetDilution = dilution,
            wetCharge = if (dilution > 0f) a.num("dynamicsLoad", 0f).coerceIn(0f, 1f) else 0f,
            wetPull = if (dilution > 0f) a.num("dynamicsWetAccumulation", 0f).coerceIn(0f, 1f) else 0f,
            wetJitter = if (dilution > 0f) a.num("dynamicsWetnessJitter", 0f).coerceIn(0f, 1f) else 0f,
            wetEdges = a.num("wetEdgesAmount", 0f).coerceIn(0f, 1f),
            colorPickup = pickup,
            colorReload = reload,
            colorStretch = stretch,
        )
    }

    private fun isIdentity(c: List<Float>): Boolean {
        if (c.size < 4) return true
        var i = 0
        while (i < c.size) {
            if (kotlin.math.abs(c[i] - c[i + 1]) > 0.01f) return false
            i += 2
        }
        return true
    }

    companion object {
        /** Document px per Procreate size unit. */
        const val SIZE_PX = 500f
        /** Narrowest spacing we render (denser Procreate spacing is compensated with [Brush.densityBoost]). */
        const val MIN_SPACING = 0.03f
        const val SHAPE_SIZE = 512
        /** grainScale = K / textureScale for canvas-fixed grain. */
        const val GRAIN_SCALE_K = 3f
        /** Fraction of the Procreate dab overlap that is turned into saturation. */
        var BOOST_K = 0.05f
        private const val MAX_ENTRY = 64L * 1024 * 1024
        private const val MAX_TOTAL = 400L * 1024 * 1024
    }
}
