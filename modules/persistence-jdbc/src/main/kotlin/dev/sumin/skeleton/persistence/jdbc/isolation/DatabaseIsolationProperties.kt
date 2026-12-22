package dev.sumin.skeleton.persistence.jdbc.isolation

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("skeleton.persistence-jdbc.isolation")
data class DatabaseIsolationProperties(
    /** DB 때문에 못 한 요청만 503 */
    val enabled: Boolean = false,
    /** GET/HEAD 컨트롤러를 읽기 전용 트랜잭션으로 (`enabled` 일 때) */
    val readOnlyGet: Boolean = false,
)
