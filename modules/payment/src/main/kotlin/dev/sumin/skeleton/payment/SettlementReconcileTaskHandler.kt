package dev.sumin.skeleton.payment

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.slf4j.LoggerFactory

/**
 * `payment-settlement-reconcile` — 결제사 정산 내역과 장부를 날마다 맞춘다([PaymentProperties.SettlementReconcile], 기본 꺼짐). **장부를 고치지 않는다**:
 * 불일치는 줄마다 로그(종류 · 주문 id · 결제 키), 날짜당 기록 줄 하나(`payment_settlement_runs.mismatches`), 날짜당 경보 한 번([PaymentSettlementAlert]).
 * 장부를 바로잡는 길은 운영자가 그 주문에서 누르는 「결제사와 맞추기」다.
 *
 * - **날짜마다 한 번만**: 작업은 `(결제사, 날짜)` 기록 줄을 넣은 트랜잭션에서만 건다(기본 키가 서버 여럿을 가른다). 작업 줄 하나는 큐의 임대로 한 서버만 돈다.
 * - **사슬**: 날짜 D 의 작업이 돌 때 D+1 을 건다(이미 있으면 그대로). 기동 때 [scheduleLatest] 가 지금 맞출 수 있는 가장 최근 날짜를 건다 — 지난 날짜를 소급하지 않는다.
 * - 날짜 D(결제사 시간대)는 D+2 일 06:00 에 돈다. 정산 내역은 결제 다음 날부터 나오고, D-1 ~ D+1 을 같이 읽는다.
 * - 실패: 호출 상한을 넘으면 다시 하지 않는다(영구 실패). 그 밖의 조회 실패는 큐의 백오프로 `maxAttempts` 까지. 죽으면 「읽지 못함」 경보 한 번.
 */
class SettlementReconcileTaskHandler(
    private val store: PaymentLedgerStore,
    private val tasks: PaymentTasks,
    private val sources: List<PaymentSettlementSource>,
    private val writer: PaymentLedgerWriter,
    private val properties: PaymentProperties,
    private val alert: PaymentSettlementAlert,
) : PaymentTaskHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    override val type: String = PaymentTaskTypes.SETTLEMENT_RECONCILE

    /** 기동 때 — 켜져 있으면 결제사마다 지금 맞출 수 있는 가장 최근 날짜의 작업을 건다(이미 있으면 그대로). */
    fun scheduleLatest() {
        if (!properties.settlementReconcile.enabled) return
        val now = writer.now()
        sources.forEach { schedule(it, latestDate(it.zone, now)) }
    }

    override fun handle(run: PaymentTaskRun) {
        store.requireNoOpenTransaction("The settlement reconcile task")
        if (!properties.settlementReconcile.enabled) return
        val (providerId, date) = parseSubject(run.subjectId) ?: return
        val source = sources.firstOrNull { it.providerId == providerId } ?: return
        if (store.findSettlementRun(providerId, date)?.checkedAt != null) return
        schedule(source, date.plusDays(1))
        val transactions = try {
            source.transactions(date.minusDays(1), date.plusDays(1), properties.settlementReconcile.maxCalls)
        } catch (e: PaymentSettlementLimitException) {
            throw PaymentTaskPermanentException("settlement of $providerId for $date is over the call limit")
        } catch (e: Exception) {
            throw PaymentTaskRetryException("settlement of $providerId for $date could not be read (${e.javaClass.simpleName})")
        }
        val from = date.atStartOfDay(source.zone).toInstant()
        val until = date.plusDays(1).atStartOfDay(source.zone).toInstant()
        val orders = store.listOrdersPaidBetween(providerId, source.mode, from.minus(DAY), until.plus(DAY))
        val refunds = store.listRefundsCompletedBetween(providerId, source.mode, from, until)
        val refundOrders = store.listOrdersByIds(refunds.map { it.orderId }.distinct()).associateBy { it.id }
        val mismatches = matchSettlement(from, until, transactions, orders, refunds, refundOrders)
        mismatches.forEach {
            log.warn("settlement mismatch kind={} provider={} date={} order={} paymentKey={}", it.kind, providerId, date, it.orderId, it.providerPaymentId)
        }
        // 경보를 먼저 — 기록 전에 죽으면 다시 돌아 한 번 더 알린다(경보는 (종류, 키)로 접힌다). 기록 뒤에는 다시 돌지 않는다.
        if (mismatches.isNotEmpty()) alert.mismatched(providerId, date, mismatches.size)
        // 맞은 줄의 수수료를 대사 기록과 같은 트랜잭션에 — 기록이 남았으면 수수료 줄도 남았다
        val now = writer.now()
        val feeLines = settledFeeLines(providerId, from, until, transactions, orders, refunds, mismatches, now)
        store.inTransaction { tx ->
            feeLines.forEach(tx::upsertFeeLine)
            tx.recordSettlementRun(providerId, date, mismatches.size, now)
        }
        log.info("settlement reconciled provider={} date={} lines={} mismatches={}", providerId, date, transactions.size, mismatches.size)
    }

    override fun onDead(run: PaymentTaskRun) {
        val (providerId, date) = parseSubject(run.subjectId) ?: return
        alert.failed(providerId, date)
    }

    private fun schedule(source: PaymentSettlementSource, date: LocalDate) {
        store.inTransaction { tx ->
            if (tx.insertSettlementRunIfAbsent(source.providerId, date, writer.now())) {
                tasks.enqueue(PaymentTask(type, "${source.providerId}:$date", runAt = runAt(source.zone, date), maxAttempts = properties.settlementReconcile.maxAttempts))
            }
        }
    }

    private fun parseSubject(subjectId: String): Pair<String, LocalDate>? {
        val cut = subjectId.lastIndexOf(':').takeIf { it > 0 } ?: return null
        return runCatching { subjectId.substring(0, cut) to LocalDate.parse(subjectId.substring(cut + 1)) }.getOrNull()
    }

    companion object {
        private val RUN_TIME: LocalTime = LocalTime.of(6, 0)
        private val DAY: java.time.Duration = java.time.Duration.ofDays(1)

        /** 날짜 [date] 의 대사가 도는 시각 — 결제사 시간대로 이틀 뒤 06:00. */
        fun runAt(zone: ZoneId, date: LocalDate): Instant = date.plusDays(2).atTime(RUN_TIME).atZone(zone).toInstant()

        /** [now] 에 맞출 수 있는 가장 최근 날짜. */
        fun latestDate(zone: ZoneId, now: Instant): LocalDate = now.atZone(zone).minusHours(RUN_TIME.hour.toLong()).toLocalDate().minusDays(2)
    }
}
