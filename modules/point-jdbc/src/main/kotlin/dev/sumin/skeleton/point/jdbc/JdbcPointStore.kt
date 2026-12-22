package dev.sumin.skeleton.point.jdbc

import dev.sumin.skeleton.common.id.SortableIds
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.point.PointBalance
import dev.sumin.skeleton.point.PointCursor
import dev.sumin.skeleton.point.PointEarnLimit
import dev.sumin.skeleton.point.PointEarnLimitException
import dev.sumin.skeleton.point.PointEntry
import dev.sumin.skeleton.point.PointEntryKind
import dev.sumin.skeleton.point.PointExpiring
import dev.sumin.skeleton.point.PointCancelExceededException
import dev.sumin.skeleton.point.PointInsufficientException
import dev.sumin.skeleton.point.PointSpendNotFoundException
import dev.sumin.skeleton.point.PointSourceConflictException
import dev.sumin.skeleton.point.PointStore
import java.sql.ResultSet
import java.time.Instant
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * `point_balances` · `point_entries` — 같은 계정의 쓰기는 **잔액 줄을 잠그고**(`select … for update`) 직렬로 돈다. 잔액 = 모든 적립 묶음의 `remaining` 합이라는 불변식이 그 잠금 안에서만 바뀐다.
 *
 * 설계 선택:
 * - 잔액 확인은 쓰기 전에 하고 모자라면 **트랜잭션 밖에서** 던진다 - 호출자 트랜잭션이 롤백 전용이 되지 않는다(잡아서 계속할 수 있다).
 * - 항목 표는 잠금 읽기를 하지 않는다: 새 키는 인덱스 끝 틈에 쌓이므로 계정이 다른 동시 쓰기끼리 틈 잠금으로 교착한다(MySQL). 같은 계정 직렬화는 잔액 줄 잠금이, 같은 키 중복은 유일 인덱스가 막는다.
 *   호출자의 바깥 트랜잭션이 MySQL 반복 읽기라 낡은 스냅샷을 쥐고 있어도 돈이 틀어지지 않는다 - 갱신은 모두 조건(`remaining` 이 읽은 값) 걸린 문장이고, 어긋나면 던져서 롤백한다(다시 시도하면 된다).
 */
