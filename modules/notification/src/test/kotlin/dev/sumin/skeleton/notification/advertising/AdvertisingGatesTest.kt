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
    private val global = AdvertisingGate(AdvertisingProperties(types = listOf("promo.global"), senderName = "Example Co."), policy, null, time)

    private fun registry(vararg pairs: Pair<String, String>): ProjectRegistry {
        val env = MockEnvironment()
        listOf("app-a", "app-b").forEach { env.setProperty("skeleton.projects.$it.schema", it.replace('-', '_')) }
        env.setProperty("skeleton.project-routing.mode", "path")
        env.setProperty("skeleton.notification.advertising.sender-name", "Example Co.")
        pairs.forEach { (k, v) -> env.setProperty(k, v) }
        return ProjectRegistry.from(env, ProjectConfigKeys.SUPPORTED)
    }

    private val appAAds = arrayOf(
        "skeleton.projects.app-a.config.notification.advertising.types[0]" to "promo.a",
        "skeleton.projects.app-a.config.notification.advertising.fallback-zone" to "Asia/Seoul",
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
        assertTrue("app-a" in e.message!! && "fallback-zone" in e.message!!, e.message)
    }

    @Test
    fun `a project that turns advertising on must write its own body-suffix instead of inheriting the common one`() {
        val registry = registry(
            "skeleton.notification.advertising.body-suffix" to "common opt out",
            "skeleton.projects.app-a.config.notification.advertising.types[0]" to "promo.a",
            "skeleton.projects.app-a.config.notification.advertising.fallback-zone" to "Asia/Seoul",
        )
        val e = assertFailsWith<IllegalStateException> { AdvertisingGates(global, registry, policy, null, time) }
        assertTrue("app-a" in e.message!! && "body-suffix" in e.message!!, e.message)
    }

    @Test
    fun `a project can switch advertising off with an empty types even when the common gate has types`() {
        val registry = registry("skeleton.projects.app-a.config.notification.advertising.types" to "")
        val gates = AdvertisingGates(global, registry, policy, null, time)
        assertFalse(ProjectContext.runIn(registry.byId("app-a")!!) { gates.current() }.isAdvertising("promo.global"))
        assertTrue(ProjectContext.runIn(registry.byId("app-b")!!) { gates.current() }.isAdvertising("promo.global"))
    }

    @Test
    fun `a project advertising without common advertising types stops the start - the consent adapters stand on the common key`() {
        val off = AdvertisingGate(AdvertisingProperties(), policy, null, time)
        val e = assertFailsWith<IllegalStateException> { AdvertisingGates(off, registry(*appAAds), policy, null, time) }
        assertTrue("app-a" in e.message!! && "skeleton.notification.advertising.types" in e.message!!, e.message)
    }
}
