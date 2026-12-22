# persistence-jdbc

Spring Data JDBC 엔티티의 audit 타임스탬프 콜백과, DB 방언 전략 `SqlDialect` · 연결한 DB 와 방언이 맞는지 보는 `SqlDialectVerifier` 를 준다.
방언 구현은 `db-postgresql` / `db-mysql` 이 하나만 제공한다.
시작할 때 DB 에 못 닿으면(컨테이너가 아직 초기화 중 · `SPRING_DATASOURCE_URL` 틀림 · 망) `DatabaseUnavailableFailureAnalyzer` 가 스택 트레이스 대신 **host:port 와 가능한 원인**(비밀번호 · 사용자는 말하지 않는다)을 보여 준다.

**첫 연결 기다리기(선택, 기본 꺼짐)**: `skeleton.persistence-jdbc.startup-wait.enabled=true` 면 컨텍스트가 시작하기 전에 `spring.datasource.url` 로 첫 연결이 될 때까지 `interval`(1s) 간격으로 `timeout`(60s) 동안 다시 시도한다 — 앱이 막 만든 PostgreSQL 보다 먼저 떠도 재시작 없이 붙는다. 시간이 다 되면 위 메시지에 "기다렸다"가 붙어 기동이 실패한다. 잘못된 비밀번호처럼 기다려도 소용없는 실패는 바로 실패한다. 모듈은 끈 채가 기본이고 켜는 것은 앱의 선택이다(`apps/api` · `apps/sample` 이 켠다, `docs/deploy.md`).

**DB 장애 격리(선택, 기본 꺼짐)**: `skeleton.persistence-jdbc.isolation.enabled=true` 면 DB 때문에 못 한 요청만 503 으로 답한다 — `DATABASE.UNAVAILABLE`(연결 · 풀) · `DATABASE.STATEMENT_TIMEOUT` · `DATABASE.SCHEMA_BEHIND`(표 · 열 · 권한 없음, PostgreSQL · MySQL). 프로젝트 모드면 `data.projectId` 가 붙는다. 연결 · 문장 제한 시간과 작은 풀은 `skeleton.projects.<id>.datasource`([multi-project](../multi-project.md)), 기동 때 연결이 0 이어야 하면 `skeleton.project-accounts.verify-on-startup=false`.
`…isolation.read-only-get=true` 를 더하면 GET/HEAD 컨트롤러가 읽기 전용 트랜잭션 하나(연결 최대 하나) 안에서 돈다. 연결은 첫 SQL 에서 잡는다 — 켜면 `DataSource` 빈을 `LazyConnectionDataSourceProxy` 로 감싸므로, DB 를 안 쓰는 GET 은 DB 가 멈춰도 그대로 답하고 바깥 HTTP 만 부르는 GET 은 연결을 붙잡지 않는다(SQL 을 낸 뒤에 부르는 바깥 호출은 그 동안 연결을 쥔다). 기본 auto-commit 은 켜짐(Hikari 기본)으로 본다. 기본 격리 수준은 Hikari `transaction-isolation`, 없으면 url 로 본다(PostgreSQL READ_COMMITTED · MySQL REPEATABLE_READ — 서버에서 기본값을 바꿨다면 설정에 적는다). 둘 다 모르면(Hikari 가 아닌 풀 · 다른 url) 프록시가 연결해 알아내므로, DB 에 닿기 전에는 DB 를 안 쓰는 GET 도 기다린다. **쓰기가 있는 GET** 은 `@WithoutReadOnlyGet`(platform)을 붙인다 — 안 붙이면 500 이다. 스켈레톤 모듈은 **알려진 곳만** 붙였다(프로필 목록 · 초대 코드 · AdMob 콜백 · 글 상세의 조회 수 · 대기실 상태 · 이미지 줄을 만드는 사진 · 첨부 · 아바타 GET · `/account/me` · 영상 조각 목록 · 감사 기록을 남기는 운영자의 프로필–계정 연결 조회). 서비스 안쪽에서 쓰는 GET 은 앱이 붙인다 — 켜는 앱은 자기 GET 과 쓰는 모듈의 GET 을 시험으로 확인한다. GET 안에서 `REQUIRES_NEW` 를 쓰면 연결이 하나 더 필요하다. 함수형 라우트(`RouterFunction`)는 감싸지 않는다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:persistence-jdbc"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.persistence-jdbc.startup-wait` · `skeleton.persistence-jdbc.isolation` — [docs/config/modules/persistence-jdbc.yml](../config/modules/persistence-jdbc.yml) |
| 기본 동작 | 켜짐. 첫 연결 기다리기(`startup-wait.enabled`)와 DB 장애 격리(`isolation.enabled` · `isolation.read-only-get`)는 꺼짐. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나. |
| 교체 지점 | `JdbcAuditBeforeConvertCallback` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/persistence-jdbc/src/test` |

자세히: [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
