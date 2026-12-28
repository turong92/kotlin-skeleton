package dev.sumin.skeleton.payment

import org.slf4j.LoggerFactory

/**
 * `payment-paid-recheck` — 결제 뒤 다시 조회([PaymentProperties.PaidRecheck], 기본 꺼짐). 웹훅이 없거나 웹훅 수신이 꺼진, 조회되는 결제사에서는
 * 결제사 콘솔에서 직접 한 취소 · 환불을 알려 줄 길이 없다. 그래서 지급할 때 정해 둔 회차마다 결제사에 다시 묻고 [PaymentConvergence.converge] 로 맞춘다 —
 * 「결제사와 맞추기」와 같은 맞추기라 콘솔 취소는 같은 `PROVIDER` 줄 · 같은 `REFUND_MISMATCH` 표시로 들어온다(새 판단 없음).
 *
 * - **주문마다 한 번만 걸린다**: [schedule] 은 [PaymentFulfillment.fulfil] 이 `fulfilled_at` 을 찍는 트랜잭션 안에서 불린다(지급은 주문마다 한 번).
 *   작업 줄 하나는 큐의 임대로 한 서버만 돌아서 서버가 여럿이어도 회차마다 결제사 호출은 한 번이다(주기 타이머가 아니라 주문마다 건 작업인 까닭).
 * - **조회가 실패한 회차는 다시 하지 않는다**: 로그만 남기고 끝낸다(재시도 · `DEAD` · 경보 없음). 다음 회차가 맡는다 — 마지막 회차가 실패하면 그 주문은 사람의 「결제사와 맞추기」만 남는다.
 * - 맞추기 출처는 `RECONCILE`(자동) — `SYNC` 는 사람이 표시를 확인했다는 뜻이라 쓰지 않는다. 조회는 락 · 트랜잭션 밖이고, 묻기 시작한 시각을 `snapshotAt` 에 넘긴다.
 * - 결제사 빈이 없거나 · 대상이 아니게 됐거나(웹훅을 켰다) · 모드가 다르면 조회하지 않고 끝낸다(표시 없음).
 */
class PaidRecheckTaskHandler(
    private val store: PaymentLedgerStore,
    private val tasks: PaymentTasks,
    private val router: PaymentProviderRouter,
    private val convergence: PaymentConvergence,
    private val writer: PaymentLedgerWriter,
    private val properties: PaymentProperties,
) : PaymentTaskHandler {
    private val log = LoggerFactory.getLogger(javaClass)

    override val type: String = PaymentTaskTypes.PAID_RECHECK

    /**
     * 지급 트랜잭션 안에서 — 켜져 있고 대상 결제사면 [PaymentProperties.PaidRecheck.after] 마다 작업 하나(결제 시각부터).
     * 지급이 늦어 이미 지난 회차는 지금 하나로 합친다(한 번 물으면 그때까지의 취소가 다 보인다 — 몰아서 여러 번 묻지 않는다).
     */
    fun schedule(order: PaymentOrder) {
        val config = properties.paidRecheck
        if (!config.enabled || lookupWithoutWebhook(order) == null) return
        val now = writer.now()
        val from = order.paidAt ?: now
        val (past, future) = config.after.map { from.plus(it) }.partition { it <= now }
        (listOfNotNull(now.takeIf { past.isNotEmpty() }) + future).forEach { tasks.enqueue(PaymentTask(type, order.id, runAt = it)) }
    }

    override fun handle(run: PaymentTaskRun) {
        store.requireNoOpenTransaction("The paid recheck task")
        if (!properties.paidRecheck.enabled) return
        val order = store.findOrder(run.subjectId)?.takeIf { it.status in RECHECKED } ?: return
        val gateway = lookupWithoutWebhook(order) ?: return
        if (gateway.mode != order.providerMode) {
            log.info("paid recheck skipped order={} provider={}: the provider runs in another mode", order.id, order.provider)
            return
        }
        val at = writer.now()
        val snapshot = try {
            gateway.lookup(order.lookupQuery())
        } catch (e: Exception) {
            log.warn("paid recheck lookup failed order={} provider={} exception={}; the next round will ask again", order.id, order.provider, e.javaClass.simpleName)
            return
        } ?: return
        store.inTransaction { tx ->
            val locked = tx.lockOrder(order.id)?.takeIf { it.status in RECHECKED } ?: return@inTransaction
            convergence.converge(tx, locked, snapshot, ConvergeContext(gateway.mode, ConvergeSource.RECONCILE, PaymentActor.SYSTEM, snapshotAt = at))
        }
    }

    /** 대상이면 그 결제사의 조회 능력 — 결제사가 정산하는 주문이고, 조회되고, 웹훅이 없거나 웹훅 수신이 꺼졌다. 아니면 null. */
    private fun lookupWithoutWebhook(order: PaymentOrder): PaymentLookupGateway? {
        if (order.settlement.isOffProvider) return null
        val gateway = try {
            router.gateway(order.provider, PaymentLookupGateway::class)
        } catch (_: PaymentProviderNotFoundException) {
            return null
        } catch (_: PaymentCapabilityUnsupportedException) {
            return null
        }
        return gateway.takeIf { it !is PaymentWebhookGateway || !properties.webhook.enabled }
    }

    private companion object {
        /** 결제사 쪽에서 취소 · 환불이 더 일어날 수 있는 상태. */
        val RECHECKED = setOf(PaymentOrderStatus.PAID, PaymentOrderStatus.PARTIALLY_REFUNDED)
    }
}
