package dev.sumin.skeleton.payment

/** 맞추기를 부른 곳. `EXPIRE` 만 `PENDING` 을 닫을 수 있다(그 밖에서는 아직 결제 중일 수 있다). */
enum class ConvergeSource { CONFIRM, RECONCILE, EXPIRE, WEBHOOK, SYNC, REFUND }

/**
 * [currentMode] 는 **지금** 끼워진 결제사의 모드 — 줄에 박힌 모드와 다르면 아무것도 바꾸지 않고 `MODE_MISMATCH` 만 표시한다.
 * **예외**: 승인을 선점한 적 없는 `PENDING` 은 표시하지 않는다(돈이 움직였을 수 없다) — 만료만 [PaymentConvergence.expireUnpaid] 로 결제사에 묻지 않고 닫는다.
 */
data class ConvergeContext(
    val currentMode: PaymentMode,
    val source: ConvergeSource,
    val actor: PaymentActor = PaymentActor.SYSTEM,
    val actorId: String? = null,
    /** 스냅샷을 얻으려고 결제사에 묻기 **시작한** 시각 — 그 뒤에 바뀐 환불 줄이 있으면 스냅샷이 낡았을 수 있어 환불 남은 금액 대조를 건너뛴다. */
    val snapshotAt: java.time.Instant? = null,
    /** 환불 응답을 맞추는 중이면 그 요청의 환불 줄 id — 그 줄을 되살려도 운영자가 방금 낸 요청의 결과라 「못 본 성공」 표시를 달지 않는다([RefundLines.revive]). */
    val answeringRefundId: String? = null,
)

data class ConvergeResult(val order: PaymentOrder, val changed: Boolean)

/** 스펙 §6.1 의 4 · 5(환불 맞추기) 자리. B5 가 구현한다 — 기본은 아무것도 하지 않는다. 바뀐 줄을 돌려준다. */
fun interface PaymentRefundConvergence {
    fun converge(tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext): PaymentOrder

    companion object {
        val NONE: PaymentRefundConvergence = PaymentRefundConvergence { _, order, _, _ -> order }
    }
}

/**
 * **결제사와 장부를 맞추는 코드는 여기 한 곳이다**(스펙 §6.1 원칙 3): 승인 응답의 확정 · 조회 작업 · 웹훅 · 운영자의 「결제사와 맞추기」 · 환불 전 확인이
 * 모두 이 함수로 끝난다. 호출하는 쪽이 주문 줄을 **잠그고 다시 읽은 값**을 넘긴다(같은 트랜잭션 안). 몇 번 불려도 결과가 같다 —
 * 바뀐 것이 없으면 줄도 이력도 작업도 건드리지 않는다.
 *
 * 1. 줄의 모드와 지금 결제사의 모드가 다르면 아무것도 바꾸지 않고 `MODE_MISMATCH`.
 * 2. 스냅샷이 "받았다"인데 줄이 아직 `PAID` 이후가 아니면: 결제 키 · 주문 번호가 가리키는 주문이고 총액 · 통화가 줄과 같을 때만 `PAID`(+지급 작업). 아니면 검토 표시만.
 * 3. 스냅샷이 실패 · 만료이고 줄이 `CONFIRMING`(또는 만료 작업이 부른 `PENDING`)이면 닫는다. 줄이 이미 `PAID` 이후면 무시한다.
 * 4 · 5. 환불 맞추기 — [PaymentRefundConvergence] 자리(B5).
 * 6. 바뀐 것이 있으면 이력 한 줄(바꾸는 곳마다 [PaymentLedgerWriter] 가 남긴다).
 */
