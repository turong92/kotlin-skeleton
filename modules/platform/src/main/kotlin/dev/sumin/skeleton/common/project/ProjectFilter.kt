package dev.sumin.skeleton.common.project

import dev.sumin.skeleton.common.ApiError
import dev.sumin.skeleton.common.SimpleErrorCode
import dev.sumin.skeleton.common.TraceIdFilter
import dev.sumin.skeleton.common.web.RequestPaths
import jakarta.servlet.DispatcherType
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.MDC
import org.springframework.http.server.PathContainer
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper

/**
 * 요청의 Host(`ForwardedHeaderFilter` 가 `X-Forwarded-Host` 를 푼 뒤)로 프로젝트를 정해 그 요청 동안 스레드 문맥에 둔다.
 * 목록에 없는 Host 는 421 로 거절한다. 단 컨테이너 헬스체크([UNSCOPED_PATHS])는 `localhost` 로 오므로 프로젝트 없이 지나간다 —
 * 그 경로들은 DB 를 프로젝트 문맥 없이 쓰지 않는다(헬스는 프로젝트별 풀을 각각 본다).
 */
class ProjectFilter(
    private val registry: ProjectRegistry,
    private val objectMapper: ObjectMapper,
    /** 모듈이 더하는 프로젝트 없는 경로(예: 작업 큐의 깨우기 주소 — 호출자는 서비스 주소(run.app)로 부른다). 요청마다 읽는다 */
    private val extraUnscoped: List<ProjectUnscopedPaths> = emptyList(),
) : OncePerRequestFilter() {
    // 비동기 재진입(DeferredResult · Callable · SseEmitter)에서도 프로젝트 문맥을 다시 세운다
    override fun shouldNotFilterAsyncDispatch(): Boolean = false

    private val unscoped = UNSCOPED_PATHS.map(RequestPaths::pattern)

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        if (registry.routing == ProjectRouting.PATH) {
            doFilterByPath(request, response, chain)
            return
        }
        val project = registry.byHost(request.serverName)
        if (project != null && project.closed) {
            // 서비스를 끝낸 프로젝트 — 모르는 도메인(421)과 구분되는 503. DB 에는 붙지 않는다
            write(response, PROJECT_CLOSED)
            return
        }
        if (project != null) {
            ProjectContext.runIn(project) { chain.doFilter(request, response) }
            return
        }
        if (isUnscoped(request)) {
            chain.doFilter(request, response)
            return
        }
        // 호스트 이름은 응답에 싣지 않는다 (남이 보낸 값)
        logger.debug("Refused a request for a host that belongs to no project")
        write(response, UNKNOWN_HOST)
    }

    /** 경로 모드: `/apps/{id}/…` 의 id 로 프로젝트를 정하고, 앱에는 접두사를 뗀 경로를 보여 준다. 프로젝트 없는 경로(헬스 …)는 그대로 지나간다 */
    private fun doFilterByPath(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        // 비동기 재디스패치: 컨테이너가 래퍼가 보여 주던 접두사 없는 URI 로 다시 부른다 — 첫 디스패치에서 정한 것을 그대로 쓴다
        if (request.dispatcherType == DispatcherType.ASYNC) {
            (request.getAttribute(PATH_ROUTE_ATTRIBUTE) as? PathRoute)?.let { run(it, request, response, chain); return }
        }
        if (isUnscoped(request)) {
            chain.doFilter(request, response)
            return
        }
        val elements = RequestPaths.withinApplication(request).elements()
        // 정규형이 아닌 경로(`//` · `.` · `..` · 접두사의 `;`)는 접두사를 뗀 뒤 URI 와 서블릿 경로가 어긋나므로 받지 않는다
        if (!isCanonical(elements)) {
            logger.debug("Refused a request whose path is not in canonical form")
            write(response, INVALID_PATH)
            return
        }
        // 접두사는 정확히 [구분자, apps, 구분자, id] 네 요소
        val prefixOk = elements.size >= 4 && (elements[1] as? PathContainer.PathSegment)?.valueToMatch() == APPS_SEGMENT
        val project = if (prefixOk) registry.byId((elements[3] as PathContainer.PathSegment).valueToMatch()) else null
        if (project == null) {
            logger.debug("Refused a request whose path names no project")
            write(response, UNKNOWN_PROJECT)
            return
        }
        if (project.closed) {
            write(response, PROJECT_CLOSED)
            return
        }
        // 접두사를 뗀 나머지 — 요청 URI(원문)와 서블릿 경로(디코드)를 이 한 곳에서 만든다
        val rest = elements.drop(4)
        val route = PathRoute(
            project,
            if (rest.isEmpty()) "/" else rest.joinToString("") { it.value() },
            if (rest.isEmpty()) "/" else rest.joinToString("") { (it as? PathContainer.PathSegment)?.valueToMatch() ?: it.value() },
        )
        request.setAttribute(PATH_ROUTE_ATTRIBUTE, route)
        run(route, request, response, chain)
    }

    private fun run(route: PathRoute, request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) =
        ProjectContext.runIn(route.project) { chain.doFilter(PrefixStrippedRequest(request, route.uriRest, route.servletRest), response) }

    private fun isCanonical(elements: List<PathContainer.Element>): Boolean {
        elements.forEachIndexed { i, e ->
            if (e is PathContainer.Separator && elements.getOrNull(i + 1) is PathContainer.Separator) return false
            if (e is PathContainer.PathSegment) {
                if (e.valueToMatch() == "." || e.valueToMatch() == "..") return false
                if (i <= 3 && e.value().contains(';')) return false
            }
        }
        return true
    }

    private class PathRoute(val project: Project, val uriRest: String, val servletRest: String)

    private fun isUnscoped(request: HttpServletRequest): Boolean =
        unscoped.any { RequestPaths.matches(it, request) } || extraUnscoped.flatMap { it.paths() }.any { RequestPaths.matches(RequestPaths.pattern(it), request) }

    private fun write(response: HttpServletResponse, error: SimpleErrorCode) {
        response.status = error.status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        objectMapper.writeValue(
            response.outputStream,
            ApiError(
                code = error.code, title = error.title, status = error.status.value(), detail = error.defaultDetail,
                traceId = MDC.get(TraceIdFilter.MDC_KEY), spanId = MDC.get(TraceIdFilter.MDC_SPAN_ID_KEY),
            ),
        )
    }

    companion object {
        val UNKNOWN_HOST = SimpleErrorCode("COMMON.UNKNOWN_HOST", HttpStatus.MISDIRECTED_REQUEST, "Unknown host", "This host does not belong to any project of this server.")

        val UNKNOWN_PROJECT = SimpleErrorCode("COMMON.UNKNOWN_PROJECT", HttpStatus.NOT_FOUND, "Unknown project", "This path does not belong to any project of this server.")

        val INVALID_PATH = SimpleErrorCode("COMMON.INVALID_PATH", HttpStatus.BAD_REQUEST, "Invalid path", "The request path is not in canonical form.")

        /** 경로 모드의 접두사 `/apps/{id}` 의 첫 마디 */
        const val APPS_SEGMENT = "apps"

        private const val PATH_ROUTE_ATTRIBUTE = "dev.sumin.skeleton.common.project.PATH_ROUTE"

        val PROJECT_CLOSED = SimpleErrorCode("COMMON.PROJECT_CLOSED", HttpStatus.SERVICE_UNAVAILABLE, "Service closed", "This service has ended.")

        /** 프로젝트 없이 지나가는 경로 — 액추에이터 `/health` · `/info` (배포 계약의 헬스체크) */
        val UNSCOPED_PATHS = listOf("/health", "/health/**", "/info")
    }
}

