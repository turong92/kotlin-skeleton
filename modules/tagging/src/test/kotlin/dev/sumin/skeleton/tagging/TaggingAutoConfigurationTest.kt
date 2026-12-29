package dev.sumin.skeleton.tagging

import dev.sumin.skeleton.common.web.PublicEndpointContributor
import dev.sumin.skeleton.common.web.PublicEndpointRegistry
import dev.sumin.skeleton.common.web.WebProperties
import dev.sumin.skeleton.tagging.web.TagController
import dev.sumin.skeleton.tagging.web.TaggingWebAutoConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner

/** 꺼짐이 기본 · 켰는데 빠진 것이 있으면 어느 자리인지 말하고 멈춘다 · 공개 여부는 설정 */
class TaggingAutoConfigurationTest {
    private val runner = WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(TaggingAutoConfiguration::class.java, TaggingWebAutoConfiguration::class.java))
    private val withStore = runner.withBean(TagStore::class.java, { MemoryTagStore() })
    private val article = arrayOf(
        "skeleton.tagging.enabled=true",
        "skeleton.tagging.kinds.article.max-per-target=2",
        "skeleton.tagging.kinds.article.groups[0].code=topic",
        "skeleton.tagging.kinds.article.groups[0].label=Topic",
        "skeleton.tagging.kinds.article.groups[0].tags[0].code=travel",
        "skeleton.tagging.kinds.article.groups[0].tags[0].label=Travel",
    )

    private fun failure(vararg properties: String): String {
        var message = ""
        withStore.withPropertyValues(*properties).run { ctx ->
            message = generateSequence(assertNotNull(ctx.startupFailure)) { it.cause }.joinToString("\n") { it.message.orEmpty() }
        }
        return message
    }

    @Test
    fun `off by default - no beans and no path`() {
        withStore.run { ctx ->
            assertEquals(null, ctx.startupFailure)
            assertTrue(ctx.getBeansOfType(ContentTags::class.java).isEmpty())
            assertTrue(ctx.getBeansOfType(TagController::class.java).isEmpty())
            assertTrue(ctx.getBeansOfType(PublicEndpointContributor::class.java).isEmpty())
        }
    }

    @Test
    fun `without a store it says which module to add`() {
        runner.withPropertyValues(*article).run { ctx ->
            assertTrue(generateSequence(assertNotNull(ctx.startupFailure)) { it.cause }.any { "tagging-jdbc" in it.message.orEmpty() })
        }
    }

    @Test
    fun `the list is public only when the app says so`() {
        withStore.withPropertyValues(*article).run { ctx ->
            assertNotNull(ctx.getBean(TagController::class.java))
            assertTrue(ctx.getBeansOfType(PublicEndpointContributor::class.java).isEmpty())
        }
        withStore.withPropertyValues(*article, "skeleton.tagging.http.public-endpoint=true").run { ctx ->
            val opened = PublicEndpointRegistry.from(WebProperties(), ctx.getBeansOfType(PublicEndpointContributor::class.java).values)
                .methodSpecificEndpoints.filter { "tags" in it.pattern }
            assertEquals(listOf("GET /api/v1/tags/*"), opened.map { "${it.method} ${it.pattern}" })
        }
    }

    @Test
    fun `a kind with a dot binds with brackets`() {
        withStore.withPropertyValues(*article.map { it.replace("kinds.article", "kinds[travel.guide]") }.toTypedArray()).run { ctx ->
            assertEquals("topic", ctx.getBean(ContentTags::class.java).groups("travel.guide")!!.single().code)
        }
    }

    @Test
    fun `missing values name their place`() {
        assertTrue("skeleton.tagging.kinds" in failure("skeleton.tagging.enabled=true"))
        assertTrue("skeleton.tagging.kinds.article.max-per-target" in failure(*article.filterNot { "max-per" in it }.toTypedArray()))
        assertTrue("skeleton.tagging.kinds.article.max-per-target" in failure(*article, "skeleton.tagging.kinds.article.max-per-target=0"))
        assertTrue("skeleton.tagging.kinds.article.groups" in failure(*article.take(2).toTypedArray()))
        assertTrue("skeleton.tagging.kinds.article.groups[0].tags" in failure(*article.take(4).toTypedArray()))
        assertTrue("skeleton.tagging.kinds.article.groups[0].label" in failure(*article.filterNot { it.endsWith("=Topic") }.toTypedArray()))
        assertTrue("skeleton.tagging.kinds.article.groups[0].tags[0].code" in failure(*article.filterNot { it.endsWith("=travel") }.toTypedArray()))
    }

    @Test
    fun `malformed and repeated codes name their place`() {
        val second = "skeleton.tagging.kinds.article.groups[1]"
        assertTrue("groups[0].tags[0].code" in failure(*article, "skeleton.tagging.kinds.article.groups[0].tags[0].code=Has Space"))
        assertTrue("groups[0].tags[0].label" in failure(*article, "skeleton.tagging.kinds.article.groups[0].tags[0].label=${"x".repeat(41)}"))
        val repeatedTag = failure(*article, "$second.code=mood", "$second.label=Mood", "$second.tags[0].code=travel", "$second.tags[0].label=Again")
        assertTrue("groups[1].tags[0].code" in repeatedTag && "travel" in repeatedTag, repeatedTag)
        assertTrue("groups[1].code" in failure(*article, "$second.code=topic", "$second.label=T", "$second.tags[0].code=calm", "$second.tags[0].label=Calm"))
        assertTrue("Bad Kind" in failure(*article.map { it.replace("kinds.article", "kinds[Bad Kind]") }.toTypedArray()))
    }
}
