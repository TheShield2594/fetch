package com.fetch.tv.core.sync

import com.fetch.tv.core.streams.ranking.StreamRankingRules
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The one schema of the settings a profile syncs (#1049), generated from the TV app's own code:
 *
 * - every key of every synced DataStore feature ([profileSettingsSyncedFeatures]), with the type the
 *   store declares it as, minus the keys that stay on the device (listed apart, as `keptOnDevice`);
 * - the stream ranking rules document (`player_settings.stream_ranking_rules`): every field, its
 *   type, the values an enum may hold, and the defaults, read from [StreamRankingRules]'s serializer.
 *
 * It is written to `web/packages/shared/src/tv-sync-schema.ts`, as JSON in a TypeScript module (the
 * website's package is ESM run by Node, which can't import a bare JSON file from it without import
 * attributes). The website reads it and its tests fail on drift; the phone page and the desktop check themselves against it too. This
 * test fails when the checked-in file is out of date. To regenerate it:
 *
 * ```
 * UPDATE_SYNC_SCHEMA=1 ./gradlew :app:testDebugUnitTest --tests '*SyncedSettingsSchemaTest*'
 * ```
 */
class SyncedSettingsSchemaTest {

    @Test
    fun `the checked-in schema of synced settings matches the TV app`() {
        val generated = SCHEMA_PREFIX + prettyJson.encodeToString(JsonElement.serializer(), schema()) + SCHEMA_SUFFIX
        val file = File(repoRoot(), SCHEMA_PATH)
        val current = file.takeIf { it.exists() }?.readText()
        if (current == generated) return
        if (System.getenv("UPDATE_SYNC_SCHEMA") == "1") {
            file.parentFile.mkdirs()
            file.writeText(generated)
            return
        }
        fail(
            "$SCHEMA_PATH is out of date with the TV app's synced settings. Regenerate it with\n" +
                "  UPDATE_SYNC_SCHEMA=1 ./gradlew :app:testDebugUnitTest --tests '*SyncedSettingsSchemaTest*'\n" +
                "then run the website's tests (pnpm --filter @fetch/shared test), which check it against tv-settings.ts."
        )
    }

    // The same defaults as Kotlin constants, for the desktop (#1441): its settings start from them.
    @Test
    fun `the checked-in Kotlin defaults match the schema`() {
        val generated = kotlinDefaults(schema())
        val file = File(repoRoot(), DEFAULTS_PATH)
        val current = file.takeIf { it.exists() }?.readText()
        if (current == generated) return
        if (System.getenv("UPDATE_SYNC_SCHEMA") == "1") {
            file.parentFile.mkdirs()
            file.writeText(generated)
            return
        }
        fail(
            "$DEFAULTS_PATH is out of date with the TV app's synced settings. Regenerate it with\n" +
                "  UPDATE_SYNC_SCHEMA=1 ./gradlew :app:testDebugUnitTest --tests '*SyncedSettingsSchemaTest*'"
        )
    }

    @Test
    fun `every synced feature has a store whose keys the schema can read`() {
        val sources = featureSources()
        val missing = profileSettingsSyncedFeatures.filter { it !in sources }
        assertTrue("No DataStore source declares FEATURE for: $missing", missing.isEmpty())
    }

    @Test
    fun `the phone page's ranking form only uses fields the rules have`() {
        val page = File(repoRoot(), "app/src/main/java/com/fetch/tv/core/server/PhoneHubWebPage.kt").readText()
        val ranking = page.substringAfter("fun ranking(): String").substringBefore("fun titles(): String")
        val ids = Regex("""(?:field|checkRow|choiceGroup)\("([A-Za-z0-9]+)"""").findAll(ranking).map { it.groupValues[1] }.toSet() +
            Regex("""(?:BOOLEANS|NUMBERS) = \[([^\]]*)]""").findAll(ranking)
                .flatMap { Regex("'([A-Za-z0-9]+)'").findAll(it.groupValues[1]).map { m -> m.groupValues[1] } }
                .toSet()
        val fields = (0 until rankingDescriptor.elementsCount).map(rankingDescriptor::getElementName).toSet()
        assertTrue("The phone page found no ranking fields", ids.isNotEmpty())
        val unknown = ids - fields
        assertTrue("The phone page edits ranking fields StreamRankingRules doesn't have: $unknown", unknown.isEmpty())
    }

    // ─── Generation ───

    private fun schema(): JsonObject = buildJsonObject {
        val sources = featureSources()
        put("features", JsonObject(profileSettingsSyncedFeatures.sorted().associateWith { feature ->
            val scan = sources[feature]?.let(::scanKeys) ?: ScannedKeys(emptyMap(), dynamic = true)
            buildJsonObject {
                put("dynamicKeys", scan.dynamic)
                // Keys the TV knows but keeps on the device: other clients may carry them in the
                // blob (the desktop shares some with the website), and the TV leaves them alone.
                put("keptOnDevice", JsonArray(profileSettingsKeysKeptOnDevice[feature].orEmpty().sorted().map(::JsonPrimitive)))
                val keys = scan.keys
                    .filterKeys { !shouldExcludePreferenceFromProfileSettingsSync(feature, it) }
                    .toSortedMap()
                put("keys", JsonObject(keys.mapValues { JsonPrimitive(it.value) }))
                // What the TV reads a key as while it holds no value, where that is one fixed value
                // (#1441). A key missing here has none: its default is worked out at run time
                // (device locale, other keys) or is "no value".
                val defaults = sources[feature]?.let { scanDefaults(it, keys) }.orEmpty()
                put("defaults", JsonObject(defaults.toSortedMap()))
            }
        }))
        put("rankingRules", buildJsonObject {
            put("fields", JsonObject((0 until rankingDescriptor.elementsCount).associate { index ->
                rankingDescriptor.getElementName(index) to fieldSchema(rankingDescriptor.getElementDescriptor(index))
            }))
            put("defaults", defaultsJson.encodeToJsonElement(StreamRankingRules.serializer(), StreamRankingRules()))
        })
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun fieldSchema(descriptor: SerialDescriptor): JsonObject = buildJsonObject {
        when (val kind = descriptor.kind) {
            SerialKind.ENUM -> {
                put("type", "enum")
                put("values", JsonArray((0 until descriptor.elementsCount).map { JsonPrimitive(descriptor.getElementName(it)) }))
            }
            StructureKind.LIST -> {
                put("type", "list")
                put("items", fieldSchema(descriptor.getElementDescriptor(0)))
            }
            is PrimitiveKind -> put("type", when (kind) {
                PrimitiveKind.BOOLEAN -> "boolean"
                PrimitiveKind.INT, PrimitiveKind.LONG, PrimitiveKind.SHORT, PrimitiveKind.BYTE -> "int"
                PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT -> "number"
                else -> "string"
            })
            else -> error("Unexpected ranking field kind $kind in ${descriptor.serialName}")
        }
        if (descriptor.isNullable) put("nullable", true)
    }

    /** [schema]'s defaults as `TvSyncDefaults`: one object per feature, one constant per key. */
    private fun kotlinDefaults(schema: JsonObject): String = buildString {
        appendLine("// Generated by app/src/test/java/com/fetch/tv/core/sync/SyncedSettingsSchemaTest.kt (#1441) from")
        appendLine("// web/packages/shared/src/tv-sync-schema.ts. Do not edit by hand; regenerate with")
        appendLine("//   UPDATE_SYNC_SCHEMA=1 ./gradlew :app:testDebugUnitTest --tests '*SyncedSettingsSchemaTest*'")
        appendLine("package com.fetch.tv.core.sync")
        appendLine()
        appendLine("/**")
        appendLine(" * What the TV reads each synced setting as while no value is stored, for the keys with one")
        appendLine(" * fixed default: one object per synced feature, one constant per key. Other clients start")
        appendLine(" * their settings from these, so an untouched setting means the same everywhere.")
        appendLine(" */")
        appendLine("object TvSyncDefaults {")
        val features = schema["features"] as JsonObject
        features.entries.filter { (it.value as JsonObject)["defaults"].let { d -> d is JsonObject && d.isNotEmpty() } }
            .forEachIndexed { index, (feature, body) ->
                body as JsonObject
                val types = body["keys"] as JsonObject
                if (index > 0) appendLine()
                appendLine("    /** `$feature` */")
                appendLine("    object ${pascal(feature)} {")
                (body["defaults"] as JsonObject).forEach { (key, value) ->
                    val type = (types[key] as JsonPrimitive).content
                    appendLine("        ${kotlinConstant(key, type, value)}")
                }
                appendLine("    }")
            }
        appendLine("}")
    }

    private fun pascal(snake: String): String = snake.split('_').joinToString("") { part -> part.replaceFirstChar { it.uppercase() } }

    private fun kotlinConstant(key: String, type: String, value: JsonElement): String {
        val name = key.uppercase()
        val primitive = value as? JsonPrimitive
        return when (type) {
            "boolean" -> "const val $name: Boolean = ${primitive!!.content}"
            "int" -> "const val $name: Int = ${primitive!!.content.toLong()}"
            "long" -> "const val $name: Long = ${primitive!!.content.toLong()}L"
            "float" -> "const val $name: Float = ${primitive!!.content.toDouble().toFloat()}f"
            "double" -> "const val $name: Double = ${primitive!!.content.toDouble()}"
            "string" -> "const val $name: String = \"${primitive!!.content.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")}\""
            "string_set" -> {
                val items = (value as JsonArray).map { (it as JsonPrimitive).content }
                if (items.isEmpty()) "val $name: Set<String> = emptySet()"
                else "val $name: Set<String> = setOf(${items.joinToString { "\"$it\"" }})"
            }
            else -> error("Unknown type $type for $key")
        }
    }

    private data class ScannedKeys(val keys: Map<String, String>, val dynamic: Boolean)

    /** The source file of each DataStore feature: the one that declares `const val FEATURE = "<name>"`. */
    private fun featureSources(): Map<String, File> {
        val declaration = Regex("""const val FEATURE(?:_NAME)? = "([a-z_]+)"""")
        return File(repoRoot(), "app/src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .mapNotNull { file -> declaration.find(file.readText())?.let { it.groupValues[1] to file } }
            .toMap()
    }

    /**
     * Every `xxxPreferencesKey(...)` a store declares, with its type. A key named by a literal or
     * by a `const val` in the same file is listed; one built at run time (an id in the name) makes
     * the feature's keys dynamic, so readers accept keys the list doesn't name.
     */
    private fun scanKeys(file: File): ScannedKeys {
        val text = file.readText()
        val constants = Regex("""const val ([A-Z][A-Z0-9_]*) = "([^"$]*)"""").findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
        val keys = sortedMapOf<String, String>()
        var dynamic = false
        Regex("""\b(boolean|string|int|long|float|double|stringSet)PreferencesKey\(\s*([^)]*)\)""").findAll(text).forEach { match ->
            val type = TYPES.getValue(match.groupValues[1])
            val argument = match.groupValues[2].trim()
            val name = when {
                Regex("^\"[^\"$]*\"$").matches(argument) -> argument.trim('"')
                argument in constants -> constants.getValue(argument)
                else -> null
            }
            if (name == null) {
                dynamic = true
                return@forEach
            }
            val previous = keys.put(name, type)
            check(previous == null || previous == type) { "${file.name} declares $name as both $previous and $type" }
        }
        return ScannedKeys(keys, dynamic)
    }

    /**
     * The fixed default of each key [file] reads as `prefs[key] ?: <value>` or
     * `prefs.readOrNull(key) ?: <value>`, where the value is a literal, an empty set, a constant
     * (`DEFAULT_X`, `PlayerSettings.DEFAULT_X`) or an enum entry's `.name`. A key read with two
     * different fallbacks, or with one this can't resolve, gets none: better no default than a
     * wrong one. [SyncedSettingsDefaultsTest] checks the player's against the store itself.
     */
    private fun scanDefaults(file: File, keys: Map<String, String>): Map<String, JsonElement> {
        val text = file.readText()
        val constants = Regex("""const val ([A-Z][A-Z0-9_]*) = "([^"$]*)"""").findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
        val variables = Regex("""val (\w+)\s*=\s*\w+PreferencesKey\(\s*([^)]*)\)""").findAll(text)
            .mapNotNull { match ->
                val argument = match.groupValues[2].trim()
                val name = when {
                    Regex("^\"[^\"$]*\"$").matches(argument) -> argument.trim('"')
                    argument in constants -> constants.getValue(argument)
                    else -> null
                }
                name?.let { match.groupValues[1] to it }
            }
            .toMap()
        val found = mutableMapOf<String, MutableSet<JsonElement?>>()
        variables.forEach { (variable, key) ->
            val type = keys[key] ?: return@forEach
            val reads = Regex("""(?:\[\s*$variable\s*]|\.readOrNull\(\s*$variable\s*\))\s*\?:\s*([A-Za-z0-9_."\-]+(?:\(\))?)""")
            reads.findAll(text).forEach { read ->
                found.getOrPut(key) { mutableSetOf() } += resolveDefault(read.groupValues[1], type, text)
            }
        }
        return found.mapNotNull { (key, values) ->
            values.singleOrNull()?.let { key to it }
        }.toMap()
    }

    /** A fallback expression as the JSON value the blob would hold, or null when it isn't a fixed one. */
    private fun resolveDefault(expression: String, type: String, text: String): JsonElement? {
        val literal = when {
            expression == "emptySet()" -> return if (type == "string_set") JsonArray(emptyList()) else null
            Regex("^\"[^\"$]*\"$").matches(expression) -> expression
            expression == "true" || expression == "false" -> expression
            Regex("^-?[0-9][0-9_]*(\\.[0-9]+)?[LfF]?$").matches(expression) -> expression
            expression.endsWith(".name") -> return expression.removeSuffix(".name").substringAfterLast('.')
                .takeIf { type == "string" && Regex("^[A-Z][A-Z0-9_]*$").matches(it) }
                ?.let(::JsonPrimitive)
            Regex("^([A-Z][A-Za-z0-9]*\\.)?[A-Z][A-Z0-9_]*$").matches(expression) ->
                constantValue(expression.substringAfterLast('.'), text) ?: return null
            else -> return null
        }
        val plain = literal.replace("_", "").removeSuffix("L").removeSuffix("f").removeSuffix("F")
        return when (type) {
            "boolean" -> plain.toBooleanStrictOrNull()?.let(::JsonPrimitive)
            "int", "long" -> plain.toLongOrNull()?.let(::JsonPrimitive)
            "float", "double" -> plain.toDoubleOrNull()?.let(::JsonPrimitive)
            "string" -> literal.takeIf { it.startsWith('"') }?.trim('"')?.let(::JsonPrimitive)
            else -> null
        }
    }

    /** A `const val` (or plain `val`) literal, from [text] first, else from the TV's and shared code. */
    private fun constantValue(name: String, text: String): String? {
        val declaration = Regex("""(?:const )?val $name(?:: \w+)? = ("[^"$]*"|true|false|-?[0-9][0-9_]*(?:\.[0-9]+)?[LfF]?)\s*$""", RegexOption.MULTILINE)
        declaration.find(text)?.let { return it.groupValues[1] }
        // Elsewhere only when every declaration of that name agrees, so a namesake can't stand in.
        return codeFiles().flatMap { file -> declaration.findAll(file.readText()).map { it.groupValues[1] }.toList() }
            .distinct().singleOrNull()
    }

    private fun codeFiles(): List<File> = cachedCodeFiles ?: listOf("app/src/main/java", "shared/src/commonMain/kotlin", "shared/src/jvmMain/kotlin")
        .flatMap { File(repoRoot(), it).walkTopDown().filter { f -> f.isFile && f.extension == "kt" }.toList() }
        .also { cachedCodeFiles = it }

    private var cachedCodeFiles: List<File>? = null

    private companion object {
        const val SCHEMA_PATH = "web/packages/shared/src/tv-sync-schema.ts"
        const val DEFAULTS_PATH = "shared/src/commonMain/kotlin/com/fetch/tv/core/sync/TvSyncDefaults.kt"

        /** Everything between these two is plain JSON, which the desktop's tests read back. */
        const val SCHEMA_PREFIX = """// Generated by app/src/test/java/com/fetch/tv/core/sync/SyncedSettingsSchemaTest.kt (#1049): the
// settings a TV profile syncs, read from the TV app's own code. Do not edit by hand; regenerate with
//   UPDATE_SYNC_SCHEMA=1 ./gradlew :app:testDebugUnitTest --tests '*SyncedSettingsSchemaTest*'

/** A DataStore key's type, as the settings blob names it. */
export type TvSyncKeyType = "string" | "boolean" | "int" | "long" | "float" | "double" | "string_set";

/** A ranking rules field: its JSON type, the values an enum may hold, and a list's item type. */
export type TvSyncRankingField = {
  type: "enum" | "list" | "boolean" | "int" | "number" | "string";
  values?: string[];
  items?: TvSyncRankingField;
  nullable?: boolean;
};

export type TvSyncSchema = {
  /**
   * Each synced feature's keys. `dynamicKeys`: the store also writes keys built at run time.
   * `keptOnDevice`: keys the TV keeps out of the blob and ignores in one (hardware, credentials,
   * retired keys); another client may still carry them, for its own use.
   */
  features: Record<
    string,
    {
      dynamicKeys: boolean;
      keptOnDevice: string[];
      keys: Record<string, TvSyncKeyType>;
      /**
       * What the TV reads a key as while no value is stored, for keys with one fixed default.
       * A key missing here has none: it is worked out at run time (device locale, other keys)
       * or is "no value". Every client starts from these (#1441).
       */
      defaults: Record<string, unknown>;
    }
  >;
  rankingRules: { fields: Record<string, TvSyncRankingField>; defaults: Record<string, unknown> };
};

export const TV_SYNC_SCHEMA: TvSyncSchema = """
        const val SCHEMA_SUFFIX = ";\n"

        /** DataStore key types, by the names the settings blob gives them. */
        val TYPES = mapOf(
            "boolean" to "boolean",
            "string" to "string",
            "int" to "int",
            "long" to "long",
            "float" to "float",
            "double" to "double",
            "stringSet" to "string_set"
        )

        val rankingDescriptor: SerialDescriptor = StreamRankingRules.serializer().descriptor

        @OptIn(ExperimentalSerializationApi::class)
        val defaultsJson = Json { encodeDefaults = true; explicitNulls = true }

        @OptIn(ExperimentalSerializationApi::class)
        val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "  " }

        /** The repository root: Gradle runs a module's tests from the module's own directory. */
        fun repoRoot(): File {
            var dir: File? = File("").absoluteFile
            while (dir != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
            return dir ?: error("No settings.gradle.kts above ${File("").absolutePath}")
        }
    }
}
