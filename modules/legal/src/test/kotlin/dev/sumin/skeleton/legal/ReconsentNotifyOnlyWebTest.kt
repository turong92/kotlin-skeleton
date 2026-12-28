package dev.sumin.skeleton.legal

import dev.sumin.skeleton.legaltest.LegalWebFakes
import dev.sumin.skeleton.legaltest.LegalWebTestApplication
import java.time.Instant
import kotlin.test.Test
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** `reconsent.block-outdated=false` — 옛 판에 동의한 채인 사람은 필터를 지나가고, 처음인 사람은 그대로 막힌다 */
@SpringBootTest(
    classes = [LegalWebTestApplication::class],
    properties = [
        "skeleton.legal.location=classpath:legal-web/", "skeleton.legal.facts.company-name=ACME", "skeleton.legal.facts.contact-email=a@b.c",
        "skeleton.legal.reconsent.enabled=true", "skeleton.legal.reconsent.block-outdated=false",
    ],
)
@AutoConfigureMockMvc
@Import(LegalWebFakes::class)
class ReconsentNotifyOnlyWebTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var store: FakeConsentStore
    @Autowired lateinit var clock: MutableClock

    private val user = TestingAuthenticationToken("acc_user", "n/a", "ROLE_USER")

    @BeforeEach
    fun reset() {
        store.rows.clear()
    }

    @Test
    fun `an account on the old version passes the filter and sees OUTDATED, one that never agreed is still blocked`() {
        clock.now = Instant.parse("2026-09-30T00:00:00Z")
        call(get("/api/v1/things")).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("LEGAL.RECONSENT_REQUIRED"))
        mvc.perform(
            post("/api/v1/legal/consents").principal(user).contentType(MediaType.APPLICATION_JSON)
                .content("""{"consents":[{"type":"terms","version":"v1"},{"type":"privacy","version":"v1"}]}"""),
        ).andExpect(status().isOk)

        clock.now = Instant.parse("2026-10-07T00:00:00Z")   // v2 took effect on 10-01, no grace
        call(get("/api/v1/things")).andExpect(status().isOk)
        call(get("/api/v1/legal/consents/me")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.blocked").value(false))
            .andExpect(jsonPath("$.value.items[?(@.type=='terms')].state").value("OUTDATED"))
    }

    private fun call(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) = mvc.perform(builder.principal(user))
}
