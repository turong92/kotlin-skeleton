package dev.sumin.skeleton.common.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.mock.env.MockEnvironment

class ProjectRegistryTest {
    private fun env(vararg pairs: Pair<String, String>) = MockEnvironment().also { e -> pairs.forEach { (k, v) -> e.setProperty(k, v) } }

    private val twoProjects = arrayOf(
        "skeleton.projects.a.hosts" to "a.localhost, www.a.localhost",
        "skeleton.projects.a.schema" to "proj_a",
        "skeleton.projects.b.hosts" to "b.localhost",
        "skeleton.projects.b.schema" to "proj_b",
    )

    @Test
    fun `an empty or missing list means no projects - the classic single-service app`() {
        assertTrue(ProjectRegistry.configured(env()).not())
    }

    @Test
    fun `projects are found by host - case and surrounding space do not matter - and an unknown host is not a project`() {
        val registry = ProjectRegistry.from(env(*twoProjects))
        assertEquals(listOf("a", "b"), registry.projects.map { it.id })
        assertEquals("a", registry.byHost("WWW.A.localhost")?.id)
        assertEquals("b", registry.byHost("b.localhost")?.id)
        assertEquals("a", registry.byHost("a.localhost:5173")?.id, "the port is not part of the host")
        assertNull(registry.byHost("c.localhost"))
        assertNull(registry.byHost(null))
    }

    @Test
    fun `two projects on one host fail the start`() {
        val e = assertFailsWith<IllegalStateException> {
            ProjectRegistry.from(env("skeleton.projects.a.hosts" to "x.test", "skeleton.projects.a.schema" to "pa", "skeleton.projects.b.hosts" to "X.test", "skeleton.projects.b.schema" to "pb"))
        }
        assertTrue(e.message!!.contains("x.test") && e.message!!.contains("'a'") && e.message!!.contains("'b'"), e.message)
    }

    @Test
    fun `two projects on one schema fail the start - the data of one must never be the other's`() {
        val e = assertFailsWith<IllegalStateException> {
            ProjectRegistry.from(env("skeleton.projects.a.hosts" to "a.test", "skeleton.projects.a.schema" to "shared", "skeleton.projects.b.hosts" to "b.test", "skeleton.projects.b.schema" to "SHARED"))
        }
        assertTrue(e.message!!.contains("shared"), e.message)
    }

