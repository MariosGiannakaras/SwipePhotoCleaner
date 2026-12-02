package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.FolderRules
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** Configuration only: never media URIs, queue/receipt state, IDs or credentials. */
data class OrganizerConfig(
    val pairs: List<FolderPair>, val exclusions: List<ExcludedFolder>,
    val aliases: List<DestinationAlias>, val appearance: String
) {
    fun encode(): String = JSONObject().apply {
        put("format", "SwipePhotoCleaner-config")
        put("version", 1)
        put("appearance", appearance)
        put("pairs", JSONArray().apply { pairs.forEach { pair ->
            put(JSONObject().apply {
                put("left", pair.leftPath); put("right", pair.rightPath)
                put("showLeft", pair.showLeftSource); put("showRight", pair.showRightSource)
                put("name", pair.name ?: JSONObject.NULL)
            })
        } })
        put("exclusions", JSONArray().apply { exclusions.forEach { rule ->
            put(JSONObject().put("path", rule.path).put("excluded", rule.excluded))
        } })
        put("aliases", JSONArray().apply { aliases.forEach { alias ->
            put(JSONObject().put("path", alias.pathKey).put("name", alias.name))
        } })
    }.toString(2)

    companion object {
        const val MAX_BYTES = 1_048_576
        private const val MAX_JSON_DEPTH = 16

        // JSONObject is recursive and accepts lenient extensions. Validate
        // iteratively before constructing its object graph from an untrusted
        // SAF document; a byte cap alone does not cap nesting/stack depth.
        private fun validateJson(text: String) {
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a configuration object" }
                var depth = 0
                while (true) when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> { require(++depth <= MAX_JSON_DEPTH); reader.beginObject() }
                    JsonToken.BEGIN_ARRAY -> { require(++depth <= MAX_JSON_DEPTH); reader.beginArray() }
                    JsonToken.END_OBJECT -> { reader.endObject(); depth-- }
                    JsonToken.END_ARRAY -> { reader.endArray(); depth-- }
                    JsonToken.NAME -> reader.nextName()
                    JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> reader.nextNull()
                    JsonToken.END_DOCUMENT -> { require(depth == 0); return }
                }
            }
        }

        fun decode(text: String): OrganizerConfig {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Configuration is too large" }
            validateJson(text)
            val root = JSONObject(text)
            require(root.getString("format") == "SwipePhotoCleaner-config" && root.getInt("version") == 1) {
                "Unsupported configuration format"
            }
            val appearance = root.getString("appearance")
            require(appearance in listOf("SYSTEM", "LIGHT", "DARK")) { "Invalid appearance" }
            fun path(raw: String): String {
                require(raw.length <= 1024)
                return requireNotNull(FolderRules.normalize(raw)) { "Invalid folder path" }
            }
            fun rows(name: String): List<JSONObject> {
                val array = root.getJSONArray(name)
                require(array.length() <= 5000) { "Too many configuration entries" }
                return (0 until array.length()).map { array.getJSONObject(it) }
            }
            val pairs = rows("pairs").map { row ->
                val left = path(row.getString("left")); val right = path(row.getString("right"))
                val single = FolderRules.sameDirectory(left, right)
                val showLeft = row.getBoolean("showLeft")
                val showRight = row.getBoolean("showRight")
                require(!single || showLeft == showRight) { "Single destination source options must agree" }
                val name = if (row.isNull("name")) null else row.getString("name").takeIf { it.isNotBlank() }
                require((name?.length ?: 0) <= 200)
                FolderPair(leftPath = left, rightPath = if (single) left else right,
                    showLeftSource = showLeft, showRightSource = showRight, name = name)
            }
            val exclusions = rows("exclusions").map { ExcludedFolder(path(it.getString("path")), it.getBoolean("excluded")) }
            require(exclusions.distinctBy { FolderRules.directoryKey(it.path) }.size == exclusions.size) { "Duplicate folder rule" }
            val aliases = rows("aliases").map {
                val name = it.getString("name").trim()
                require(name.isNotBlank() && name.length <= 200)
                DestinationAlias(FolderRules.directoryKey(path(it.getString("path"))), name)
            }
            require(aliases.distinctBy { it.pathKey }.size == aliases.size) { "Duplicate folder alias" }
            return OrganizerConfig(pairs, exclusions, aliases, appearance)
        }
    }
}

data class ConfigImportResult(val pairs: Int, val exclusions: Int, val aliases: Int)
