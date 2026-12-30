package app.er605manager.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

fun JsonObject.text(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeUnless { it == "--" }.orEmpty()

fun JsonObject.on(key: String): Boolean = text(key) in setOf("on", "1", "true")

fun JsonObject.objects(key: String): List<JsonObject> = this[key].asObjects()

fun JsonObject.texts(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

/** A list, or the single value the router sends in place of a list of one. */
fun JsonObject.list(key: String): List<String> = texts(key).ifEmpty { listOf(text(key)).filter { it.isNotEmpty() } }

/** Forms send one choice as text and several as a list. */
fun oneOrMany(values: List<String>): JsonElement =
    values.singleOrNull()?.let(::JsonPrimitive) ?: JsonArray(values.map(::JsonPrimitive))

/** The router sends `{}` in place of an empty list. */
fun JsonElement?.asObjects(): List<JsonObject> = when (this) {
    is JsonArray -> filterIsInstance<JsonObject>()
    is JsonObject -> if (isEmpty()) emptyList() else listOf(this)
    else -> emptyList()
}

fun JsonElement?.asObject(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())

fun JsonObject.with(vararg changes: Pair<String, String?>): JsonObject =
    JsonObject(this + changes.mapNotNull { (k, v) -> v?.let { k to JsonPrimitive(it) } }) -
        changes.filter { it.second == null }.map { it.first }.toSet()

operator fun JsonObject.minus(keys: Set<String>): JsonObject = JsonObject(filterKeys { it !in keys })