    @Test
    fun `a project without a host, without a schema, or with a schema that is not a plain identifier fails the start`() {
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.projects.a.schema" to "pa")) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.projects.a.hosts" to "a.test")) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.projects.a.hosts" to "a.test", "skeleton.projects.a.schema" to "pa; drop schema public")) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.projects.a.hosts" to "a.test:8080", "skeleton.projects.a.schema" to "pa")) }
    }

    @Test
    fun `datasource overrides and the pool maximum are read - the pool maximum defaults small`() {
        val registry = ProjectRegistry.from(
            env(*twoProjects, "skeleton.projects.a.datasource.username" to "proj_a_user", "skeleton.projects.a.datasource.password" to "pw", "skeleton.projects.a.datasource.pool-max" to "7"),
        )
        val a = registry.projects.first { it.id == "a" }
        assertEquals("proj_a_user", a.datasource.username)
        assertEquals(7, a.datasource.poolMax)
        assertEquals(3, registry.projects.first { it.id == "b" }.datasource.poolMax)
        assertNull(registry.projects.first { it.id == "b" }.datasource.username)
    }

    @Test
    fun `a project may point at its own database server with its own timeouts and pool settings - blank means the common value`() {
        val registry = ProjectRegistry.from(
            env(
                *twoProjects,
                "skeleton.projects.a.datasource.url" to "jdbc:postgresql://db-a:5432/a",
                "skeleton.projects.a.datasource.connect-timeout" to "3s",
                "skeleton.projects.a.datasource.statement-timeout" to "5s",
                "skeleton.projects.a.datasource.min-idle" to "0",
                "skeleton.projects.a.datasource.idle-timeout" to "30s",
            ),
        )
        val a = registry.projects.first { it.id == "a" }.datasource
        assertEquals("jdbc:postgresql://db-a:5432/a", a.url)
        assertEquals(java.time.Duration.ofSeconds(3), a.connectTimeout)
        assertEquals(java.time.Duration.ofSeconds(5), a.statementTimeout)
        assertEquals(java.time.Duration.ofSeconds(30), a.idleTimeout)
        val b = registry.projects.first { it.id == "b" }.datasource
        assertNull(b.url); assertNull(b.connectTimeout); assertNull(b.statementTimeout); assertNull(b.idleTimeout)
        assertEquals(0, b.minIdle)
    }

    @Test
    fun `the same schema name is fine on two different database servers - only the same url and schema pair collides`() {
        val twoServers = arrayOf(
            "skeleton.projects.a.hosts" to "a.test", "skeleton.projects.a.schema" to "app", "skeleton.projects.a.datasource.url" to "jdbc:postgresql://db-a/x",
            "skeleton.projects.b.hosts" to "b.test", "skeleton.projects.b.schema" to "app", "skeleton.projects.b.datasource.url" to "jdbc:postgresql://db-b/x",
        )
        assertEquals(listOf("a", "b"), ProjectRegistry.from(env(*twoServers)).projects.map { it.id })
        // 같은 서버(url)에 같은 스키마는 여전히 겹침
        val e = assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*twoServers, "skeleton.projects.b.datasource.url" to "jdbc:postgresql://db-a/x")) }
        assertTrue(e.message!!.contains("'a'") && e.message!!.contains("'b'") && e.message!!.contains("app"), e.message)
        // url 을 안 적은 프로젝트의 서버는 공통 spring.datasource.url
        assertFailsWith<IllegalStateException> {
            ProjectRegistry.from(env(*twoServers, "skeleton.projects.b.datasource.url" to " ", "spring.datasource.url" to "jdbc:postgresql://db-a/x"))
        }
        ProjectRegistry.from(env(*twoServers, "skeleton.projects.b.datasource.url" to " ", "spring.datasource.url" to "jdbc:postgresql://db-common/x"))
    }

    @Test
    fun `a datasource url that is not jdbc or a connect timeout the pool would ignore fails the start`() {
        fun ds(key: String, value: String) = arrayOf(*twoProjects, "skeleton.projects.a.datasource.$key" to value)
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*ds("url", "postgresql://db/x"))) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*ds("connect-timeout", "100ms"))) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*ds("statement-timeout", "0s"))) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*ds("min-idle", "-1"))) }
    }

    @Test
    fun `routing by path - hosts may stay empty, projects are found by id, and the default is still by host`() {
        val byPath = arrayOf("skeleton.project-routing.mode" to "path", "skeleton.projects.a.schema" to "pa", "skeleton.projects.b.schema" to "pb")
        val registry = ProjectRegistry.from(env(*byPath))
        assertEquals(ProjectRouting.PATH, registry.routing)
        assertEquals("a", registry.byId("a")?.id)
        assertNull(registry.byId("zzz"))
        assertNull(registry.byId(null))
        assertEquals(ProjectRouting.HOST, ProjectRegistry.from(env(*twoProjects)).routing)
        // host 모드에서는 hosts 가 여전히 필수
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.projects.a.schema" to "pa")) }
        // 적은 hosts 의 모양 · 겹침 검사는 path 모드에서도 한다
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env(*byPath, "skeleton.projects.a.hosts" to "a.test:8080")) }
        assertFailsWith<IllegalStateException> { ProjectRegistry.from(env("skeleton.project-routing.mode" to "subdomain", "skeleton.projects.a.schema" to "pa")) }
    }

    @ConfigurationProperties("skeleton.demo")
    data class Demo(val secret: String = "common-secret", val label: String = "common-label", val inner: Inner = Inner()) {
        data class Inner(val ttl: Int = 15, val flag: Boolean = false)
    }

    @Test
    fun `a project config is laid over the common skeleton values and bound into the same properties class`() {
        val registry = ProjectRegistry.from(
            env(
                *twoProjects,
                "skeleton.demo.label" to "from-common",
                "skeleton.projects.a.config.demo.secret" to "secret-of-a",
                "skeleton.projects.a.config.demo.inner.ttl" to "99",
            ),
        )
        val a = registry.bind(registry.projects.first { it.id == "a" }, "skeleton.demo", Demo::class.java)
        val b = registry.bind(registry.projects.first { it.id == "b" }, "skeleton.demo", Demo::class.java)
        assertEquals(Demo("secret-of-a", "from-common", Demo.Inner(ttl = 99)), a)
        assertEquals(Demo("common-secret", "from-common", Demo.Inner()), b)
    }

    @Test
    fun `a project config value may use a placeholder`() {
        val registry = ProjectRegistry.from(env(*twoProjects, "ACME_SECRET" to "from-env", "skeleton.projects.a.config.demo.secret" to "\${ACME_SECRET}"))
        assertEquals("from-env", registry.bind(registry.projects.first { it.id == "a" }, "skeleton.demo", Demo::class.java).secret)
    }

    @Test
    fun `scoped parts are built once per project on first use and need a project in context`() {
        val registry = ProjectRegistry.from(env(*twoProjects))
        var built = 0
        val scoped = ProjectScoped { project -> built++; "part-of-${project.id}" }
        assertFailsWith<NoProjectContextException> { scoped.get() }
        val a = registry.projects.first { it.id == "a" }
        val b = registry.projects.first { it.id == "b" }
        assertEquals("part-of-a", ProjectContext.runIn(a) { scoped.get() })
        assertSame(ProjectContext.runIn(a) { scoped.get() }, ProjectContext.runIn(a) { scoped.get() })
        assertEquals("part-of-b", ProjectContext.runIn(b) { scoped.get() })
        assertEquals(2, built)
    }

    @Test
    fun `a config key that no module reads per project fails the start instead of being ignored`() {
        val supported = ProjectConfigKeys.SUPPORTED
        ProjectRegistry.from(env(*twoProjects, "skeleton.projects.a.config.account.mail.link-base-url" to "https://a", "skeleton.projects.a.config.web.cors.allowed-origin-patterns[0]" to "x"), supported)
        listOf("account.sign-up.enabled", "web.cors.enabled", "legal.record.store-ip", "web.rate-limit.capacity", "auth.session.cookie.name").forEach { key ->
            val e = assertFailsWith<IllegalStateException>(key) { ProjectRegistry.from(env(*twoProjects, "skeleton.projects.a.config.$key" to "x"), supported) }
            assertTrue(e.message!!.contains(key), e.message)
        }
    }

    data class TypeList(val types: List<String> = emptyList())

    @Test
    fun `notification keys are per-project settings and a project list replaces the common list instead of merging with it`() {
        val keys = listOf(
            "notification.broadcast.types[0]", "notification.broadcast.channels[0]", "notification.push.types[0]",
            "notification.advertising.types[0]", "notification.advertising.fallback-zone", "notification.advertising.body-suffix",
            "notification.advertising.title-prefix", "notification.advertising.night-start", "notification.advertising.night-end",
        )
        ProjectRegistry.from(env(*twoProjects, *keys.map { "skeleton.projects.a.config.$it" to "x" }.toTypedArray()), ProjectConfigKeys.SUPPORTED)
        // 동의 판정 · 통지 · 보내는 이 이름은 앱 하나에 하나(공통 값) - 프로젝트가 적으면 조용히 무시하지 않고 기동이 실패한다
        listOf("reconfirm-after", "sender-name", "consent-type", "night-consent-type").forEach { key ->
            assertFailsWith<IllegalStateException>(key) { ProjectRegistry.from(env(*twoProjects, "skeleton.projects.a.config.notification.advertising.$key" to "x"), ProjectConfigKeys.SUPPORTED) }
        }

        val registry = ProjectRegistry.from(
            env(*twoProjects, "skeleton.notification.push.types[0]" to "g1", "skeleton.notification.push.types[1]" to "g2", "skeleton.projects.a.config.notification.push.types[0]" to "only-a"),
            ProjectConfigKeys.SUPPORTED,
        )
        assertEquals(listOf("only-a"), registry.bind(registry.byId("a")!!, "skeleton.notification.push", TypeList::class.java).types)
        assertEquals(listOf("g1", "g2"), registry.bind(registry.byId("b")!!, "skeleton.notification.push", TypeList::class.java).types)
        // 공통 값이 쉼표 한 줄이어도 덮는다
        val commaRegistry = ProjectRegistry.from(env(*twoProjects, "skeleton.notification.push.types" to "g1,g2", "skeleton.projects.a.config.notification.push.types[0]" to "only-a"), ProjectConfigKeys.SUPPORTED)
        assertEquals(listOf("only-a"), commaRegistry.bind(commaRegistry.byId("a")!!, "skeleton.notification.push", TypeList::class.java).types)
    }

    @Test
    fun `a project that wrote a blank value for a key has its own config for that prefix`() {
        val registry = ProjectRegistry.from(env(*twoProjects, "skeleton.projects.a.config.notification.advertising.types" to ""), ProjectConfigKeys.SUPPORTED)
        assertTrue(registry.hasOwnConfig(registry.byId("a")!!, "notification.advertising."))
        assertFalse(registry.hasOwnConfig(registry.byId("b")!!, "notification.advertising."))
    }

    @Test
    fun `a project notification list given by environment variables is bound`() {
        val envVars = mapOf(
            "SKELETON_PROJECTS_A_HOSTS_0" to "a.localhost",
            "SKELETON_PROJECTS_A_SCHEMA" to "a",
            "SKELETON_PROJECTS_A_CONFIG_NOTIFICATION_PUSH_TYPES_0" to "from-env-1",
            "SKELETON_PROJECTS_A_CONFIG_NOTIFICATION_PUSH_TYPES_1" to "from-env-2",
            "SKELETON_NOTIFICATION_PUSH_TYPES_0" to "common",
        )
        val env = org.springframework.core.env.StandardEnvironment()
        env.propertySources.addFirst(org.springframework.core.env.SystemEnvironmentPropertySource("test-systemEnvironment", envVars))
        val registry = ProjectRegistry.from(env, ProjectConfigKeys.SUPPORTED)
        assertEquals(listOf("from-env-1", "from-env-2"), registry.bind(registry.projects.single(), "skeleton.notification.push", TypeList::class.java).types)
    }

    @Test
    fun `social login keys are per-project settings`() {
        ProjectRegistry.from(
            env(
                *twoProjects,
                "skeleton.projects.a.config.auth-social.providers.google.client-id" to "id",
                "skeleton.projects.a.config.auth-social-x.client-id" to "x",
                "skeleton.projects.a.config.auth-social-oidc.providers.line.client-id" to "l",
            ),
            ProjectConfigKeys.SUPPORTED,
        )
    }

    @Test
    fun `a task handed to another thread carries the project of whoever handed it over`() {
        val registry = ProjectRegistry.from(env(*twoProjects))
        val a = registry.projects.first { it.id == "a" }
        var seen: String? = "unset"
        val job = ProjectContext.runIn(a) { ProjectTaskDecorator().decorate { seen = ProjectContext.currentOrNull()?.id } }
        Thread(job).also { it.start(); it.join() }
        assertEquals("a", seen)
        var bare: String? = "unset"
        Thread(ProjectTaskDecorator().decorate { bare = ProjectContext.currentOrNull()?.id }).also { it.start(); it.join() }
        assertNull(bare)
    }

    @ConfigurationProperties("skeleton.demo")
    data class Mailish(val linkBaseUrl: String = "", val secret: String = "", val seeds: List<Seed> = emptyList()) {
        data class Seed(val email: String = "")
    }

    @Test
    fun `a project given by environment variables only is bound - hosts, schema, a secret, a hyphenated key and an indexed list`() {
        val envVars = mapOf(
            "SKELETON_PROJECTS_A_HOSTS_0" to "a.localhost",
            "SKELETON_PROJECTS_A_SCHEMA" to "a",
            "SKELETON_PROJECTS_A_DATASOURCE_POOLMAX" to "5",
            "SKELETON_PROJECTS_A_CONFIG_DEMO_SECRET" to "from-env-secret",
            "SKELETON_PROJECTS_A_CONFIG_DEMO_LINKBASEURL" to "https://a.example.com",   // 하이픈 키(link-base-url)는 환경변수에서 하이픈 없이 쓴다
            "SKELETON_PROJECTS_A_CONFIG_DEMO_SEEDS_0_EMAIL" to "seed@example.com",
        )
        val env = org.springframework.core.env.StandardEnvironment()
        env.propertySources.addFirst(org.springframework.core.env.SystemEnvironmentPropertySource("test-systemEnvironment", envVars))
        val registry = ProjectRegistry.from(env, ProjectConfigKeys.SUPPORTED + "demo.")
        val a = registry.projects.single()
        assertEquals(listOf("a.localhost"), a.hosts)
        assertEquals("a", a.schema)
        assertEquals(5, a.datasource.poolMax)
        val bound = registry.bind(a, "skeleton.demo", Mailish::class.java)
        assertEquals(Mailish("https://a.example.com", "from-env-secret", listOf(Mailish.Seed("seed@example.com"))), bound)
        assertEquals("https://a.example.com", registry.bindOwn(a, "skeleton.demo", Mailish::class.java).linkBaseUrl)
    }
}
