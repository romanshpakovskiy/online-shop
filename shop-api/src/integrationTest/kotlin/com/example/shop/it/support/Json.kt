package com.example.shop.it.support

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/** Единый JSON-маппер интеграционных тестов — та же библиотека, что у сервисов. */
internal val JSON: JsonMapper = JsonMapper.builder().build()

/** Тело JSON-запроса из пар ключ-значение. */
internal fun jsonBody(vararg fields: Pair<String, Any?>): String = JSON.writeValueAsString(linkedMapOf(*fields))

/** Элементы JSON-массива как список узлов. */
internal fun JsonNode.arrayItems(): List<JsonNode> = values().toList()

/** Текстовое поле JSON-объекта или null, если поле отсутствует. */
internal fun JsonNode.textOrNull(field: String): String? = get(field)?.takeIf { !it.isNull }?.asString()

/** Целое поле JSON-объекта или null, если поле отсутствует. */
internal fun JsonNode.longOrNull(field: String): Long? = get(field)?.takeIf { !it.isNull }?.asLong()
