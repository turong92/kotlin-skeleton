package dev.sumin.skeleton.ads.admob

import dev.sumin.skeleton.adstest.AdsFakes
import dev.sumin.skeleton.adstest.AdsTestApplication
import dev.sumin.skeleton.adstest.FakeKeySource
import dev.sumin.skeleton.adstest.callback
import dev.sumin.skeleton.adstest.newEcKeyPair
import dev.sumin.skeleton.adstest.signedQuery
import kotlin.test.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** 허용 광고 단위를 안 적은 서버 — 콘솔의 시험 호출도 200 으로 통과시키지 않는다(설정 누락이 가려지면 출시 뒤에야 안다) */
@SpringBootTest(classes = [AdsTestApplication::class], properties = ["skeleton.ads-admob.enabled=true"])
@AutoConfigureMockMvc
@Import(AdsFakes::class)
class AdmobSsvNoUnitsWebTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var source: FakeKeySource

    @Test
    fun `a signed verify-URL probe is 400 when no ad unit is allowed`() {
        val googleKey = newEcKeyPair()
        source.keys = mapOf("1" to googleKey.public)
        val query = signedQuery(callback(unit = "1234567890", user = null, tx = "123456789"), "1", googleKey)

        mvc.perform(get(java.net.URI.create("/api/v1/ads/admob/ssv?$query"))).andExpect(status().isBadRequest)
    }
}
