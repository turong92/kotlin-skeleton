package dev.sumin.skeleton.common.project

import java.time.Duration

/**
 * 한 프로세스 안의 서비스 하나(프로젝트). 부품(빈)은 프로젝트 수와 상관없이 한 벌이고, 프로젝트마다 다른 것은 이 값 — 도메인 · DB 스키마 · 덮어쓸 설정 — 뿐이다.
 * 설정은 `skeleton.projects.<id>` 에 적는다 ([ProjectRegistry]). 목록이 비어 있으면 프로젝트라는 개념이 없고 앱은 지금까지처럼 서비스 하나다.
 */
data class Project(
    val id: String,
    /** 이 프로젝트의 도메인들 (소문자, 포트 없음). 요청의 Host 로 프로젝트를 정한다 — 경로 모드([ProjectRouting.PATH])에서는 비워도 된다 */
    val hosts: List<String>,
    /** DB 스키마 (MySQL 에서는 데이터베이스) 이름 — 프로젝트마다 하나, 겹치지 않는다 */
    val schema: String,
    val datasource: ProjectDatasource,
    /** `skeleton.` 아래 키 → 값. 공통 `skeleton.*` 위에 덮어 같은 properties 클래스로 바인딩한다 ([ProjectRegistry.bind]) */
    val config: Map<String, String>,
    /** `closed` 면 서비스를 끝낸 프로젝트 — 도메인은 503 으로 답하고 DB 풀 · 마이그레이션 · 개수 계산에서 빠진다 */
    val status: ProjectStatus = ProjectStatus.ACTIVE,
) {
    val closed: Boolean get() = status == ProjectStatus.CLOSED
}

enum class ProjectStatus { ACTIVE, CLOSED }

/**
 * 프로젝트의 DB 연결 — 비워 두면(null) 공통 `spring.datasource.*` 를 쓴다 (프로젝트별 DB 계정을 주면 자기 스키마 밖은 DB 가 막는다).
 * [url] 을 주면 그 프로젝트만 다른 DB 서버에 붙는다(같은 방언이어야 한다).
 */
data class ProjectDatasource(
    val username: String? = null,
    val password: String? = null,
    /** 이 프로젝트 연결 풀의 최대 연결 수. 안 쓰는 프로젝트는 연결 0개이고, 프로젝트가 여럿이라 기본을 작게 둔다 */
    val poolMax: Int = DEFAULT_POOL_MAX,
    /** 이 프로젝트의 JDBC URL — 비우면 공통 `spring.datasource.url` */
    val url: String? = null,
    /** 풀이 연결을 기다리는 시간 (Hikari `connectionTimeout`, 250ms 이상). 비우면 공통 `spring.datasource.hikari.*` 값 */
    val connectTimeout: Duration? = null,
    /** 문장 하나의 제한 시간 — 풀이 내주는 연결의 문장마다 쿼리 제한을 건다(초 단위로 올림). 비우면 제한 없음 */
    val statementTimeout: Duration? = null,
    /** 풀이 놀려 두는 연결 수. 기본 0 */
    val minIdle: Int = 0,
    /** 놀던 연결을 끊는 시간 (Hikari `idleTimeout`, 10초 이상). 비우면 공통 값 */
    val idleTimeout: Duration? = null,
) {
    companion object {
        const val DEFAULT_POOL_MAX = 3
    }
}

/** 요청의 프로젝트를 정하는 방식 — `skeleton.project-routing.mode`. 기본 [HOST] */
enum class ProjectRouting {
    /** 요청의 Host 로 */
    HOST,

    /** 경로 접두사 `/apps/{id}` 로 — 접두사는 떼고 앱에는 그 뒤 경로가 닿는다. `hosts` 는 비워도 된다 */
    PATH,
}
