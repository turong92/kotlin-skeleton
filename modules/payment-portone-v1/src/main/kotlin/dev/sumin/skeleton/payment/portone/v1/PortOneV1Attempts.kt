package dev.sumin.skeleton.payment.portone.v1

import tools.jackson.databind.JsonNode

/**
 * 결제 읽기: imp_uid 한 건, 주문 번호(`merchant_uid`)의 모든 시도. 응답마다 시험 채널 여부와 번호를 맞춰 본다.
 * 한 주문 번호에 시도가 여럿일 수 있다 - 포트원은 「이미 결제가 이뤄진 적이 있는」 주문 번호만 다시 못 쓰게 한다(ready · failed 뒤에는 다시 시도된다).
 */
internal class PortOneV1Attempts(private val api: PortOneV1Api, private val testMode: Boolean) {
    /** 시험 모드면 시험 채널 결제도 달라고 한다(기본은 빼고 404). 어느 쪽이든 응답의 `sandbox` 가 모드와 다르면 읽지 않는다([checked]). */
    fun byImpUid(id: String): JsonNode? =
        api.find("/payments/{id}", id.takeIf { SAFE_ID.matches(it) } ?: return null, if (testMode) mapOf("include_sandbox" to "true") else emptyMap())
            ?.let(::checked)?.also { if (it.text("imp_uid") != id) throw api.unreadable() }

    /** 결제된 시도가 먼저(한 주문 번호에 많아야 하나), 없으면 가장 최근 시작한 시도. */
    fun byMerchantUid(id: String): JsonNode? = all(id).let { attempts -> attempts.firstOrNull { it.wasPaid() } ?: attempts.firstOrNull() }

    fun paidAttempt(merchantUid: String): JsonNode? = all(merchantUid).firstOrNull { it.wasPaid() }

    /** 결제 응답의 필수 칸 `sandbox`(테스트 채널 결제인가)가 이 상점의 모드와 같아야 한다 - 실서버가 시험 결제를 결제로 읽지 않게. */
    fun checked(payment: JsonNode): JsonNode =
        payment.also { if (it.get("sandbox")?.takeIf { s -> s.isBoolean }?.asBoolean() != testMode) throw api.unreadable() }

    /** `findAll`(기본 정렬 = 최근 시작부터). 한 쪽에 다 들지 않으면 결제된 시도를 놓칠 수 있어 읽지 않는다. 아임포트 모양의 404 · 빈 목록은 결제 없음. */
    private fun all(merchantUid: String): List<JsonNode> {
        val page = api.find("/payments/findAll/{id}", merchantUid.takeIf { SAFE_ID.matches(it) } ?: return emptyList()) ?: return emptyList()
        if (page.get("next")?.takeIf { it.isIntegralNumber }?.asLong() != 0L) throw api.unreadable()
        val list = page.get("list")?.takeIf { it.isArray }?.toList() ?: throw api.unreadable()
        return list.map { checked(it).also { p -> if (p.text("merchant_uid") != merchantUid) throw api.unreadable() } }
    }
}

internal val SAFE_ID = Regex("[A-Za-z0-9_-]{1,100}")

/** 돈이 한 번이라도 오갔나 - 취소된 건은 결제 시각이 0 으로 남을 수 있어 취소 금액 · 취소 내역도 본다. */
internal fun JsonNode.wasPaid(): Boolean =
    text("status") == "paid" || epoch("paid_at") != null || (whole("cancel_amount") ?: 0) > 0 || get("cancel_history")?.takeIf { it.isArray }?.isEmpty == false

/** 금액은 정수(KRW 원 단위)만 읽는다 - 소수 금액(USD 등)은 null 이라 부르는 쪽이 읽지 못함으로 둔다(잘라서 최소 단위와 어긋나게 하지 않는다). */
internal fun JsonNode?.whole(name: String): Long? = this?.get(name)?.takeIf { it.isNumber && it.canConvertToExactIntegral() }?.asLong()
