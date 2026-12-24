package dev.sumin.skeleton.persistence.jdbc

import java.sql.ResultSet
import java.time.Instant

/**
 * DB 방언마다 달라지는 것만 담는 전략. 구현은 방언 모듈(`modules:db-postgresql`, `modules:db-mysql`)이 하나씩 제공하고,
 * 앱은 그중 하나만 끼운다. 기능 모듈은 이 인터페이스만 안다.
 *
 * 시각 규칙 (실측 2026-10-01, JVM Asia/Seoul): 두 DB 에 공통으로 맞는 바인딩 타입이 없다.
 * PG `timestamptz` 는 UTC `OffsetDateTime` 만 정확하고(UTC `LocalDateTime` 은 −9h, `Instant` 는 드라이버 거부),
 * MySQL `datetime(6)` 은 UTC `LocalDateTime` 만 원문이 UTC 로 남는다. 그래서 JdbcClient / NamedParameterJdbcTemplate 에
 * 시각을 넣을 때는 항상 [instantParam] 을, 꺼낼 때는 [readInstant] 를 쓴다.
 */
interface SqlDialect {
    /** Spring Boot `DatabaseDriver.id` 와 같은 값 — Flyway `{vendor}` 폴더 이름이기도 하다 (`postgresql`, `mysql`). */
    val vendor: String

    /** 이 DB 에서 "스키마" 가 데이터베이스인가 (MySQL). 프로젝트 풀이 스키마를 고르는 방법이 갈린다 — 아니면 JDBC schema(PostgreSQL search_path), 맞으면 catalog */
    val schemaIsDatabase: Boolean get() = false

    fun instantParam(value: Instant?): Any?

    fun readInstant(rs: ResultSet, column: String): Instant?

    /**
     * 충돌(기본 키 · 유니크)하면 아무것도 하지 않는 insert. 파라미터 이름은 칼럼 이름과 같다 (`:recipient_id`).
     * [conflictColumns] 가 비면 **어느 유니크 충돌이든** 무시한다 (PG 는 대상 없는 `on conflict do nothing`) - 기본 키 말고 유니크 색인이 따로 있어 어느 쪽에 걸릴지 모를 때.
     * 예외를 잡아 삼키는 방식은 PG 에서 트랜잭션 전체를 abort 시키므로 쓰지 않는다.
     * **돌려주는 갱신 행 수로 넣었는지 판정하지 않는다** — MySQL 구현(`on duplicate key update`)은 이미 있는 행에도 1 을 돌려준다 (실측, alert-jdbc).
     */
    fun insertIgnore(table: String, columns: List<String>, conflictColumns: List<String>): String

    /**
     * [insertIgnore] 를 [rows] 줄 한 문장으로. 충돌 규칙은 같고(충돌한 줄만 빠지고 나머지는 들어간다), 자리는 이름이 아니라 `?` 다 — 줄 × 칼럼 순서로 넣는다.
     * 줄마다 다른 이름을 붙이면 `NamedParameterJdbcTemplate` 의 SQL 캐시에 큰 문장이 줄 수마다 쌓인다 — `JdbcTemplate` 으로 바로 보낸다.
     * PostgreSQL 은 한 문장에 매개변수 65535개까지라 부르는 쪽이 나눈다.
     */
    fun insertIgnoreRows(table: String, columns: List<String>, conflictColumns: List<String>, rows: Int): String {
        require(rows >= 1) { "rows must be at least 1" }
        val single = insertIgnore(table, columns, conflictColumns)
        val named = "values (${columns.joinToString { ":$it" }})"
        check(named in single) { "${javaClass.name} must override insertIgnoreRows: its insertIgnore has no '$named'" }
        val row = columns.joinToString(prefix = "(", postfix = ")") { "?" }
        return single.replaceFirst(named, "values " + List(rows) { row }.joinToString())
    }
}
