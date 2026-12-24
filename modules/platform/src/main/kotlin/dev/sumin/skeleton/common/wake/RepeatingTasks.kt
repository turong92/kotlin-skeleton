package dev.sumin.skeleton.common.wake

import dev.sumin.skeleton.common.project.Project
import dev.sumin.skeleton.common.project.ProjectRegistry
import java.time.Duration
import java.time.Instant
import org.slf4j.Logger
import org.springframework.scheduling.TaskScheduler

/**
 * 모듈의 주기 청소를 앱 안 타이머에 건다 — 한 번이 끝나고 [interval] 뒤에 다시, 처음은 [firstAfter] 뒤. 실패는 `<what> failed` 경고로 남기고 다음 주기에 다시 돈다.
 * 하루 한 번 · 인스턴스 하나만 같은 조건은 [action] 안에서 정한다. 요청 구동 배포에서도 돌아야 하면 [OnRequestTask] 빈을 따로 둔다.
 */
fun TaskScheduler.repeat(what: String, interval: Duration, log: Logger, firstAfter: Duration = interval, action: () -> Unit) {
    scheduleWithFixedDelay(
        { try { action() } catch (e: Exception) { log.warn("{} failed: {}", what, e.toString()) } },
        Instant.now().plus(firstAfter),
        interval,
    )
}

/**
 * 프로젝트가 없으면(`null`) 그냥 한 번(예외는 그대로 나간다), 있으면 서비스 중인 프로젝트마다 그 문맥 안에서 [block] 을 돈다. **한 프로젝트의 실패가 다음 프로젝트를 건너뛰게 하지 않는다** —
 * [onFailure] 에 알리고 끝까지 돈 뒤 첫 실패를 돌려준다. 부른 쪽에 실패를 알려야 하는 길(깨우기 응답)은 그것을 던진다.
 */
fun ProjectRegistry?.runEach(onFailure: (Project, Exception) -> Unit, block: () -> Unit): Exception? {
    if (this == null) {
        block()
        return null
    }
    var first: Exception? = null
    forEachProject { project ->
        try {
            block()
        } catch (e: Exception) {
            onFailure(project, e)
            first = first ?: e
        }
    }
    return first
}
