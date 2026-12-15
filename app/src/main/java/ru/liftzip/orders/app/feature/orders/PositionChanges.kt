package ru.liftzip.orders.app.feature.orders

import kotlinx.serialization.json.*
import ru.liftzip.orders.domain.model.ChangeEvent
import java.math.BigDecimal

private val positionFields = linkedMapOf(
    "catalogLabel" to "Привязка к каталогу",
    "productNameSnapshot" to "Название",
    "articleSnapshot" to "ZIP-код",
    "temporaryProductUrl" to "Временная ссылка",
    "productUrl" to "Постоянная ссылка",
    "quantity" to "Количество",
    "saleUnitPriceMinor" to "Денису, ₽/шт",
    "comment" to "Комментарий",
    "deliveryWeight" to "Вес, кг",
    "deliveryTariff" to "Тариф",
    "actualWeight" to "Факт, кг",
    "purchaseUnitPrice" to "Закупка",
    "purchaseCurrency" to "Валюта",
)

private fun snapshots(json: String?): List<JsonObject> = runCatching {
    json?.let { Json.parseToJsonElement(it).jsonObject["lines"]?.jsonArray }
        ?.filterIsInstance<JsonObject>().orEmpty()
}.getOrDefault(emptyList())

private fun JsonObject.displayValue(key: String): String {
    val value = (get(key) as? JsonPrimitive)?.contentOrNull ?: return "—"
    return if (key == "saleUnitPriceMinor") value.toLongOrNull()?.let { BigDecimal.valueOf(it, 2).toPlainString() } ?: value
    else value.ifBlank { "—" }
}

internal fun ChangeEvent.positionChanges(): String {
    if (changeType != "UPDATED" && changeType != "PRODUCT_RELINKED") return ""
    val old = snapshots(beforeJson).associateBy { it["id"] }
    return snapshots(afterJson).mapNotNull { line ->
        val previous = old[line["id"] ?: return@mapNotNull null] ?: return@mapNotNull null
        val changes = positionFields.mapNotNull { (key, label) ->
            val from = previous.displayValue(key)
            val to = line.displayValue(key)
            if (from == to) null else "$label  $from → $to"
        }
        if (changeType == "PRODUCT_RELINKED" && changes.isEmpty()) {
            return@mapNotNull "Привязка к каталогу  ${previous.displayValue("productId")} → ${line.displayValue("productId")}"
        }
        if (changes.isEmpty()) null else
            (listOf(line.displayValue("productNameSnapshot")) + changes).joinToString("\n")
    }.joinToString("\n\n")
}
