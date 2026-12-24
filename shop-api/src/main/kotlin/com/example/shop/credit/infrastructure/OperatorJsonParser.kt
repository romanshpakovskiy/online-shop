package com.example.shop.credit.infrastructure

import com.example.shop.credit.logic.OperationLookupOutcome
import com.example.shop.credit.logic.OperatorOperation
import com.example.shop.credit.logic.OperatorOperationStatus
import com.example.shop.credit.logic.OperationsPageOutcome
import java.time.Instant
import java.time.format.DateTimeParseException
import org.slf4j.LoggerFactory
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * Разбор ответов API оператора об операциях (docs/architecture.md, §9) в модели логики.
 * Нечитаемая форма или неизвестный статус — недоступность оператора, чтобы сверка
 * не приняла решение по повреждённым данным.
 */
internal class OperatorJsonParser {

    private val log = LoggerFactory.getLogger(OperatorJsonParser::class.java)

    private val json = JsonMapper.builder().build()

    @Suppress("ReturnCount") // ранние выходы на каждую проверку формы ответа читаются лучше вложенных when
    fun parseOperationsPage(body: String): OperationsPageOutcome {
        val root = readJson(body) ?: return unavailablePage("list_operations")
        val itemsNode = root.get("items")?.takeIf { it.isArray } ?: return unavailablePage("list_operations")
        val items = (0 until itemsNode.size()).map { index -> parseOperationNode(itemsNode.get(index)) }
        if (items.any { it == null }) {
            return unavailablePage("list_operations")
        }
        val cursorNode = root.get("next_cursor")
        if (cursorNode != null && !cursorNode.isNull && !cursorNode.isString) {
            return unavailablePage("list_operations")
        }
        val nextCursor = cursorNode?.takeIf { it.isString }?.asString()
        return OperationsPageOutcome.Page(items.filterNotNull(), nextCursor)
    }

    @Suppress("ReturnCount") // нечитаемый ответ по ссылке — недоступность оператора
    fun parseOperation(body: String, reference: String): OperationLookupOutcome {
        val root = readJson(body)
        val operation = root?.let(::parseOperationNode)
        if (operation == null) {
            log.atWarn()
                .addKeyValue("topup_id", reference)
                .addKeyValue("operator_call", "find_by_reference")
                .log("Оператор вернул операцию нечитаемой формы")
            return OperationLookupOutcome.Unavailable
        }
        return OperationLookupOutcome.Found(operation)
    }

    @Suppress("ReturnCount") // нечитаемые поля одного ответа — недоступность оператора
    private fun parseOperationNode(node: JsonNode): OperatorOperation? {
        if (!node.isObject) {
            return null
        }
        val operationId = node.fieldValue("operation_id") ?: return null
        val reference = node.fieldValue("reference") ?: return null
        val statusRaw = node.fieldValue("status") ?: return null
        val status = OperatorOperationStatus.entries.firstOrNull { it.name == statusRaw } ?: return null
        val amountMinor = node.get("amount_minor")?.takeIf { it.isIntegralNumber }?.asLong() ?: return null
        val seq = node.get("seq")?.takeIf { it.isIntegralNumber }?.asLong() ?: return null
        val createdAt = node.fieldValue("created_at")?.let(::parseInstant) ?: return null
        val updatedAt = node.fieldValue("updated_at")?.let(::parseInstant) ?: return null
        return OperatorOperation(
            operationId = operationId,
            reference = reference,
            amountMinor = amountMinor,
            method = node.fieldValue("method").orEmpty(),
            status = status,
            seq = seq,
            createdAt = createdAt,
            authorizedAt = node.fieldValue("authorized_at")?.let(::parseInstant),
            completedAt = node.fieldValue("completed_at")?.let(::parseInstant),
            updatedAt = updatedAt,
        )
    }

    @Suppress("SwallowedException") // причина нечитаемого тела уже превращается в недоступность оператора
    private fun readJson(body: String): JsonNode? = try {
        json.readTree(body.toByteArray(Charsets.UTF_8)).takeIf { it.isObject }
    } catch (exception: JacksonException) {
        null
    }

    private fun unavailablePage(operation: String): OperationsPageOutcome {
        log.atWarn()
            .addKeyValue("operator_call", operation)
            .log("Оператор вернул список операций нечитаемой формы")
        return OperationsPageOutcome.Unavailable
    }

    private fun JsonNode.fieldValue(name: String): String? =
        get(name)?.takeIf { it.isString }?.asString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseInstant(raw: String): Instant? = try {
        Instant.parse(raw)
    } catch (exception: DateTimeParseException) {
        log.atWarn().setCause(exception).log("Оператор вернул время не в формате ISO-8601")
        null
    }
}
