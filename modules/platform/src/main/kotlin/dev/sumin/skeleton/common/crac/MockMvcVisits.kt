package dev.sumin.skeleton.common.crac

import dev.sumin.skeleton.common.web.ClientIpFilter
import jakarta.servlet.Filter
import org.springframework.boot.web.servlet.AbstractFilterRegistrationBean
import org.springframework.boot.web.servlet.ServletContextInitializer
import org.springframework.boot.web.servlet.ServletContextInitializerBeans
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext

/**
 * [CheckpointWarmUp] 의 MockMvc 쪽 — spring-test 가 없는 실행에서는 이 클래스가 올라오지 않도록 따로 둔다.
 * 필터는 Boot 가 서블릿 컨테이너에 거는 것과 같은 목록 · 순서로 ([ServletContextInitializerBeans]: 등록 빈 + 일반 Filter 빈, 보안 필터 체인의 order -100 포함) 건다.
 * 원점 관문([ClientIpFilter])은 뺀다: `edge-secret` 모드에서는 체크포인트 때 원점 비밀을 모르므로 403 으로 막힌다.
 */
internal object MockMvcVisits {
    data class Visit(val path: String, val status: Int)

    fun run(context: WebApplicationContext, paths: List<String>, rounds: Int): List<Visit> {
        val filters = ServletContextInitializerBeans(context, ServletContextInitializer::class.java)
            .filterIsInstance<AbstractFilterRegistrationBean<*>>()
            .filter { it.isEnabled }
            .map { it.filter as Filter }
            .filter { it !is ClientIpFilter }
        val mvc = MockMvcBuilders.webAppContextSetup(context).addFilters<DefaultMockMvcBuilder>(*filters.toTypedArray()).build()
        return List(rounds) { paths }.flatten().map { path ->
            val result = mvc.perform(MockMvcRequestBuilders.get(path)).andReturn()
            rethrowFatal(result.resolvedException)
            Visit(path, result.response.status)
        }
    }
}
