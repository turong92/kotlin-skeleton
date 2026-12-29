package dev.sumin.skeleton.tagging

import dev.sumin.skeleton.common.FieldValidationException
import dev.sumin.skeleton.common.GlobalExceptionHandler
import dev.sumin.skeleton.common.time.TimeProvider
import dev.sumin.skeleton.tagging.web.TagController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/** 목록에 있는 것만 · 목록에 적은 순서로 · 상한까지 */
class ContentTagsTest {
    private val store = MemoryTagStore()
    private val tags = ContentTags(
        store,
        TaggingProperties(
            enabled = true,
            kinds = mapOf(
                "article" to TaggingProperties.Kind(
                    maxPerTarget = 2,
                    groups = listOf(
                        TaggingProperties.Group("topic", "Topic", listOf(TaggingProperties.Item("travel", "Travel"), TaggingProperties.Item("food", "Food"))),
                        TaggingProperties.Group("mood", "Mood", listOf(TaggingProperties.Item("calm", "Calm"))),
                    ),
                ),
            ),
        ),
        TimeProvider.systemUtc(),
    )
    private val mvc = MockMvcBuilders.standaloneSetup(TagController(tags)).setControllerAdvice(GlobalExceptionHandler()).build()

    @Test
    fun `replaces the whole list, drops repeats and answers in catalog order`() {
        assertEquals(listOf("travel", "calm"), tags.replace("article", "1", listOf("calm", "travel", "calm")).map { it.code })
        assertEquals(listOf(Tag("food", "Food")), tags.replace("article", "1", listOf("food")))
        assertEquals(listOf("food"), tags.of("article", "1").map { it.code })
        tags.remove("article", "1")
        assertEquals(emptyList(), tags.of("article", "1"))
    }

    @Test
    fun `refuses unknown codes and too many tags and keeps what was there`() {
        tags.replace("article", "1", listOf("food"))
        assertEquals("tags", assertFailsWith<FieldValidationException> { tags.replace("article", "1", listOf("nope")) }.field)
        assertEquals("tags", assertFailsWith<FieldValidationException> { tags.replace("article", "1", listOf("travel", "food", "calm")) }.field)
        assertEquals(listOf("food"), tags.of("article", "1").map { it.code })
    }

    @Test
    fun `codes no longer in the list are left out everywhere`() {
        store.rows["1"] = setOf("retired", "calm")
        store.rows["2"] = setOf("retired")
        assertEquals(mapOf("1" to listOf(Tag("calm", "Calm")), "2" to emptyList(), "3" to emptyList()), tags.of("article", listOf("1", "2", "3")))
        assertEquals(emptyList(), tags.targets("article", "retired", null, 10))
        assertEquals(mapOf("travel" to 0L, "food" to 0L, "calm" to 1L), tags.counts("article"))
    }

    @Test
    fun `an app mistake is not a user error`() {
        assertFailsWith<IllegalArgumentException> { tags.of("photo", "1") }
        assertFailsWith<IllegalArgumentException> { tags.replace("article", "x".repeat(129), emptyList()) }
        assertFailsWith<IllegalArgumentException> { tags.targets("article", "calm", null, 0) }
    }

    @Test
    fun `http shows the list in order, 404 for an unknown kind and no way to write`() {
        mvc.perform(get("/api/v1/tags/article")).andExpect(status().isOk)
            .andExpect(jsonPath("$.values.length()").value(2))
            .andExpect(jsonPath("$.values[0].code").value("topic")).andExpect(jsonPath("$.values[0].label").value("Topic"))
            .andExpect(jsonPath("$.values[0].tags[1].code").value("food")).andExpect(jsonPath("$.values[1].tags[0].label").value("Calm"))
        mvc.perform(get("/api/v1/tags/photo")).andExpect(status().isNotFound)
        mvc.perform(post("/api/v1/tags/article")).andExpect(status().isMethodNotAllowed)
    }
}
