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

    /** Validate the exact document before opening the selected SAF output stream. */
    fun encodeForBackup(): ByteArray {
        require(pairs.size <= MAX_ENTRIES && exclusions.size <= MAX_ENTRIES && aliases.size <= MAX_ENTRIES)
        pairs.forEach {
            require(validPath(it.leftPath) && validPath(it.rightPath))
            require(validName(it.name))
        }
        exclusions.forEach { require(validPath(it.path)) }
        aliases.forEach { require(validPath(it.pathKey) && validName(it.name) &&
            it.name.isNotBlank() && it.name == it.name.trim()) }
        val text = encode()
        val decoded = decode(text)
        require(decoded.pairs.map(::pairConfigurationKey) == pairs.map(::pairConfigurationKey) &&
            decoded.exclusions.map { FolderRules.directoryKey(it.path) to it.excluded } ==
                exclusions.map { FolderRules.directoryKey(it.path) to it.excluded } &&
            decoded.aliases == aliases && decoded.appearance == appearance) {
            "Configuration would change during backup round trip"
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    companion object {
        const val MAX_BYTES = 1_048_576
        const val MAX_PATH_LENGTH = 1024
        const val MAX_NAME_LENGTH = 200
        private const val MAX_ENTRIES = 5000

        fun validPath(raw: String): Boolean = raw.length <= MAX_PATH_LENGTH &&
            Charsets.UTF_8.newEncoder().canEncode(raw) &&
            FolderRules.normalize(raw)?.let { it.length <= MAX_PATH_LENGTH } == true

        fun validName(raw: String?): Boolean = raw == null ||
            (raw.length <= MAX_NAME_LENGTH && Charsets.UTF_8.newEncoder().canEncode(raw))

        fun validAliasDraft(raw: String?): Boolean = validName(raw?.trim())
        private const val MAX_JSON_DEPTH = 16

        // JSONObject is recursive and accepts lenient extensions. Validate
        // iteratively before constructing its object graph from an untrusted
        // SAF document; a byte cap alone does not cap nesting/stack depth.
        private fun validateJson(text: String) {
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a configuration object" }
                // Track decoded member names separately for each object.
                // JSONObject otherwise silently overwrites duplicate keys.
                val containers = mutableListOf<MutableSet<String>?>()
                while (true) when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        require(containers.size < MAX_JSON_DEPTH)
                        containers.add(mutableSetOf())
                        reader.beginObject()
                    }
                    JsonToken.BEGIN_ARRAY -> {
                        require(containers.size < MAX_JSON_DEPTH)
                        containers.add(null)
                        reader.beginArray()
                    }
                    JsonToken.END_OBJECT -> { reader.endObject(); containers.removeAt(containers.lastIndex) }
                    JsonToken.END_ARRAY -> { reader.endArray(); containers.removeAt(containers.lastIndex) }
                    JsonToken.NAME -> {
                        require(requireNotNull(containers.last()).add(reader.nextName())) { "Duplicate configuration key" }
                    }
                    JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> reader.nextNull()
                    JsonToken.END_DOCUMENT -> { require(containers.isEmpty()); return }
                }
            }
        }

        fun decode(text: String): OrganizerConfig {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Configuration is too large" }
            validateJson(text)
            val root = JSONObject(text)
            // Android JSONObject getters may coerce strings, numbers or booleans.
            // Import only the actual schema types emitted by encode().
            fun JSONObject.string(key: String): String =
                requireNotNull(get(key) as? String) { "Invalid configuration string: $key" }
            fun JSONObject.boolean(key: String): Boolean =
                requireNotNull(get(key) as? Boolean) { "Invalid configuration boolean: $key" }
            require(root.string("format") == "SwipePhotoCleaner-config" && root.get("version") == 1) {
                "Unsupported configuration format"
            }
            val appearance = root.string("appearance")
            require(appearance in listOf("SYSTEM", "LIGHT", "DARK")) { "Invalid appearance" }
            fun path(raw: String): String {
                require(validPath(raw)) { "Invalid or oversized folder path" }
                return requireNotNull(FolderRules.normalize(raw))
            }
            fun rows(name: String): List<JSONObject> {
                val array = root.getJSONArray(name)
                require(array.length() <= MAX_ENTRIES) { "Too many configuration entries" }
                return (0 until array.length()).map { array.getJSONObject(it) }
            }
            val pairs = rows("pairs").map { row ->
                val left = path(row.string("left")); val right = path(row.string("right"))
                val single = FolderRules.sameDirectory(left, right)
                val showLeft = row.boolean("showLeft")
                val showRight = row.boolean("showRight")
                require(!single || showLeft == showRight) { "Single destination source options must agree" }
                val rawName = if (row.isNull("name")) null else row.string("name")
                require(validName(rawName)) { "Invalid or oversized setup name" }
                val name = rawName?.takeIf { it.isNotBlank() }
                FolderPair(leftPath = left, rightPath = if (single) left else right,
                    showLeftSource = showLeft, showRightSource = showRight, name = name)
            }
            val exclusions = rows("exclusions").map { ExcludedFolder(path(it.string("path")), it.boolean("excluded")) }
            require(exclusions.distinctBy { FolderRules.directoryKey(it.path) }.size == exclusions.size) { "Duplicate folder rule" }
            val aliases = rows("aliases").map {
                val name = it.string("name").trim()
                require(name.isNotBlank() && validName(name))
                DestinationAlias(FolderRules.directoryKey(path(it.string("path"))), name)
            }
            require(aliases.distinctBy { it.pathKey }.size == aliases.size) { "Duplicate folder alias" }
            return OrganizerConfig(pairs, exclusions, aliases, appearance)
        }
    }
}

internal data class PairConfigurationKey(val destinations: Pair<String, String>, val showLeft: Boolean,
    val showRight: Boolean, val name: String?)

internal fun pairDestinations(pair: FolderPair): Pair<String, String> =
    FolderRules.directoryKey(pair.leftPath) to FolderRules.directoryKey(pair.rightPath)

internal fun pairConfigurationKey(pair: FolderPair) = PairConfigurationKey(pairDestinations(pair),
    pair.showLeftSource, pair.showRightSource, pair.name?.takeIf { it.isNotBlank() })

data class ConfigImportResult(val pairs: Int, val exclusions: Int, val aliases: Int,
    val duplicatePairs: Int = 0, val conflictingPairs: Int = 0,
    val conflictingRules: Int = 0, val conflictingAliases: Int = 0)
