package dev.sumin.skeleton.common.crac

import dev.sumin.skeleton.common.web.ClientIpFilter
import jakarta.servlet.Filter
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.core.Ordered
import org.springframework.core.annotation.OrderUtils
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext

/**
 * [CheckpointWarmUp] 의 MockMvc 쪽 — spring-test 가 없는 실행에서는 이 클래스가 올라오지 않도록 따로 둔다.
 * 필터는 서블릿 컨테이너가 하듯 앱의 필터 빈을 순서대로 건다. 원점 관문([ClientIpFilter])은 뺀다: `edge-secret` 모드에서는 체크포인트 때 원점 비밀을 모르므로 403 으로 막힌다.
 */
internal object MockMvcVisits {
    data class Visit(val path: String, val status: Int)

    fun run(context: WebApplicationContext, paths: List<String>, rounds: Int): List<Visit> {
        val registered = context.getBeansOfType(FilterRegistrationBean::class.java).values.filter { it.isEnabled }.map { it.order to it.filter as Filter }
        val wrapped = context.getBeansOfType(FilterRegistrationBean::class.java).values.map { it.filter as Filter }.toSet()
        val plain = context.getBeansOfType(Filter::class.java).values.filter { it !in wrapped }.map { filterOrder(it) to it }
        val filters = (registered + plain).filter { it.second !is ClientIpFilter }.sortedBy { it.first }.map { it.second }
        val mvc = MockMvcBuilders.webAppContextSetup(context).addFilters<DefaultMockMvcBuilder>(*filters.toTypedArray()).build()
        return List(rounds) { paths }.flatten().map { path ->
            val result = mvc.perform(MockMvcRequestBuilders.get(path)).andReturn()
            rethrowFatal(result.resolvedException)
            Visit(path, result.response.status)
        }
    }

    /** DispatcherServlet 이 핸들러의 Throwable 을 ServletException 으로 감싸고 앱이 500 으로 바꾸므로, 원인 사슬에서 초기화 실패 · 메모리 부족을 찾아 다시 던진다 */
    private fun rethrowFatal(resolved: Throwable?) {
        generateSequence(resolved) { it.cause?.takeIf { cause -> cause !== it } }.take(20).forEach { if (it is LinkageError || it is VirtualMachineError) throw it }
    }

    private fun filterOrder(filter: Filter): Int = (filter as? Ordered)?.order ?: OrderUtils.getOrder(filter.javaClass) ?: Ordered.LOWEST_PRECEDENCE
}
