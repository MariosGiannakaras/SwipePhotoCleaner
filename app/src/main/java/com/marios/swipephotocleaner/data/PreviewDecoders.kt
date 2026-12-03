package com.marios.swipephotocleaner.data

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import android.util.Xml
import com.caverock.androidsvg.SVG
import com.marios.swipephotocleaner.core.MediaKind
import com.marios.swipephotocleaner.core.PhotoDecodeGeometry
import com.marios.swipephotocleaner.core.PhotoDecodeRegion
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.xmlpull.v1.XmlPullParser
import kotlin.math.roundToInt

internal const val SVG_MAX_BYTES = 8 * 1024 * 1024
private const val SVG_NS = "http://www.w3.org/2000/svg"
private val urlStart = Regex("""url\s*\(""", RegexOption.IGNORE_CASE)
private val localUrl = Regex("""url\s*\(\s*(['"]?)([^)'"]+)\1\s*\)""", RegexOption.IGNORE_CASE)
private val embeddedImage = Regex("""data:image/(?:png|jpeg|jpg|webp|gif|bmp);base64,(.+)""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

internal fun isSvgName(name: String?) = name?.let {
    it.endsWith(".svg", true) || it.endsWith(".svgz", true)
} == true

internal fun isSvgMime(mime: String?) = mime?.substringBefore(';')?.trim()?.let {
    it.equals("image/svg+xml", true) || it.equals("image/svg+xml-compressed", true)
} == true

internal fun isSvgMedia(resolver: ContentResolver, uri: Uri, name: String?): Boolean =
    isSvgName(name) || isSvgMime(runCatching { resolver.getType(uri) }.getOrNull())

private fun readBounded(stream: InputStream, checkActive: () -> Unit): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        checkActive()
        val count = stream.read(buffer)
        if (count < 0) break
        require(count > 0) { "Empty SVG stream read" }
        require(result.size() + count <= SVG_MAX_BYTES) { "SVG input exceeds preview budget" }
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}

/** Validate untrusted XML before passing it to the static vector renderer.
 * No DTD/entity declarations, scripts, external resources or foreign content.
 * Local reusable shapes, paths, gradients, clipping and small embedded raster
 * images are permitted. A single static drop shadow per filter is accepted as
 * an approximate preview (AndroidSVG ignores filter effects); all other filter
 * trees remain external-viewer only. */
internal fun validateSvgBytes(bytes: ByteArray, checkActive: () -> Unit = {}) {
    require(bytes.size in 1..SVG_MAX_BYTES)
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(ByteArrayInputStream(bytes), null)
    val forbidden = setOf("script", "foreignObject", "pattern", "marker",
        "animate", "animateMotion", "animateTransform", "set", "discard")
    val ids = HashSet<String>()
    val ancestors = arrayOfNulls<String>(65)
    val refs = mutableMapOf<String, MutableSet<String>>()
    val usedTargets = HashSet<String>()
    val allTargets = HashSet<String>()
    val targetCounts = mutableMapOf<String, Int>()
    val idSizes = mutableMapOf<String, Int>()
    val containsUse = HashSet<String>()
    var root = false
    var nodes = 0
    var uses = 0
    var referenceCount = 0
    var images = 0
    var imagePixels = 0L
    var shadowFilterDepth = 0
    var shadowSeen = false
    val filterAttributes = setOf("id", "x", "y", "width", "height", "filterUnits", "primitiveUnits")
    val shadowAttributes = setOf("dx", "dy", "stdDeviation", "flood-color", "flood-opacity")
    fun reference(target: String) {
        require(target.startsWith("#") && target.length in 2..513)
        require(++referenceCount <= 1024)
        val id = target.substring(1)
        allTargets.add(id)
        targetCounts[id] = (targetCounts[id] ?: 0) + 1
        for (ancestor in ancestors) if (ancestor != null) refs.getOrPut(ancestor) { HashSet() }.add(id)
    }
    fun css(value: String) {
        require(value.length <= 65536 && !value.contains("@import", true))
        // Match every occurrence rather than silently accepting a malformed or
        // external url(). No external file resolver is installed.
        val starts = urlStart.findAll(value).count()
        val matches = localUrl.findAll(value).toList()
        require(starts == matches.size)
        matches.forEach { reference(it.groupValues[2].trim()) }
    }
    fun image(value: String) {
        require(++images <= 8)
        val data = requireNotNull(embeddedImage.matchEntire(value)).groupValues[1]
        val decoded = Base64.decode(data, Base64.DEFAULT)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(decoded, 0, decoded.size, options)
        require(options.outWidth > 0 && options.outHeight > 0)
        imagePixels += options.outWidth.toLong() * options.outHeight
        require(imagePixels <= PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
    }
    while (true) {
        checkActive()
        when (parser.nextToken()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.DOCDECL -> error("SVG document declarations are not allowed")
            XmlPullParser.PROCESSING_INSTRUCTION -> require(parser.text?.contains("xml-stylesheet", true) != true)
            XmlPullParser.ENTITY_REF -> require(parser.name in setOf("amp", "lt", "gt", "quot", "apos") ||
                parser.name?.startsWith("#") == true)
            XmlPullParser.START_TAG -> {
                require(++nodes <= 30000 && parser.depth in 1..64 && parser.attributeCount <= 128)
                val tag = parser.name
                if (!root) {
                    require(tag == "svg" && (parser.namespace.isNullOrEmpty() || parser.namespace == SVG_NS))
                    root = true
                }
                // Metadata in non-SVG namespaces is inert in AndroidSVG.
                val vector = parser.namespace.isNullOrEmpty() || parser.namespace == SVG_NS
                if (vector) require(tag !in forbidden)
                // AndroidSVG 1.4 cannot render filters. Accept only an inert,
                // single local drop-shadow definition; keep validating every
                // token, resource and budget, including the ignored subtree.
                if (shadowFilterDepth != 0) {
                    require(vector && tag == "feDropShadow" &&
                        parser.depth == shadowFilterDepth + 1 && !shadowSeen)
                    shadowSeen = true
                } else if (vector && tag == "filter") {
                    require(parser.depth > 1 && !parser.getAttributeValue(null, "id").isNullOrEmpty())
                    shadowFilterDepth = parser.depth
                    shadowSeen = false
                } else if (vector) require(tag != "feDropShadow")
                val id = parser.getAttributeValue(null, "id")
                if (id != null) require(id.length in 1..512 && ids.add(id))
                ancestors[parser.depth] = id
                for (ancestor in ancestors) if (ancestor != null) idSizes[ancestor] = (idSizes[ancestor] ?: 0) + 1
                if (vector && tag == "use") {
                    require(++uses <= 128)
                    for (ancestor in ancestors) if (ancestor != null) containsUse.add(ancestor)
                }
                for (i in 0 until parser.attributeCount) {
                    val name = parser.getAttributeName(i)
                    val value = parser.getAttributeValue(i).trim()
                    if (!vector) continue
                    if (shadowFilterDepth != 0) {
                        val allowed = if (tag == "filter") filterAttributes else shadowAttributes
                        require(parser.getAttributeNamespace(i).isNullOrEmpty() && name in allowed)
                    }
                    require(!name.startsWith("on", true))
                    if (name == "href") {
                        if (tag == "image") image(value) else {
                            reference(value)
                            if (tag == "use") usedTargets.add(value.substring(1))
                        }
                    } else if (name != "id" && name != "d" && name != "points") css(value)
                }
            }
            XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                if (shadowFilterDepth != 0) require(parser.text.isNullOrBlank())
                // Screen CSS text as well as presentation attributes.
                if (parser.text?.contains("url", true) == true ||
                    parser.text?.contains("@import", true) == true) css(parser.text)
            }
            XmlPullParser.END_TAG -> {
                if (parser.depth == shadowFilterDepth) {
                    require(shadowSeen)
                    shadowFilterDepth = 0
                }
                ancestors[parser.depth] = null
            }
        }
    }
    require(root && ids.containsAll(allTargets) && usedTargets.none { it in containsUse })
    require(targetCounts.entries.sumOf { (id, count) -> (idSizes[id] ?: 0).toLong() * count } + nodes <= 150000L)
    // Reject circular/missing local resources and deeply chained references.
    val active = HashSet<String>()
    // Cache remaining depth, not just visit completion: visiting a suffix
    // first must not let a longer ancestor chain bypass the depth bound.
    val remainingDepth = HashMap<String, Int>()
    fun visit(id: String, depth: Int): Int {
        require(depth <= 12 && id in ids && id !in active)
        remainingDepth[id]?.let { cached ->
            require(depth + cached <= 12)
            return cached
        }
        active.add(id)
        val height = refs[id]?.maxOfOrNull { visit(it, depth + 1) + 1 } ?: 0
        active.remove(id)
        require(depth + height <= 12)
        remainingDepth[id] = height
        return height
    }
    refs.keys.forEach { visit(it, 0) }
}

internal class SvgDocument(private val svg: SVG, val width: Int, val height: Int) {
    /** Use a fine logical grid for vector detail; metadata retains nominal size. */
    val logicalSize: Pair<Int, Int> get() = scaledSize(width, height, 8192, allowUpscale = true)

    fun render(targetWidth: Int, targetHeight: Int, region: PhotoDecodeRegion? = null): Bitmap {
        val outWidth = region?.width ?: targetWidth
        val outHeight = region?.height ?: targetHeight
        require(targetWidth > 0 && targetHeight > 0 && outWidth > 0 && outHeight > 0 &&
            outWidth.toLong() * outHeight <= PhotoDecodeGeometry.MAX_OUTPUT_PIXELS)
        val bitmap = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            if (region != null) canvas.translate(-region.left.toFloat(), -region.top.toFloat())
            canvas.scale(targetWidth.toFloat() / width, targetHeight.toFloat() / height)
            svg.renderToCanvas(canvas, RectF(0f, 0f, width.toFloat(), height.toFloat()))
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }
}

internal fun readSvg(resolver: ContentResolver, uri: Uri, checkActive: () -> Unit = {}): SvgDocument {
    val raw = requireNotNull(resolver.openInputStream(uri)).use { readBounded(it, checkActive) }
    val compressed = raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()
    val bytes = if (compressed) GZIPInputStream(ByteArrayInputStream(raw)).use { readBounded(it, checkActive) } else raw
    validateSvgBytes(bytes, checkActive)
    checkActive()
    // AndroidSVG 1.4 defaults entity expansion to enabled. Never enable it or
    // register an external file resolver anywhere in this offline application.
    SVG.setInternalEntitiesEnabled(false)
    val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes))
    val box = svg.documentViewBox
    val width = svg.documentWidth.takeIf { it.isFinite() && it > 0f } ?: box?.width()
    val height = svg.documentHeight.takeIf { it.isFinite() && it > 0f } ?: box?.height()
    require(width != null && height != null && width.isFinite() && height.isFinite() &&
        width in 0.001f..1_000_000f && height in 0.001f..1_000_000f)
    return SvgDocument(svg, width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1))
}

internal fun scaledSize(width: Int, height: Int, maxSide: Int, allowUpscale: Boolean = false): Pair<Int, Int> {
    require(width > 0 && height > 0 && maxSide in 1..8192)
    val scale = maxSide.toDouble() / maxOf(width, height)
    val ratio = if (allowUpscale) scale else minOf(1.0, scale)
    return (width * ratio).roundToInt().coerceAtLeast(1) to (height * ratio).roundToInt().coerceAtLeast(1)
}

/** Same still-image fallback for covers, thumbnails, comparison and scanning.
 * Never reinterpret a video as an image. Android remains the raster decoder. */
internal fun decodeStillPreview(resolver: ContentResolver, uri: Uri, name: String?, maxSide: Int,
                                dimensions: (Int, Int) -> Unit = { _, _ -> },
                                checkActive: () -> Unit = {}): Bitmap {
    require(maxSide in 1..2048)
    fun vector(): Bitmap = try {
        val doc = readSvg(resolver, uri, checkActive)
        dimensions(doc.width, doc.height)
        val (w, h) = scaledSize(doc.width, doc.height, maxSide, allowUpscale = true)
        doc.render(w, h)
    } catch (failure: StackOverflowError) {
        throw java.io.IOException("SVG exceeded renderer stack budget", failure)
    } catch (failure: OutOfMemoryError) {
        throw java.io.IOException("SVG exceeded renderer memory budget", failure)
    }
    if (isSvgName(name)) return vector()
    try {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val w = info.size.width; val h = info.size.height
            dimensions(w, h)
            val (tw, th) = scaledSize(w, h, maxSide)
            decoder.setTargetSize(tw, th)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
    } catch (failure: Exception) {
        if (failure is kotlinx.coroutines.CancellationException || failure is SecurityException ||
            !isSvgMedia(resolver, uri, name)) throw failure
        return vector()
    }
}

/** A scaled representative frame, never a full-size video bitmap. */
internal fun decodeVideoPreview(context: Context, uri: Uri, maxSide: Int): Bitmap? {
    require(maxSide in 1..2048)
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val frame = retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
            ?: return null
        if (frame.width !in 1..maxSide || frame.height !in 1..maxSide) {
            frame.recycle()
            return null
        }
        return frame
    } finally { retriever.release() }
}
