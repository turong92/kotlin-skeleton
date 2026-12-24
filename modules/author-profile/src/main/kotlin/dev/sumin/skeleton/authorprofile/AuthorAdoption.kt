package dev.sumin.skeleton.authorprofile

import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import org.slf4j.LoggerFactory

/**
 * 넘겨받기 실행기 — 모든 [AuthorAdoptionListener] 의 `pendingAccounts` 를 **계정 id 커서**로 끝까지 훑으며 ACTIVE 계정마다 첫 프로필 줄을 보장하고([AuthorProfileService.ensureFirstProfileRow])
 * `adopt(계정, 프로필 id)` 로 옛 행을 옮긴 뒤 첫 프로필의 `adopted_at` 을 채운다 (스펙 §7.4).
 *
 * **계정 단위다**: 한 계정을 만나면 그 자리에서 모든 구현의 `adopt` 를 이어 부르고, 하나도 던지지 않았을 때만 `adopted_at` 을 채운다. 글만 옮겨지고 그 사람을 막은
 * 차단이 남아 있는 동안은 차단이 풀리므로, 그 틈을 계정 하나를 옮기는 시간으로 줄인다. 던진 구현이 있으면 `adopted_at` 이 비어 다음 목록 조회나 기동이 다시 한다(한 번 채워진 `adopted_at` 은 비우지 않는다 — 그때는 다음 기동이 한다).
 *
 * 계약 ([AuthorAdoptionListener] KDoc): 커서는 돌려받은 목록의 마지막 계정이고, 한 번 본 계정은 그 실행에서 다시 처리하지 않는다 — 던지는 계정이
 * 뒤 계정을 굶기지 않고, 실행은 반드시 끝난다. `adopt` 가 0 을 돌려주면 "옮길 것이 없었다"(이미 옮겼거나 대상이 아님)이고 예외 없이 끝난 것이다. 계정별 예외는 **삼킨다**. 멱등이다 — 인스턴스 여럿이 동시에 돌아도 같다
 * (첫 프로필은 `primary_of` 유니크, `adopt` 는 옛 행만 고치는 조건). 커서를 무시하는 구현(앞서 본 계정을 또 돌려줌)은 그 구현만 거기서 멈춘다.
 *
 * 로그: 구현 이름과 개수 · 예외 **종류**만 남긴다. 계정 id · 프로필 id 쌍은 물론 예외 메시지(SQL 에 id 가 실릴 수 있다)와 스택도 평소 로그에 남기지 않는다.
 */
class AuthorAdoption(
    private val listeners: () -> List<AuthorAdoptionListener>,
    private val service: AuthorProfileService,
    private val batchSize: Int = DEFAULT_BATCH,
) {
    init { require(batchSize > 0) { "batchSize must be > 0" } }

    /** 옮긴 행 수의 합 */
    fun run(): Int {
        val all = listeners()
        val handled = HashSet<String>()   // 이 실행이 처리한 계정 — 다른 구현이 또 돌려줘도 두 번 하지 않는다 (실행 한 번의 길이만큼만 산다)
        val moved = LinkedHashMap<String, Int>()
        var failed = 0
        for (source in all) {
            forEachPending(source) { accountId ->
                if (handled.add(accountId) && !adopt(accountId, all, moved)) failed++
            }
        }
        moved.forEach { (name, rows) -> if (rows > 0) log.info("author adoption: listener '{}' moved {} rows", name, rows) }
        if (failed > 0) log.warn("author adoption: {} accounts failed; they stay for the next start", failed)
        return moved.values.sum()
    }

    private fun forEachPending(listener: AuthorAdoptionListener, action: (String) -> Unit) {
        var after: String? = null
        val seen = HashSet<String>()   // 이 구현이 돌려준 계정 — 종료 보장용
        while (true) {
            val pending = try {
                listener.pendingAccounts(batchSize, after)
            } catch (e: Exception) {
                log.warn("author adoption: listener '{}' could not list pending accounts ({}); it will be retried at the next start", listener.name, e.javaClass.simpleName)
                return
            }
            if (pending.isEmpty()) return
            // 커서는 돌려받은 목록의 마지막 계정이다. 종료는 정렬 가정 없이 보장한다: 이 구현에서 처음 보는 계정이 하나도 없으면(커서를 무시했거나 돌고 있다) 그 구현을 멈춘다
            val fresh = pending.filter { seen.add(it) }
            if (fresh.isEmpty()) {
                log.warn("author adoption: listener '{}' ignored the cursor; stopping it for this start", listener.name)
                return
            }
            fresh.forEach(action)
            after = pending.last()
        }
    }

    /** 한 계정의 옛 행을 모든 구현에서 옮긴다. 하나라도 던졌으면 false — 나머지 구현은 그대로 부른다 */
    private fun adopt(accountId: String, all: List<AuthorAdoptionListener>, moved: MutableMap<String, Int>): Boolean {
        val profileId = try {
            // ACTIVE 가 아닌 계정(정지 · 삭제 유예 · 지우기 선점 · 지워짐)은 건너뛴다 — 탈퇴 고리가 지운 줄을 되살리지 않게. 계정이 다시 ACTIVE 가 되면 다음 기동 · 목록 조회가 옮긴다
            // 판정(isActive)도 같은 try 안이다 — 계정 하나의 조회 실패가 실행 전체를 멈추지 않는다
            if (!service.isActive(accountId)) return true
            service.ensureFirstProfileRow(accountId).id
        } catch (e: Exception) {
            log.warn("author adoption: could not prepare the first profile of one account ({}); it will be retried at the next start", e.javaClass.simpleName)
            return false
        }
        var allDone = true
        for (listener in all) {
            try {
                moved.merge(listener.name, listener.adopt(accountId, profileId), Int::plus)
            } catch (e: Exception) {
                allDone = false
                log.warn("author adoption: listener '{}' failed for one account ({}); it will be retried at the next start", listener.name, e.javaClass.simpleName)
            }
        }
        // 행은 이미 옮겼다(또는 옮길 것이 없었다) — 표시만 못 해도 옮긴 것으로 센다(adopted_at 은 GET 때 다시 채워진다)
        if (allDone) {
            try { service.markAdopted(accountId) } catch (e: Exception) {
                log.warn("author adoption: could not record adopted_at for one account ({})", e.javaClass.simpleName)
            }
        }
        return allDone
    }

    companion object {
        const val DEFAULT_BATCH = 100
        private val log = LoggerFactory.getLogger(AuthorAdoption::class.java)
    }
}
