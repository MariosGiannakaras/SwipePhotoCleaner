package com.marios.swipephotocleaner.data

import android.util.Xml
import com.marios.swipephotocleaner.core.CaptureEvidence
import com.marios.swipephotocleaner.core.parseXmpDateHint
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream

/** Bounded, namespace-aware read of date claims only. No DTD, external
 * entities, location, edit history or arbitrary metadata is retained.
 * Null distinguishes a present but unsupported/incomplete XMP document. */
internal fun readXmpDateHints(bytes: ByteArray): List<CaptureEvidence>? {
    if (bytes.size > 64 * 1024) return null
    if (bytes.isEmpty()) return emptyList()
    fun source(namespace: String?, name: String?): Boolean? = when {
        namespace == "http://ns.adobe.com/exif/1.0/" && name == "DateTimeOriginal" -> true
        namespace == "http://ns.adobe.com/photoshop/1.0/" && name == "DateCreated" -> false
        namespace == "http://ns.adobe.com/xap/1.0/" && name == "CreateDate" -> false
        else -> null
    }
    return try {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        val hints = LinkedHashSet<CaptureEvidence>()
        fun add(value: String?, original: Boolean) {
            val hint = parseXmpDateHint(value, original)
            // An explicit but unparseable original claim is missing evidence,
            // not absence of a claim. Do not silently authorize EXIF refresh.
            // Non-original creation/edit hints are never a repair authority.
            require(!original || hint != null)
            if (hint != null) hints += hint
            require(hints.size <= 8)
        }
        ByteArrayInputStream(bytes).use { input ->
            parser.setInput(input, null)
            var events = 0
            var depth = -1
            var original = false
            val text = StringBuilder()
            while (true) {
                val event = parser.nextToken()
                require(++events <= 2048 && parser.depth <= 32)
                when (event) {
                    XmlPullParser.DOCDECL, XmlPullParser.ENTITY_REF -> return null
                    XmlPullParser.START_TAG -> {
                        if (depth >= 0) return null // date values must be simple leaves
                        for (i in 0 until parser.attributeCount) {
                            source(parser.getAttributeNamespace(i), parser.getAttributeName(i))
                                ?.let { add(parser.getAttributeValue(i), it) }
                        }
                        source(parser.namespace, parser.name)?.let {
                            depth = parser.depth; original = it; text.clear()
                        }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (depth >= 0) {
                        val value = parser.text.orEmpty()
                        require(value.length <= 64 - text.length)
                        text.append(value)
                    }
                    XmlPullParser.END_TAG -> if (parser.depth == depth) {
                        add(text.toString(), original); depth = -1; text.clear()
                    }
                    XmlPullParser.END_DOCUMENT -> break
                }
            }
        }
        hints.toList()
    } catch (_: Exception) { null }
}
