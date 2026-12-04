package dev.sumin.skeleton.notification.advertising

import dev.sumin.skeleton.common.project.ProjectConfigKeys
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.time.TimeProvider
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.springframework.mock.env.MockEnvironment

/** 프로젝트마다 다른 광고 게이트 - 프로젝트가 자기 광고 설정을 적었을 때만 그 게이트, 아니면 전역 게이트 */
class AdvertisingGatesTest {
    private val policy = AdvertisingConsentPolicy { _, _ -> AdvertisingConsent(send = true, night = true) }
    private val time = TimeProvider.fixed(Instant.parse("2026-11-02T00:00:00Z"))
    private val global = AdvertisingGate(AdvertisingProperties(), null, null, time)

    private fun registry(vararg pairs: Pair<String, String>): ProjectRegistry {
        val env = MockEnvironment()
        listOf("app-a", "app-b").forEach { env.setProperty("skeleton.projects.$it.schema", it.replace('-', '_')) }
        env.setProperty("skeleton.project-routing.mode", "path")
        pairs.forEach { (k, v) -> env.setProperty(k, v) }
        return ProjectRegistry.from(env, ProjectConfigKeys.SUPPORTED)
    }

    private val appAAds = arrayOf(
        "skeleton.projects.app-a.config.notification.advertising.types[0]" to "promo.a",
        "skeleton.projects.app-a.config.notification.advertising.fallback-zone" to "Asia/Seoul",
        "skeleton.projects.app-a.config.notification.advertising.sender-name" to "App A",
        "skeleton.projects.app-a.config.notification.advertising.body-suffix" to "opt out in settings",
    )

    @Test
    fun `without a project context or a project of its own the global gate answers`() {
        val registry = registry(*appAAds)
        val gates = AdvertisingGates(global, registry, policy, null, time)
        assertSame(global, gates.current())
        assertSame(global, ProjectContext.runIn(registry.byId("app-b")!!) { gates.current() })
        assertSame(global, AdvertisingGates(global, null, policy, null, time).current())
    }

    @Test
    fun `a project that wrote its own advertising settings gets its own gate`() {
        val registry = registry(*appAAds)
        val gates = AdvertisingGates(global, registry, policy, null, time)
        val gate = ProjectContext.runIn(registry.byId("app-a")!!) { gates.current() }
        assertTrue(gate.isAdvertising("promo.a"))
        assertFalse(global.isAdvertising("promo.a"))
        assertSame(gate, ProjectContext.runIn(registry.byId("app-a")!!) { gates.current() })
    }

    @Test
    fun `a project gate that is not configured completely stops the start and names the project`() {
        val registry = registry("skeleton.projects.app-a.config.notification.advertising.types[0]" to "promo.a")
        val e = assertFailsWith<IllegalStateException> { AdvertisingGates(global, registry, policy, null, time) }
        assertTrue("app-a" in e.message!! && "sender-name" in e.message!!, e.message)
    }
}
