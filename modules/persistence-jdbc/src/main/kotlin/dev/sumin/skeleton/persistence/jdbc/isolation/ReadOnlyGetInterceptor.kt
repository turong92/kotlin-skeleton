package dev.sumin.skeleton.persistence.jdbc.isolation

import dev.sumin.skeleton.common.WithoutReadOnlyGet
import dev.sumin.skeleton.common.project.ProjectContext
import jakarta.servlet.DispatcherType
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.DefaultTransactionDefinition
import org.springframework.web.method.HandlerMethod
import org.springframework.web.servlet.AsyncHandlerInterceptor

/**
 * GET/HEAD 컨트롤러를 읽기 전용 트랜잭션 하나로 감싼다(요청당 연결 최대 하나, 끝나면 rollback). `@Transactional` 서비스는 여기에 합류한다.
 * 연결은 첫 SQL 에서 잡는다([DatabaseIsolationAutoConfiguration] 이 `DataSource` 를 지연 연결로 감싼다) — DB 를 안 쓰는 GET 은 DB 장애와 무관하다.
 *
 * 트랜잭션은 스레드에 묶이므로 비동기 응답(SSE 등)은 요청 스레드를 놓기 전에 닫는다 — 안 그러면 연결이 새고 다음 요청이 물려받는다.
 */
class ReadOnlyGetInterceptor(
    private val transactions: PlatformTransactionManager,
    /** 프로젝트 모드 — 프로젝트를 모르는 요청은 연결을 고를 수 없어 감싸지 않는다 */
    private val requiresProject: Boolean,
) : AsyncHandlerInterceptor {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        if (request.method != "GET" && request.method != "HEAD") return true
        if (request.dispatcherType != DispatcherType.REQUEST || request.getAttribute(ATTRIBUTE) != null) return true
        if (handler !is HandlerMethod || handler.isExcluded()) return true
        if (requiresProject && ProjectContext.currentOrNull() == null) return true
        request.setAttribute(ATTRIBUTE, transactions.getTransaction(DefaultTransactionDefinition().apply { isReadOnly = true }))
        return true
    }

    override fun afterConcurrentHandlingStarted(request: HttpServletRequest, response: HttpServletResponse, handler: Any) = release(request)

    override fun afterCompletion(request: HttpServletRequest, response: HttpServletResponse, handler: Any, ex: Exception?) = release(request)

    private fun release(request: HttpServletRequest) {
        val status = request.getAttribute(ATTRIBUTE) as TransactionStatus? ?: return
        request.removeAttribute(ATTRIBUTE)
        runCatching { transactions.rollback(status) }.onFailure { log.warn("read-only GET rollback failed", it) }
    }

    private fun HandlerMethod.isExcluded(): Boolean =
        AnnotatedElementUtils.hasAnnotation(method, WithoutReadOnlyGet::class.java) ||
            AnnotatedElementUtils.hasAnnotation(beanType, WithoutReadOnlyGet::class.java)

    private companion object {
        val ATTRIBUTE: String = ReadOnlyGetInterceptor::class.java.name
    }
}
