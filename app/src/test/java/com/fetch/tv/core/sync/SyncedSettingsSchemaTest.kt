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
                put("keys", JsonObject(scan.keys
                    .filterKeys { !shouldExcludePreferenceFromProfileSettingsSync(feature, it) }
                    .toSortedMap()
                    .mapValues { JsonPrimitive(it.value) }))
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

    private companion object {
        const val SCHEMA_PATH = "web/packages/shared/src/tv-sync-schema.ts"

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
  features: Record<string, { dynamicKeys: boolean; keptOnDevice: string[]; keys: Record<string, TvSyncKeyType> }>;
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