class JdbcPointStore(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
    private val ids: SortableIds = SortableIds.system,
) : PointStore {
    private val insertBalance = dialect.insertIgnore("point_balances", listOf("account_id", "balance", "updated_at"), listOf("account_id"))
    private val reservations = JdbcPointReservations(this, jdbc, tx, dialect, ids)

    override fun reserve(accountId: String, amount: Long, sourceType: String, sourceRef: String, holdUntil: Instant, now: Instant) =
        reservations.reserve(accountId, amount, sourceType, sourceRef, holdUntil, now)

    override fun capture(accountId: String, sourceType: String, sourceRef: String, amount: Long?, now: Instant) = reservations.capture(accountId, sourceType, sourceRef, amount, now)

    override fun release(accountId: String, sourceType: String, sourceRef: String, now: Instant) = reservations.release(accountId, sourceType, sourceRef, now)

    override fun expireReservations(now: Instant) = reservations.expire(now, BATCH)

    override fun findReservation(sourceType: String, sourceRef: String) = reservations.find(sourceType, sourceRef)

    override fun earn(
        accountId: String,
        amount: Long,
        expiresAt: Instant?,
        kind: PointEntryKind,
        sourceType: String,
        sourceRef: String,
        reason: String?,
        now: Instant,
        limit: PointEarnLimit?,
        balanceLimit: Long?,
    ): PointEntry? {
        require(kind == PointEntryKind.EARN || kind == PointEntryKind.ADJUST) { "an addition is EARN or ADJUST" }
        // 합류하면 MySQL RR 에서 호출자가 먼저 읽은 낡은 스냅샷으로 합계를 세어 상한을 넘길 수 있다(잔액 줄 잠금은 최신이지만 합계는 일반 SELECT)
        if (limit != null) check(!TransactionSynchronizationManager.isActualTransactionActive()) { "an earn with a limit must not be called inside a transaction (the period sum would read a stale snapshot)" }
        val outcome = tx.execute {
            val balance = lockBalance(accountId, now)
            existing(accountId, sourceType, sourceRef)?.let { return@execute if (sameRequest(it, kind, amount)) Repeat else Conflict }
            if (balanceLimit != null && balance - dueRemaining(accountId, now) + reservations.heldSum(accountId) + amount > balanceLimit) return@execute LimitReached
            if (limit != null && earnedIn(accountId, sourceType, limit.from, limit.to) + amount > limit.max) return@execute LimitReached
            val entry = PointEntry(ids.newId("pt_"), accountId, amount, kind, amount, expiresAt, sourceType, sourceRef, reason, now)
            insert(entry)
            changeBalance(accountId, amount, now)
            Earned(entry)
        }
        return when (outcome) {
            is Earned -> outcome.entry
            Repeat, null -> null
            Conflict -> throw PointSourceConflictException()   // 트랜잭션 밖에서 - 호출자 트랜잭션을 롤백 전용으로 만들지 않는다
            LimitReached -> throw PointEarnLimitException()
        }
    }

    override fun earnedIn(accountId: String, sourceType: String, from: Instant, to: Instant): Long =
        jdbc.queryForObject(
            "select coalesce(sum(delta), 0) from point_entries where account_id = :a and kind = 'EARN' and source_type = :s and created_at >= :from and created_at < :to",
            mapOf("a" to accountId, "s" to sourceType, "from" to dialect.instantParam(from), "to" to dialect.instantParam(to)),
            Long::class.java,
        ) ?: 0L

    override fun spend(
        accountId: String,
        amount: Long,
        kind: PointEntryKind,
        sourceType: String,
        sourceRef: String,
        reason: String?,
        now: Instant,
    ): PointEntry {
        require(kind == PointEntryKind.SPEND || kind == PointEntryKind.ADJUST) { "a deduction is SPEND or ADJUST" }
        val outcome = tx.execute {
            val balance = lockBalance(accountId, now)
            existing(accountId, sourceType, sourceRef)?.let { return@execute if (sameRequest(it, kind, -amount)) Spent(it) else Conflict }
            val available = balance - dueRemaining(accountId, now)
            if (amount > available) return@execute Short(available)
            expireAccount(accountId, now)
            val taken = consume(accountId, amount)
            val entry = PointEntry(ids.newId("pt_"), accountId, -amount, kind, 0, null, sourceType, sourceRef, reason, now)
            insert(entry)
            // 어느 묶음에서 얼마를 뺐는지 - 사용 취소(환원)가 원래 묶음에 되돌리려는 기록이다
            taken.forEach { (bundle, take) ->
                jdbc.update(
                    "insert into point_spend_allocations (spend_entry_id, bundle_id, amount, restored) values (:s, :b, :amount, 0)",
                    mapOf("s" to entry.id, "b" to bundle, "amount" to take),
                )
            }
            changeBalance(accountId, -amount, now)
            Spent(entry)
        }
        return when (outcome) {
            is Spent -> outcome.entry
            is Short -> throw PointInsufficientException(amount, outcome.available)
            Conflict -> throw PointSourceConflictException()
        }
    }

    override fun cancelSpend(
        accountId: String,
        spendSourceType: String,
        spendSourceRef: String,
        amount: Long?,
        sourceType: String,
        sourceRef: String,
        now: Instant,
    ): PointEntry {
        val outcome = tx.execute {
            lockBalance(accountId, now)
            val spend = findBySource(spendSourceType, spendSourceRef)
            existing(accountId, sourceType, sourceRef)?.let { found ->
                val linked = jdbc.query("select spend_entry_id from point_restore_links where restore_entry_id = :id", mapOf("id" to found.id)) { rs, _ -> rs.getString(1) }.firstOrNull()
                val same = found.kind == PointEntryKind.RESTORE && spend != null && linked == spend.id && (amount == null || found.delta == amount)
                return@execute if (same) Restored(found) else Conflict
            }
            if (spend == null) return@execute NotFound
            check(spend.accountId == accountId) { "point source $spendSourceType/$spendSourceRef belongs to another account" }
            if (spend.kind != PointEntryKind.SPEND) return@execute NotFound
            val allocations = jdbc.query(
                "select a.bundle_id, a.amount, a.restored, e.expires_at from point_spend_allocations a join point_entries e on e.id = a.bundle_id " +
                    "where a.spend_entry_id = :s order by case when e.expires_at is null then 0 else 1 end, e.expires_at desc, e.created_at desc, e.id desc",
                mapOf("s" to spend.id),
            ) { rs, _ -> Allocation(rs.getString("bundle_id"), rs.getLong("amount"), rs.getLong("restored"), dialect.readInstant(rs, "expires_at")) }
            // 할당이 차감과 맞지 않으면 이 기능 이전의 차감이다 - 어느 묶음에 돌려줄지 모른다
            if (allocations.sumOf { it.amount } != -spend.delta) return@execute NotFound
            val cancellable = allocations.sumOf { it.amount - it.restored }
            val target = amount ?: cancellable
            if (target < 1 || target > cancellable) return@execute Exceeded(target, cancellable)
            expireAccount(accountId, now)   // 지난 묶음을 먼저 닫아 둔다 - 아래에서 「이미 지난 묶음」이 남은 양 0 으로 읽힌다
            val restoreId = ids.newId("pt_")
            var left = target
            val lapsed = mutableListOf<Pair<String, Long>>()
            for (allocation in allocations) {
                if (left == 0L) break
                val take = minOf(left, allocation.amount - allocation.restored)
                if (take == 0L) continue
                val changed = jdbc.update(
                    "update point_spend_allocations set restored = restored + :take where spend_entry_id = :s and bundle_id = :b and restored = :seen",
                    mapOf("take" to take, "s" to spend.id, "b" to allocation.bundleId, "seen" to allocation.restored),
                )
                check(changed == 1) { "point allocation changed under the account lock; retry" }
                if (allocation.expiresAt != null && !allocation.expiresAt.isAfter(now)) {
                    lapsed += allocation.bundleId to take   // 돌려줄 곳이 이미 지났다 - 환원 줄 뒤에 바로 소멸 줄로 닫는다
                } else {
                    val grown = jdbc.update("update point_entries set remaining = remaining + :take where id = :id", mapOf("take" to take, "id" to allocation.bundleId))
                    check(grown == 1) { "point bundle is gone; retry" }
                }
                left -= take
            }
            val entry = PointEntry(restoreId, accountId, target, PointEntryKind.RESTORE, 0, null, sourceType, sourceRef, null, now)
            insert(entry)
            jdbc.update("insert into point_restore_links (restore_entry_id, spend_entry_id) values (:r, :s)", mapOf("r" to restoreId, "s" to spend.id))
            changeBalance(accountId, target, now)
            lapsed.forEach { (bundle, take) ->
                // 같은 묶음이 이미 소멸 줄을 가졌을 수 있다 - 출처 키가 겹치지 않게 환원 줄 id 를 붙인다
                insert(PointEntry(ids.newId("pt_"), accountId, -take, PointEntryKind.EXPIRE, 0, null, EXPIRE_SOURCE, "$bundle:$restoreId", null, now))
                changeBalance(accountId, -take, now)
            }
            Restored(entry)
        }
        return when (outcome) {
            is Restored -> outcome.entry
            NotFound -> throw PointSpendNotFoundException()
            is Exceeded -> throw PointCancelExceededException(outcome.requested, outcome.cancellable)
            Conflict -> throw PointSourceConflictException()
            null -> error("transaction returned nothing")
        }
    }

    override fun balance(accountId: String, now: Instant, soonBefore: Instant): PointBalance {
        val stored = jdbc.query("select balance from point_balances where account_id = :a", mapOf("a" to accountId)) { rs, _ -> rs.getLong(1) }.firstOrNull() ?: 0L
        val usable = (stored - dueRemaining(accountId, now)).coerceAtLeast(0)
        val soon = jdbc.queryForObject(
            "select coalesce(sum(remaining), 0) from point_entries where account_id = :a and remaining > 0 and expires_at is not null and expires_at > :now and expires_at <= :before",
            mapOf("a" to accountId, "now" to dialect.instantParam(now), "before" to dialect.instantParam(soonBefore)),
            Long::class.java,
        ) ?: 0L
        return PointBalance(usable, if (soon > 0) PointExpiring(soon, soonBefore) else null, reservations.heldSum(accountId))
    }

    override fun history(accountId: String, after: PointCursor?, limit: Int): List<PointEntry> {
        val params = mutableMapOf<String, Any?>("a" to accountId, "limit" to limit)
        val seek = if (after == null) "" else {
            params["c"] = dialect.instantParam(after.createdAt)
            params["id"] = after.id
            "and (created_at < :c or (created_at = :c and id < :id))"
        }
        return jdbc.query("$SELECT where account_id = :a $seek order by created_at desc, id desc limit :limit", params, rows)
    }

    override fun findBySource(sourceType: String, sourceRef: String): PointEntry? =
        jdbc.query("$SELECT where source_type = :t and source_ref = :r", mapOf("t" to sourceType, "r" to sourceRef), rows).firstOrNull()

    override fun expireDue(now: Instant): Int {
        var closed = 0
        while (true) {
            val accounts = jdbc.query(
                "select distinct account_id from point_entries where remaining > 0 and expires_at is not null and expires_at <= :now limit $BATCH",
                mapOf("now" to dialect.instantParam(now)),
            ) { rs, _ -> rs.getString(1) }
            if (accounts.isEmpty()) return closed
            val before = closed
            accounts.forEach { account -> closed += tx.execute { lockBalance(account, now); expireAccount(account, now) } }
            if (closed == before) return closed   // 읽은 것을 못 닫았다 - 같은 줄을 돌며 멈추지 않게
        }
    }

    override fun eraseAccount(accountId: String) {
        tx.executeWithoutResult {
            reservations.erase(accountId)   // 잡힌 것도 같이 - 할당이 건 id 로 걸려 있다
            // 할당 · 환원 연결은 원장 줄이 지워지기 전에 (줄 id 로 찾는다)
            jdbc.update("delete from point_spend_allocations where spend_entry_id in (select id from point_entries where account_id = :a)", mapOf("a" to accountId))
            jdbc.update("delete from point_restore_links where restore_entry_id in (select id from point_entries where account_id = :a)", mapOf("a" to accountId))
            // 작업 기록(영수증 · 시도)도 같이 - 계정을 지우면 그 계정의 기록도 남기지 않는다
            jdbc.update("delete from point_operation_attempts where operation_id in (select operation_id from point_operations where account_id = :a)", mapOf("a" to accountId))
            jdbc.update("delete from point_operations where account_id = :a", mapOf("a" to accountId))
            jdbc.update("delete from point_entries where account_id = :a", mapOf("a" to accountId))
            jdbc.update("delete from point_balances where account_id = :a", mapOf("a" to accountId))
        }
    }

    /** 잔액 줄을 (없으면 만들고) 잠그고 잠근 뒤의 잔액을 돌려준다 - MySQL 도 잠금 읽기는 최신 값을 본다 */
    internal fun lockBalance(accountId: String, now: Instant): Long {
        jdbc.update(insertBalance, mapOf("account_id" to accountId, "balance" to 0L, "updated_at" to dialect.instantParam(now)))
        return jdbc.queryForObject("select balance from point_balances where account_id = :a for update", mapOf("a" to accountId), Long::class.java)!!
    }

    internal fun changeBalance(accountId: String, delta: Long, now: Instant) {
        val changed = jdbc.update(
            "update point_balances set balance = balance + :delta, updated_at = :now where account_id = :a and balance + :delta >= 0",
            mapOf("a" to accountId, "delta" to delta, "now" to dialect.instantParam(now)),
        )
        check(changed == 1) { "point balance would go below zero" }
    }

    /** 이 키가 이미 있으면 그 줄. 다른 계정의 줄이면 던진다 */
    private fun existing(accountId: String, sourceType: String, sourceRef: String): PointEntry? {
        val found = findBySource(sourceType, sourceRef) ?: return null
        check(found.accountId == accountId) { "point source $sourceType/$sourceRef belongs to another account" }
        return found
    }

    internal fun dueRemaining(accountId: String, now: Instant): Long =
        jdbc.queryForObject(
            "select coalesce(sum(remaining), 0) from point_entries where account_id = :a and remaining > 0 and expires_at is not null and expires_at <= :now",
            mapOf("a" to accountId, "now" to dialect.instantParam(now)),
            Long::class.java,
        ) ?: 0L

    /** 유효기간이 지난 이 계정의 묶음을 닫는다 - 잔액 줄을 잠근 안에서 부른다. 만든 `EXPIRE` 줄 수 */
    internal fun expireAccount(accountId: String, now: Instant): Int {
        val due = jdbc.query(
            "select id, remaining from point_entries where account_id = :a and remaining > 0 and expires_at is not null and expires_at <= :now order by expires_at, id",
            mapOf("a" to accountId, "now" to dialect.instantParam(now)),
        ) { rs, _ -> rs.getString("id") to rs.getLong("remaining") }
        due.forEach { (bundle, remaining) ->
            zero(bundle, remaining)
            insert(PointEntry(ids.newId("pt_"), accountId, -remaining, PointEntryKind.EXPIRE, 0, null, EXPIRE_SOURCE, bundle, null, now))
            changeBalance(accountId, -remaining, now)
        }
        return due.size
    }

    /** 소멸이 가까운 묶음부터(유효기간 없는 것은 맨 뒤) [amount] 만큼 덜어 낸다 */
    internal fun consume(accountId: String, amount: Long): List<Pair<String, Long>> {
        val bundles = jdbc.query(
            "select id, remaining from point_entries where account_id = :a and remaining > 0 " +
                "order by case when expires_at is null then 1 else 0 end, expires_at, created_at, id",
            mapOf("a" to accountId),
        ) { rs, _ -> rs.getString("id") to rs.getLong("remaining") }
        var left = amount
        val taken = mutableListOf<Pair<String, Long>>()
        for ((bundle, remaining) in bundles) {
            if (left == 0L) break
            val take = minOf(left, remaining)
            val changed = jdbc.update(
                "update point_entries set remaining = remaining - :take where id = :id and remaining = :seen",
                mapOf("take" to take, "id" to bundle, "seen" to remaining),
            )
            check(changed == 1) { "point bundle changed under the account lock; retry" }
            taken += bundle to take
            left -= take
        }
        check(left == 0L) { "point bundles do not add up to the balance; retry" }
        return taken
    }

    private fun zero(bundle: String, seen: Long) {
        val changed = jdbc.update("update point_entries set remaining = 0 where id = :id and remaining = :seen", mapOf("id" to bundle, "seen" to seen))
        check(changed == 1) { "point bundle changed under the account lock; retry" }
    }

    internal fun insert(e: PointEntry) {
        jdbc.update(
            "insert into point_entries (id, account_id, delta, kind, remaining, expires_at, source_type, source_ref, reason, created_at) " +
                "values (:id, :account_id, :delta, :kind, :remaining, :expires_at, :source_type, :source_ref, :reason, :created_at)",
            mapOf(
                "id" to e.id, "account_id" to e.accountId, "delta" to e.delta, "kind" to e.kind.name, "remaining" to e.remaining,
                "expires_at" to dialect.instantParam(e.expiresAt), "source_type" to e.sourceType, "source_ref" to e.sourceRef,
                "reason" to e.reason, "created_at" to dialect.instantParam(e.createdAt),
            ),
        )
    }

    private val rows = RowMapper<PointEntry> { rs, _ -> entry(rs) }

    private fun entry(rs: ResultSet) = PointEntry(
        id = rs.getString("id"),
        accountId = rs.getString("account_id"),
        delta = rs.getLong("delta"),
        kind = PointEntryKind.valueOf(rs.getString("kind")),
        remaining = rs.getLong("remaining"),
        expiresAt = dialect.readInstant(rs, "expires_at"),
        sourceType = rs.getString("source_type"),
        sourceRef = rs.getString("source_ref"),
        reason = rs.getString("reason"),
        createdAt = dialect.readInstant(rs, "created_at")!!,
    )

    /** 같은 키의 다시 부름이 진짜 같은 요청인가 - 종류와 부호 있는 금액이 같아야 한다(유효기간 차이는 보지 않는다) */
    private fun sameRequest(found: PointEntry, kind: PointEntryKind, delta: Long) = found.kind == kind && found.delta == delta

    private sealed interface EarnOutcome
    private sealed interface SpendOutcome
    private sealed interface CancelOutcome
    private class Earned(val entry: PointEntry) : EarnOutcome
    private data object Repeat : EarnOutcome
    private data object LimitReached : EarnOutcome
    private class Spent(val entry: PointEntry) : SpendOutcome
    private class Short(val available: Long) : SpendOutcome

    /** 같은 키에 다른 요청 - 적립 · 차감 모두 트랜잭션 밖에서 [PointSourceConflictException] 으로 던진다 */
    private data object Conflict : EarnOutcome, SpendOutcome, CancelOutcome
    private class Restored(val entry: PointEntry) : CancelOutcome
    private data object NotFound : CancelOutcome
    private class Exceeded(val requested: Long, val cancellable: Long) : CancelOutcome

    private class Allocation(val bundleId: String, val amount: Long, val restored: Long, val expiresAt: Instant?)

    private companion object {
        const val EXPIRE_SOURCE = "EXPIRE"
        const val BATCH = 200
        const val SELECT = "select id, account_id, delta, kind, remaining, expires_at, source_type, source_ref, reason, created_at from point_entries"
    }
}
