package dev.sumin.skeleton.common.crac

import dev.sumin.skeleton.common.web.ClientIpFilter
import dev.sumin.skeleton.common.web.ClientIpMode
import dev.sumin.skeleton.common.web.ClientIps
import dev.sumin.skeleton.common.web.WebProperties
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.context.WebApplicationContext
import org.springframework.web.servlet.config.annotation.EnableWebMvc
import tools.jackson.databind.ObjectMapper

/** 체크포인트 직전 예열: 선언한 GET 만 돌고, 아무것도 선언하지 않으면 아무 일도 하지 않는다. org.crac 는 필요 없다(Resource 어댑터만 쓴다). */
class CheckpointWarmUpTest {
    @RestController
    class Ping(private val hits: AtomicInteger) {
        @GetMapping("/ping")
        fun ping() = "pong"
            .also { hits.incrementAndGet() }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    class App {
        @Bean fun hits() = AtomicInteger()

        @Bean fun ping(hits: AtomicInteger) = Ping(hits)

        // edge-secret 모드의 원점 관문: 비밀 없는 요청은 403 — 체크포인트 때는 비밀을 모르므로 예열이 이 필터를 거치면 안 된다
        @Bean
        fun clientIpFilterRegistration(): FilterRegistrationBean<ClientIpFilter> {
            val ips = ClientIps(WebProperties.ClientIp(mode = ClientIpMode.EDGE_SECRET, edgeSecretSha256 = listOf("a".repeat(64))))
            return FilterRegistrationBean(ClientIpFilter(ips, ObjectMapper()))
        }
    }

    private fun withContext(block: (WebApplicationContext, AtomicInteger) -> Unit) =
        WebApplicationContextRunner().withUserConfiguration(App::class.java).run { ctx ->
            block(ctx.getBean(WebApplicationContext::class.java), ctx.getBean(AtomicInteger::class.java))
        }

    @Test
    fun `visits every declared path the declared number of rounds even behind the origin gate`() = withContext { ctx, hits ->
        CheckpointWarmUp.beforeCheckpoint(ctx, CheckpointWarmUpProperties(paths = listOf("/ping"), rounds = 3))
        assertEquals(3, hits.get())
    }

    @Test
    fun `does nothing when no path and no tls handshake is declared`() = withContext { ctx, hits ->
        CheckpointWarmUp.beforeCheckpoint(ctx, CheckpointWarmUpProperties())
        assertEquals(0, hits.get())
    }

    @Test
    fun `reports the status of each visit`() = withContext { ctx, _ ->
        val visits = MockMvcVisits.run(ctx, listOf("/ping", "/missing"), rounds = 1)
        assertEquals(listOf("/ping" to 200, "/missing" to 404), visits.map { it.path to it.status })
    }

    @Test
    fun `keep-alive drain waits for the timer thread to end`() {
        val timer = Thread({ Thread.sleep(60_000) }, "Keep-Alive-Timer").apply { isDaemon = true; start() }
        assertFalse(HttpKeepAliveDrain.awaitIdle(java.time.Duration.ofMillis(300)))
        timer.interrupt()
        timer.join()
        assertTrue(HttpKeepAliveDrain.awaitIdle(java.time.Duration.ofSeconds(5)))
    }
}
