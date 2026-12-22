package dev.sumin.skeleton.adminrelay

import dev.sumin.skeleton.common.authz.AuthzAutoConfiguration
import dev.sumin.skeleton.common.authz.OperatorAccess
import dev.sumin.skeleton.common.authz.OperatorAuditLog
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.project.ProjectScoped
import java.time.Duration
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.util.unit.DataSize

/** 앱 api 하나. [baseUrl] · [serviceToken] 이 둘 다 있어야 켜진다(비면 404). [serviceToken] 은 받는 쪽 `skeleton.admin-service.token` 과 같은 값 */
@ConfigurationProperties("skeleton.admin-service-relay")
data class AdminServiceRelayProperties(
    var baseUrl: String = "",
    var serviceToken: String = "",
    var timeout: Duration = Duration.ofSeconds(30),
    var maxRequestBytes: DataSize = DataSize.ofMegabytes(1),
    var maxResponseBytes: DataSize = DataSize.ofMegabytes(5),
) {
    fun configured(): Boolean = baseUrl.isNotBlank() && serviceToken.isNotBlank()

    /** 토큰이 로그에 실리지 않게 가린다 */
    override fun toString(): String = "AdminServiceRelayProperties(baseUrl=$baseUrl, timeout=$timeout)"

    companion object {
        const val PREFIX = "skeleton.admin-service-relay"
    }
}

/** 프로젝트가 있으면 지금 프로젝트의 `config` 에 직접 적은 값만 읽는다 — 공통 값으로 내려가면 한 앱의 토큰이 다른 앱 주소로 갈 수 있다 */
internal fun projectProperties(registry: ProjectRegistry): () -> AdminServiceRelayProperties {
    val scoped = ProjectScoped { project -> registry.bindOwn(project, AdminServiceRelayProperties.PREFIX, AdminServiceRelayProperties::class.java) }
    return { scoped.get() }
}

@AutoConfiguration(after = [AuthzAutoConfiguration::class])
@EnableConfigurationProperties(AdminServiceRelayProperties::class)
class AdminServiceRelayAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    fun adminServiceRelay(
        properties: AdminServiceRelayProperties,
        projects: ObjectProvider<ProjectRegistry>,
        access: OperatorAccess,
        audit: OperatorAuditLog,
    ): AdminServiceRelay {
        val registry = projects.getIfAvailable()
        return AdminServiceRelay(if (registry == null) ({ properties }) else projectProperties(registry), access, audit)
    }
}
