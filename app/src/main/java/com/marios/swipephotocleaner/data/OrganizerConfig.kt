package com.marios.swipephotocleaner.data

import com.marios.swipephotocleaner.core.FolderRules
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
        fun decode(text: String): OrganizerConfig {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Configuration is too large" }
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
                require(!FolderRules.sameDirectory(left, right)) { "Pair destinations must differ" }
                val name = if (row.isNull("name")) null else row.getString("name").takeIf { it.isNotBlank() }
                require((name?.length ?: 0) <= 200)
                FolderPair(leftPath = left, rightPath = right, showLeftSource = row.getBoolean("showLeft"),
                    showRightSource = row.getBoolean("showRight"), name = name)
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