/**
 * 프로젝트 없이 지나가야 하는 경로를 더하는 고리 — 호스트가 어느 프로젝트에도 안 맞는 요청(서비스 주소로 부르는 외부 호출)이 421 로 막히지 않게.
 * 그 경로의 처리는 프로젝트 문맥이 없다는 것을 알고 스스로 프로젝트를 돌아야 한다(작업 큐 깨우기는 `forEachProject` 로 돈다). 반환값은 요청마다 읽는다.
 */
fun interface ProjectUnscopedPaths {
    fun paths(): List<String>
}

/** 경로 모드에서 앱이 보는 요청 — 접두사 `/apps/{id}` 를 뗀 경로. 라우터 · 보안 체인이 읽는 URI · 서블릿 경로가 모두 같은 값을 준다 */
private class PrefixStrippedRequest(request: HttpServletRequest, private val rest: String, private val servletRest: String) : HttpServletRequestWrapper(request) {

    override fun getRequestURI(): String = contextPath + rest

    override fun getRequestURL(): StringBuffer {
        val original = super.getRequestURL()
        return StringBuffer(original.substring(0, original.length - super.getRequestURI().length)).append(requestURI)
    }

    override fun getServletPath(): String = servletRest

    // 나머지 전체가 서블릿 경로다(기본 서블릿 `/` 매핑과 같은 모양)
    override fun getPathInfo(): String? = null
}
