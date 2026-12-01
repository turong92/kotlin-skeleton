package dev.sumin.skeleton.catalog.web

import dev.sumin.skeleton.catalog.CatalogAdmin
import dev.sumin.skeleton.catalog.FakeCatalogStore
import dev.sumin.skeleton.catalog.PriceInput
import dev.sumin.skeleton.catalog.ProductInput
import dev.sumin.skeleton.catalog.TEXTS
import dev.sumin.skeleton.catalogtest.CatalogTestBeans
import dev.sumin.skeleton.catalogtest.CatalogWebTestApplication
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import kotlin.test.Test

/** 공개 읽기: 나라로 통화가 갈린다(KR → KRW, 그 밖 → USD), 개인 캐시 60초 + Vary, 꺼짐 404, 잘못된 kind 400. */
@SpringBootTest(classes = [CatalogWebTestApplication::class], properties = ["skeleton.catalog.http.enabled=true"])
@AutoConfigureMockMvc
@Import(CatalogTestBeans::class)
class CatalogControllerTest {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var admin: CatalogAdmin
    @Autowired lateinit var store: FakeCatalogStore

    @BeforeEach
    fun seed() {
        store.products.clear()
        store.prices.clear()
        admin.createProduct("seed", ProductInput("basic", "SUBSCRIPTION", 1, highlighted = true, texts = TEXTS))
        admin.addPrice("seed", "basic", PriceInput("basic", "P1M", 3_900, "KRW"))
        admin.addPrice("seed", "basic", PriceInput("basic-yearly", "P1Y", 39_000, "KRW"))
        admin.addPrice("seed", "basic", PriceInput("basic-usd", "P1M", 300, "USD"))
        admin.createProduct("seed", ProductInput("sticker", "ONE_TIME", null, sortOrder = 1, texts = TEXTS))
        admin.addPrice("seed", "sticker", PriceInput("sticker-usd", null, 200, "USD"))
    }

    @Test
    fun `a Korean visitor sees the KRW prices and an American one the USD prices, anonymously, with the request currency in the body`() {
        mvc.perform(get("/api/v1/catalog/products").header("CF-IPCountry", "KR")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.currency").value("KRW"))
            .andExpect(jsonPath("$.value.products.length()").value(1))
            .andExpect(jsonPath("$.value.products[0].code").value("basic"))
            .andExpect(jsonPath("$.value.products[0].kind").value("SUBSCRIPTION"))
            .andExpect(jsonPath("$.value.products[0].level").value(1))
            .andExpect(jsonPath("$.value.products[0].highlighted").value(true))
            .andExpect(jsonPath("$.value.products[0].texts.ko.name").value("베이직"))
            .andExpect(jsonPath("$.value.products[0].texts.en.description").value("The basics"))
            .andExpect(jsonPath("$.value.products[0].prices.length()").value(2))
            .andExpect(jsonPath("$.value.products[0].prices[0].code").value("basic"))
            .andExpect(jsonPath("$.value.products[0].prices[0].period").value("P1M"))
            .andExpect(jsonPath("$.value.products[0].prices[0].amount").value(3_900))
            .andExpect(jsonPath("$.value.products[0].prices[0].currency").value("KRW"))
            .andExpect(jsonPath("$.value.products[0].prices[0].compareAtAmount").value(null as Any?))
            .andExpect(jsonPath("$.value.products[0].prices[1].code").value("basic-yearly"))

        mvc.perform(get("/api/v1/catalog/products").header("CF-IPCountry", "US")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.currency").value("USD"))
            .andExpect(jsonPath("$.value.products.length()").value(2))
            .andExpect(jsonPath("$.value.products[0].prices[0].code").value("basic-usd"))
            .andExpect(jsonPath("$.value.products[1].prices[0].amount").value(200))
    }

    @Test
    fun `with the local switch on the answer is a private cache for sixty seconds that varies by the country header and by the dev header`() {
        mvc.perform(get("/api/v1/catalog/products").header("CF-IPCountry", "KR")).andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", "max-age=60, private"))
            .andExpect(header().string("Vary", "CF-IPCountry, X-Dev-Country"))
    }

    @Test
    fun `the local switch lets a request look at the other currency, and the browser cannot pick a currency any other way`() {
        mvc.perform(get("/api/v1/catalog/products").header("CF-IPCountry", "KR").header("X-Dev-Country", "US")).andExpect(jsonPath("$.value.currency").value("USD"))
        mvc.perform(get("/api/v1/catalog/products?currency=USD").header("CF-IPCountry", "KR")).andExpect(jsonPath("$.value.currency").value("KRW"))
    }

    @Test
    fun `the kind filter narrows the products and a bad kind is a 400`() {
        mvc.perform(get("/api/v1/catalog/products?kind=ONE_TIME").header("CF-IPCountry", "US")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.products.length()").value(1)).andExpect(jsonPath("$.value.products[0].code").value("sticker"))
        mvc.perform(get("/api/v1/catalog/products?kind=nonsense")).andExpect(status().isBadRequest)
    }
}

/** 기본은 꺼짐 - 경로가 없어 404 (공개 읽기도 운영자 경로도) */
@SpringBootTest(classes = [CatalogWebTestApplication::class])
@AutoConfigureMockMvc
@Import(CatalogTestBeans::class)
class CatalogDisabledTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `without the switches the public read and the operator paths are 404`() {
        mvc.perform(get("/api/v1/catalog/products")).andExpect(status().isNotFound)
        mvc.perform(get("/api/v1/admin/catalog/products")).andExpect(status().isNotFound)
    }
}

/** 로컬 스위치가 꺼진 조립 - 개발용 헤더는 읽히지 않고 Vary 에도 오르지 않는다 */
@SpringBootTest(classes = [CatalogWebTestApplication::class], properties = ["skeleton.catalog.http.enabled=true", "catalogtest.dev-switch=false"])
@AutoConfigureMockMvc
@Import(CatalogTestBeans::class)
class CatalogNoDevSwitchTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `without the switch the dev header changes nothing and is not in Vary`() {
        mvc.perform(get("/api/v1/catalog/products").header("CF-IPCountry", "KR").header("X-Dev-Country", "US")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.currency").value("KRW"))
            .andExpect(header().string("Vary", "CF-IPCountry"))
            .andExpect(header().string("Cache-Control", "max-age=60, private"))
    }
}

/** Cloudflare 가 아닌 엣지 - edge-secret 의 나라 헤더 이름을 바꾸면 통화도 `Vary` 도 그 헤더를 따른다 */
@SpringBootTest(
    classes = [CatalogWebTestApplication::class],
    properties = ["skeleton.catalog.http.enabled=true", "catalogtest.dev-switch=false", "catalogtest.edge-country-header=X-Client-Country"],
)
@AutoConfigureMockMvc
@Import(CatalogTestBeans::class)
class CatalogEdgeCountryHeaderTest {
    @Autowired lateinit var mvc: MockMvc

    @Test
    fun `the configured country header decides the currency and is the Vary header`() {
        mvc.perform(get("/api/v1/catalog/products").header("X-Edge-Auth", CatalogTestBeans.EDGE_SECRET).header("X-Client-Country", "KR")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.currency").value("KRW"))
            .andExpect(header().string("Vary", "X-Client-Country"))
        // CF 이름은 읽지 않는다 - 나라를 모르니 기본 결제사(Paddle) → USD
        mvc.perform(get("/api/v1/catalog/products").header("X-Edge-Auth", CatalogTestBeans.EDGE_SECRET).header("CF-IPCountry", "KR")).andExpect(status().isOk)
            .andExpect(jsonPath("$.value.currency").value("USD"))
    }
}
