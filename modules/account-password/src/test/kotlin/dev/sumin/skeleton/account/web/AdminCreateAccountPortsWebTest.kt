package dev.sumin.skeleton.account.web

import dev.sumin.skeleton.account.PasswordCredentials
import dev.sumin.skeleton.account.PasswordRules
import dev.sumin.skeleton.account.password.PasswordHasher
import dev.sumin.skeleton.account.password.PasswordPolicy
import dev.sumin.skeleton.accounttest.AccountTestBeans
import dev.sumin.skeleton.accounttest.AccountWebTestApplication
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import

private const val BASE_1 = "skeleton.account.mail.link-base-url=https://app.example.com"
private const val BASE_2 = "skeleton.account.password.bcrypt-strength=4"

/** 이 모듈의 해시 · 정책 빈이 `account` 의 두 포트다 — 기본 구성에서는 공개 경로와 운영자 계정 만들기가 둘 다 있다 */
@SpringBootTest(
    classes = [AccountWebTestApplication::class],
    properties = [BASE_1, BASE_2, "skeleton.account.admin.enabled=true"],
)
@Import(AccountTestBeans::class)
class AdminCreateAccountPortsTest {
    @Autowired lateinit var ctx: ApplicationContext

    @Test
    fun `the module's hasher and policy are the two ports, and the default keeps the public sign-up path`() {
        assertSame(ctx.getBean(PasswordHasher::class.java), ctx.getBean(PasswordCredentials::class.java))
        assertSame(ctx.getBean(PasswordPolicy::class.java), ctx.getBean(PasswordRules::class.java))
        assertTrue(ctx.getBeansOfType(AdminCreateAccountController::class.java).isNotEmpty())
        assertTrue(ctx.getBeansOfType(AccountPasswordPublicController::class.java).isNotEmpty())
    }
}

/** 공개 경로를 끈 구성(`password.http-enabled=false`) — 가입 · 찾기 · 재설정 컨트롤러는 없고, 포트는 그대로라 운영자 계정 만들기는 열린다 */
@SpringBootTest(
    classes = [AccountWebTestApplication::class],
    properties = [BASE_1, BASE_2, "skeleton.account.admin.enabled=true", "skeleton.account.password.http-enabled=false"],
)
@Import(AccountTestBeans::class)
class AdminCreateAccountPortsOnlyTest {
    @Autowired lateinit var ctx: ApplicationContext

    @Test
    fun `sign-up methods do not advertise a password sign-up the closed public path cannot serve`() {
        val view = ctx.getBean(AuthMethodsController::class.java).methods().body!!.value
        assertFalse(view.signUp.password)
    }

    @Test
    fun `no public password controller, but both ports and the admin create controller are there`() {
        assertTrue(ctx.getBeansOfType(AccountPasswordPublicController::class.java).isEmpty())
        assertTrue(ctx.getBeansOfType(AccountPasswordController::class.java).isEmpty())
        assertSame(ctx.getBean(PasswordHasher::class.java), ctx.getBean(PasswordCredentials::class.java))
        assertSame(ctx.getBean(PasswordPolicy::class.java), ctx.getBean(PasswordRules::class.java))
        assertTrue(ctx.getBeansOfType(AdminCreateAccountController::class.java).isNotEmpty())
    }
}