class PaymentConvergence(
    private val writer: PaymentLedgerWriter,
    private val tasks: PaymentTasks,
    private val review: PaymentReviewNotifier = PaymentReviewNotifier.NONE,
    private val refunds: PaymentRefundConvergence = PaymentRefundConvergence.NONE,
) {
    private val flags = PaymentReviewFlags(writer, review)

    /** 구독을 켠 조립에서만 — 구독 주문이 끝 상태(`FAILED`)가 되는 **같은 트랜잭션**에서 구독이 반응한다([SubscriptionLifecycle.onOrderClosed]). */
    var subscriptions: SubscriptionLifecycle? = null

    /** 결제사 없이 `PAID` 가 된 주문(0원 구독 과금)의 지급 작업을 넣는다 - 결제사 증거로 `PAID` 가 될 때 넣는 것과 같은 작업이다. 주문 락 안에서 부른다. */
    fun enqueueFulfil(orderId: String) {
        tasks.enqueue(PaymentTask(PaymentTaskTypes.ORDER_FULFIL, orderId))
    }

    fun converge(tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext): ConvergeResult {
        if (order.providerMode != context.currentMode) return result(order, flag(tx, order, PaymentReviewReason.MODE_MISMATCH, context))
        val afterPayment = when (snapshot.status) {
            ProviderPaymentStatus.PAID, ProviderPaymentStatus.PARTIALLY_REFUNDED, ProviderPaymentStatus.REFUNDED -> applyReceived(tx, order, snapshot, context)
            ProviderPaymentStatus.FAILED, ProviderPaymentStatus.EXPIRED -> applyClosed(tx, order, snapshot, context)
            ProviderPaymentStatus.IN_PROGRESS -> order
        }
        return result(order, refunds.converge(tx, afterPayment, snapshot, context))
    }

    /** 결제사에 그 결제가 **없다**(조회가 null). 만료 작업만 `PENDING` 을 닫을 수 있다. */
    fun convergeAbsent(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext): ConvergeResult {
        if (order.providerMode != context.currentMode) return result(order, flag(tx, order, PaymentReviewReason.MODE_MISMATCH, context))
        return result(order, expireIfAsked(tx, order, context))
    }

    /**
     * 승인을 선점한 적 없는 `PENDING` 을 결제사에 묻지 않고 `EXPIRED` 로 닫는다(모드가 다르거나 결제사 빈이 없는 줄 — 만료 작업만) — 표시 · 경보는 없다.
     * **결제 마감(`checkout_expires_at`) 전이면 닫지 않는다**(그대로 돌려주면 작업이 다시 온다). 이미 `PENDING` 이 아니면 그대로.
     * **결제사가 받았다고 답한 적이 있는 줄**(`AMOUNT_MISMATCH` · `ORDER_MISMATCH` 표시)은 닫지 않는다 — 조회 없는 길에서는 닫지 않는다(같은 모드 경로는 결제사가 이번에 「결제 없음 · 실패 · 만료」로 답하면 표시를 단 채 닫는다). 사람이 본다.
     */
    fun expireUnpaid(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext): ConvergeResult {
        if (order.reviewReason in PROVIDER_RECEIVED_MARKS) return ConvergeResult(order, changed = false)
        if (writer.now().isBefore(order.checkoutExpiresAt)) return ConvergeResult(order, changed = false)
        return result(order, expireIfAsked(tx, order, context))
    }

    /**
     * 창 마감 결제사([PaymentProperties.capturesAtWindowProviders])의 `CONFIRMING` 을 `EXPIRED` 로 닫는다 — 조회가 「진행 중」이고 마감 + 유예가 지났을 때만 조회 작업이 부른다.
     * 창 마감 결제사의 「진행 중」은 창만 열렸고 결제는 없다는 뜻이라(만료 작업과 같은 근거) 표시 · 경보는 없다. 늦은 결제는 승인 요청 · 웹훅이 `REOPENED_PAID` 로 다시 연다.
     * 결제사가 받았다고 답한 적 있는 줄(`AMOUNT_MISMATCH` · `ORDER_MISMATCH`)은 닫지 않는다. 이미 `CONFIRMING` 이 아니면 그대로.
     */
    internal fun expireAbandonedWindow(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext): ConvergeResult {
        if (order.status != PaymentOrderStatus.CONFIRMING || order.reviewReason in PROVIDER_RECEIVED_MARKS) return ConvergeResult(order, changed = false)
        val closed = writer.transition(tx, order, PaymentOrderStatus.EXPIRED, PaymentEventType.EXPIRED, context.actor, context.actorId) {
            // 앞서 찍힌 `MODE_MISMATCH` 도 함께 비운다 — 닫힌 줄이 「확인 필요」 목록에 남지 않게(PENDING 만료와 같은 규칙)
            it.copy(
                failureCode = EXPIRED_UNPAID,
                closedAt = writer.now(),
                reviewReason = it.reviewReason.unlessConfirmUnresolved().takeUnless { reason -> reason == PaymentReviewReason.MODE_MISMATCH },
            )
        }
        notifyClosed(tx, closed)
        return result(order, closed)
    }

    /**
     * 지금 결제사([currentMode])와 모드가 다른 **서버 승인형** 결제창 `PENDING` 을 마감 전이라도 `EXPIRED` 로 닫는다 - 같은 품목의 새 주문이 그 자리를 쓴다(모드 전환 직후).
     * 선점한 적이 없고 승인이 모드를 거절하므로 앞으로도 돈이 움직일 수 없다 - 표시 · 경보는 없다. 모드가 같거나 결제사가 받았다고 답한 적 있는 줄은 그대로.
     * 푸시형 결제사(서버 승인 없이 웹훅이 사실)의 줄에는 쓰지 않는다.
     */
    fun expireOtherMode(tx: PaymentLedgerTx, order: PaymentOrder, currentMode: PaymentMode): ConvergeResult {
        if (order.providerMode == currentMode || order.reviewReason in PROVIDER_RECEIVED_MARKS) return ConvergeResult(order, changed = false)
        return result(order, expireIfAsked(tx, order, ConvergeContext(order.providerMode, ConvergeSource.EXPIRE)))
    }

    /**
     * 잠근 푸시형 `PENDING`([askPushProvider] 의 답과 함께): 마감 전이면 그대로, 거래를 만들지 못한 줄(결제창을 연 적이 없다)은 조회 없이 닫고,
     * 그 밖은 조회한 답으로만 맞춘다 — 결제 없음이면 `EXPIRED`, 결제됐으면 `PAID`. 답이 없거나(조회 실패 · 모드가 다름) 다른 거래의 답이면 그대로.
     */
    /** 결제 마감 전이다 - 푸시형 줄은 이때 결제사에 묻지도 거래를 취소하지도 않는다(결제창에서 결제 중일 수 있다). */
    internal fun checkoutOpen(order: PaymentOrder): Boolean = writer.now().isBefore(order.checkoutExpiresAt)

    /**
     * 창 마감 결제사의 결제창 `CONFIRMING` 을 「결제창을 열고 그만뒀다」로 닫을 때인가([expireAbandonedWindow]) - 답이 **이 주문의 결제**(같은 결제 키, 주문 번호가 있으면 이 주문)이고 진행 중인 채
     * 마감 + 유예와 승인 시작 + 유예가 모두 지났다(마감 직전에 돌아온 승인도 결제사가 돈을 처리할 유예를 온전히 받는다). 구독 과금 주문은 닫지 않는다 - 구독은 「결제 없음」(null) 답에만 반응한다.
     */
    internal fun windowAbandoned(order: PaymentOrder, snapshot: PaymentSnapshot, properties: PaymentProperties): Boolean {
        if (order.status != PaymentOrderStatus.CONFIRMING || order.originType != PaymentOriginType.CHECKOUT || !properties.capturesAtWindow(order.provider)) return false
        if (snapshot.status != ProviderPaymentStatus.IN_PROGRESS || snapshot.providerPaymentId != order.providerPaymentId) return false
        if (snapshot.orderId != null && snapshot.orderId != order.id) return false
        val closable = properties.closableAt(order)
        val confirmGrace = order.confirmStartedAt?.plus(properties.captureCloseGrace)
        return !before(if (confirmGrace != null && confirmGrace.isAfter(closable)) confirmGrace else closable)
    }

    /** 아직 [at] 전이다 - 창 마감 결제사의 닫기 유예([PaymentProperties.closableAt])를 같은 시계로 잰다. */
    internal fun before(at: java.time.Instant): Boolean = writer.now().isBefore(at)

    internal fun settlePushOrder(tx: PaymentLedgerTx, locked: PaymentOrder, asked: PushAnswer?): PaymentOrder = when {
        checkoutOpen(locked) -> locked
        locked.providerPaymentId == null -> expireUnpaid(tx, locked, ConvergeContext(locked.providerMode, ConvergeSource.EXPIRE)).order
        asked == null || asked.providerPaymentId != locked.providerPaymentId -> locked
        else -> ConvergeContext(asked.mode, ConvergeSource.EXPIRE).let { context ->
            if (asked.snapshot == null) convergeAbsent(tx, locked, context).order else converge(tx, locked, asked.snapshot, context).order
        }
    }

    /** 결제사가 **돈이 움직이지 않았다**고 확정해서 거절했다 — `CONFIRMING` 만 `FAILED` 로 닫는다(이미 끝난 줄은 그대로). */
    fun declined(tx: PaymentLedgerTx, order: PaymentOrder, providerCode: String?, context: ConvergeContext, clearReceivedMarks: Boolean = false): ConvergeResult {
        if (order.status != PaymentOrderStatus.CONFIRMING) return ConvergeResult(order, changed = false)
        val code = LedgerValues.code(providerCode) ?: "DECLINED"
        val failed = writer.transition(tx, order, PaymentOrderStatus.FAILED, PaymentEventType.CONFIRM_DECLINED, context.actor, context.actorId, code) {
            // 결제사 모듈이 걸렸던 돈을 이미 되돌렸다고 말하면(`clearReceivedMarks`) 그 사이 조회가 찍은 「결제사가 받았다」 표시는 풀린 의문이다
            it.copy(failureCode = code, closedAt = writer.now(), reviewReason = it.reviewReason.unlessConfirmUnresolved().takeUnless { reason -> clearReceivedMarks && reason in PROVIDER_RECEIVED_MARKS })
        }
        notifyClosed(tx, failed)
        return ConvergeResult(failed, changed = true)
    }

    private fun notifyClosed(tx: PaymentLedgerTx, order: PaymentOrder) {
        if (order.originType == PaymentOriginType.SUBSCRIPTION) subscriptions?.onOrderClosed(tx, order)
    }

    /** 사람이 봐야 한다고 줄에 표시한다. 이미 표시가 있으면 그대로(먼저 찍힌 이유가 남는다). 경보는 처음 찍힐 때 한 번 — [alertWhenHeld] 는 [PaymentReviewFlags.flag]. */
    fun flagReview(tx: PaymentLedgerTx, order: PaymentOrder, reason: PaymentReviewReason, context: ConvergeContext, alertWhenHeld: Boolean = false): ConvergeResult =
        result(order, flags.flag(tx, order, reason, context, alertWhenHeld))

    /** [PaymentReviewFlags.heldSince] — 칸을 풀 때 다시 세울 이유. */
    internal fun heldSince(tx: PaymentLedgerTx, orderId: String, holder: PaymentReviewReason): PaymentReviewReason? = flags.heldSince(tx, orderId, holder)

    private fun applyReceived(tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext): PaymentOrder {
        if (order.status.isPaidFamily) return order
        val pointsElsewhere = (snapshot.orderId != null && snapshot.orderId != order.id) ||
            (order.providerPaymentId != null && order.providerPaymentId != snapshot.providerPaymentId)
        if (pointsElsewhere) return flag(tx, order, PaymentReviewReason.ORDER_MISMATCH, context)
        if (!snapshot.total.sameAs(order.amount)) return flag(tx, order, PaymentReviewReason.AMOUNT_MISMATCH, context)

        val type = when {
            order.status.isClosed -> PaymentEventType.REOPENED_PAID // 닫힌 줄을 늦은 승인 답이 다시 연 것도(창 마감 결제사의 settle) 다시 연 것으로 남긴다
            context.source == ConvergeSource.CONFIRM -> PaymentEventType.CONFIRM_SUCCEEDED
            else -> PaymentEventType.CONVERGED
        }
        val paid = writer.transition(tx, order, PaymentOrderStatus.PAID, type, context.actor, context.actorId) { current ->
            current.copy(
                providerPaymentId = current.providerPaymentId ?: snapshot.providerPaymentId,
                paidAmount = snapshot.total.amount,
                paidAt = snapshot.paidAt ?: writer.now(),
                method = LedgerValues.method(snapshot.method),
                easyPayBrand = LedgerValues.easyPayBrand(snapshot.easyPayBrand),
                // 카드 두 칸은 PAID 가 될 때 한 번 채운다. 탈퇴한 계정의 줄에는 쓰지 않는다 — 나중에 PAID 가 되어도 지운 개인정보가 되살아나지 않게(스펙 §8.2)
                cardIssuer = if (current.accountErasedAt == null) LedgerValues.cardIssuer(snapshot.card?.issuer) else null,
                cardLast4 = if (current.accountErasedAt == null) LedgerValues.cardLast4(snapshot.card?.last4) else null,
                failureCode = null,
                closedAt = null,
                reviewReason = null,
            )
        }
        tasks.enqueue(PaymentTask(PaymentTaskTypes.ORDER_FULFIL, order.id))
        return paid
    }

    private fun applyClosed(tx: PaymentLedgerTx, order: PaymentOrder, snapshot: PaymentSnapshot, context: ConvergeContext): PaymentOrder =
        when (order.status) {
            PaymentOrderStatus.CONFIRMING -> {
                val code = if (snapshot.status == ProviderPaymentStatus.EXPIRED) "PROVIDER_EXPIRED" else "PROVIDER_ABORTED"
                writer.transition(tx, order, PaymentOrderStatus.FAILED, PaymentEventType.CONVERGED, context.actor, context.actorId, code) {
                    it.copy(failureCode = code, closedAt = writer.now(), reviewReason = it.reviewReason.unlessConfirmUnresolved())
                }.also { notifyClosed(tx, it) }
            }
            PaymentOrderStatus.PENDING -> expireIfAsked(tx, order, context)
            else -> order // 이미 PAID 이후거나 닫힌 줄 — 늦게 온 실패 신호는 무시한다
        }

    private fun expireIfAsked(tx: PaymentLedgerTx, order: PaymentOrder, context: ConvergeContext): PaymentOrder {
        if (order.status != PaymentOrderStatus.PENDING || context.source != ConvergeSource.EXPIRE) return order
        return writer.transition(tx, order, PaymentOrderStatus.EXPIRED, PaymentEventType.EXPIRED, context.actor, context.actorId) {
            // 닫히는 `PENDING` 은 선점한 적이 없다 — 앞서 찍힌 `MODE_MISMATCH`(이전 버전 · 다른 길)는 풀 길이 없으니 함께 비운다. 돈이 어긋난 표시는 위에서 이미 닫지 않았다
            it.copy(
                failureCode = EXPIRED_UNPAID,
                closedAt = writer.now(),
                reviewReason = it.reviewReason.unlessConfirmUnresolved().takeUnless { reason -> reason == PaymentReviewReason.MODE_MISMATCH },
            )
        }
    }

    /**
     * 주문이 `FAILED` · `EXPIRED` 로 **닫히면 돈이 안 나간 것으로 확정**된 것이다 — "확인 중이었는데 끝내 못 알았다"는 표시(`CONFIRM_UNRESOLVED`)는 그 의문이 풀렸으므로 비운다.
     * 안 비우면 닫힌 주문이 「확인 필요」에 영구히 남는다. 다른 이유(돈이 어긋남 · 모드)는 그대로 둔다.
     */
    private fun PaymentReviewReason?.unlessConfirmUnresolved(): PaymentReviewReason? = if (this == PaymentReviewReason.CONFIRM_UNRESOLVED) null else this

    private fun flag(tx: PaymentLedgerTx, order: PaymentOrder, reason: PaymentReviewReason, context: ConvergeContext): PaymentOrder =
        flags.flag(tx, order, reason, context)

    private fun result(before: PaymentOrder, after: PaymentOrder) = ConvergeResult(after, changed = after != before)

    private companion object {
        const val EXPIRED_UNPAID = "EXPIRED_UNPAID"
    }
}

