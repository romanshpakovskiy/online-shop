package com.example.shop.it.support

/** Клиент API мока оператора: канал сведений об операциях и административные режимы сбоев. */
internal class OperatorMockClient(baseUrl: String) {

    private val http = JsonHttp(baseUrl)

    fun operationByReference(reference: String): HttpResult =
        http.get("/operator/operations/by-reference/${pathSegment(reference)}")

    fun operationById(operationId: String): HttpResult =
        http.get("/operator/operations/${pathSegment(operationId)}")

    fun listOperations(updatedSince: String? = null, limit: Int? = null): HttpResult {
        val query = buildList {
            if (updatedSince != null) {
                add("updated_since=$updatedSince")
            }
            if (limit != null) {
                add("limit=$limit")
            }
        }.joinToString("&")
        val path = if (query.isEmpty()) "/operator/operations" else "/operator/operations?$query"
        return http.get(path)
    }

    fun putFaults(fields: Map<String, Any?>): HttpResult =
        http.put("/admin/faults", JSON.writeValueAsString(fields))

    fun setWebhookDrop(enabled: Boolean): HttpResult = putFaults(mapOf("webhook_drop" to enabled))

    fun deliveries(status: String? = null): HttpResult {
        val path = if (status == null) "/admin/deliveries" else "/admin/deliveries?status=$status"
        return http.get(path)
    }

    fun redeliver(reference: String): HttpResult =
        http.post("/admin/payments/${pathSegment(reference)}/redeliver")

    fun failPayment(reference: String): HttpResult =
        http.post("/admin/payments/${pathSegment(reference)}/fail")

    fun flush(): HttpResult = http.post("/admin/dispatch/flush")
}