/** `PENDING` 에 이 표시가 있으면 결제사가 "받았다"고 답한 적이 있다는 뜻이다 — 만료가 결제사 없이 닫아서는 안 된다. */
internal val PROVIDER_RECEIVED_MARKS: Set<PaymentReviewReason> = setOf(PaymentReviewReason.AMOUNT_MISMATCH, PaymentReviewReason.ORDER_MISMATCH)

/**
 * "사람이 봐야 한다"를 줄에 찍는 한 곳. 칸이 하나라 **우선순위**를 따른다([PaymentReviewReason.overrides]): 이미 표시가 있으면 그대로 두되(먼저 찍힌 이유가 남는다),
 * 돈이 어긋난 이유가 지급 쪽 이유 위에 오면 덮어쓴다 — 이력에 `REPLACED_<앞선 이유>` 한 줄을 더 남기고 경보를 다시 낸다. 경보는 새로 찍힐 때마다 한 번.
 * **"방금 찍었는가"의 판정을 이 칸에 기대지 않는다** — 칸을 다른 이유가 차지하고 있으면 찍히지 않는다(환불 전 확인은 맞추기의 판정 값으로 가른다).
 */
internal class PaymentReviewFlags(private val writer: PaymentLedgerWriter, private val review: PaymentReviewNotifier) {
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    /**
     * [alertWhenHeld] 면 칸을 앞선 이유가 쥐고 있어 찍지 못해도 경보는 내고 이력에 `HELD_<이유>` 한 줄을 남긴다(같은 이유가 이미 찍혀 있으면 아무것도 안 한다) —
     * 줄의 표시가 대신 막는 이상(두 번 나간 환불 · 운영자가 못 본 환불 성공)과 보내지 못한 해지 환불에 쓴다. 칸을 쥔 `REFUND_MISMATCH` 가 풀리면 그 뒤에 남은 이 줄의 이유가 다시 선다([heldSince]).
     */
    fun flag(tx: PaymentLedgerTx, order: PaymentOrder, reason: PaymentReviewReason, context: ConvergeContext, alertWhenHeld: Boolean = false): PaymentOrder {
        val existing = order.reviewReason
        if (existing != null && !reason.overrides(existing)) {
            if (alertWhenHeld && existing != reason) {
                tx.appendEvent(writer.event(order.id, PaymentEventType.REVIEW_FLAGGED, context.actor, context.actorId, HELD_PREFIX + reason.name, order.status, order.status))
                log.warn("payment order needs review order={} reason={} held={}", order.id, reason, existing)
                review.flagged(order.id, reason)
            }
            return order
        }
        val flagged = writer.touch(tx, order, PaymentEventType.REVIEW_FLAGGED, context.actor, context.actorId, reason.name) {
            it.copy(reviewReason = reason)
        }
        if (existing != null) {
            tx.appendEvent(writer.event(order.id, PaymentEventType.REVIEW_FLAGGED, context.actor, context.actorId, REPLACED_PREFIX + existing.name, order.status, order.status))
        }
        log.warn("payment order needs review order={} reason={}", order.id, reason)
        review.flagged(order.id, reason)
        return flagged
    }

    /**
     * 칸에 마지막으로 [holder] 가 찍힌 뒤 그 칸에 막혀 찍지 못한 이유(`HELD_` 이력) 중 가장 늦은 것 — 칸이 풀릴 때 다시 세운다. 없으면 null.
     */
    fun heldSince(tx: PaymentLedgerTx, orderId: String, holder: PaymentReviewReason): PaymentReviewReason? {
        val flagged = tx.listEvents(orderId).filter { it.type == PaymentEventType.REVIEW_FLAGGED }
        val since = flagged.indexOfLast { it.providerCode == holder.name }
        if (since < 0) return null
        return flagged.drop(since + 1).mapNotNull { event ->
            event.providerCode?.takeIf { it.startsWith(HELD_PREFIX) }?.let { code -> PaymentReviewReason.entries.firstOrNull { it.name == code.removePrefix(HELD_PREFIX) } }
        }.lastOrNull { it != holder }
    }

    companion object {
        /** 이력의 `provider_code`: 이 표시가 앞서 찍힌 이유를 덮어썼다(`REPLACED_` + 앞선 이유). */
        const val REPLACED_PREFIX = "REPLACED_"

        /** 이력의 `provider_code`: 칸을 앞선 이유가 쥐고 있어 이 이유를 찍지 못했다(`HELD_` + 찍지 못한 이유). */
        const val HELD_PREFIX = "HELD_"
    }
}
