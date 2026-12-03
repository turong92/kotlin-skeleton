# moderation-jdbc

`moderation` 의 저장소 포트 `ModerationStore` 와 일 포트 `ModerationTasks` 를 JDBC(PostgreSQL · MySQL)와 `job-queue-jdbc` 로 구현한다. **`skeleton.moderation.enabled=true` 인 앱에서만 선다.**
표 둘: `moderation_targets`(`(target_kind, target_id)` 기본 키 — 상태 · 숨긴 주체 · 되살림 가능 여부 · 다시 세기 시작 시각)와 `moderation_reports`(신고자당 한 줄 unique, 세는 여부, 사본, 처리 결과). 대상 행을 `FOR UPDATE` 로 잡고 시작해 같은 대상의 동시 신고가 한 줄로 선다. 대기열은 열린 신고만 읽으므로 PostgreSQL 부분 인덱스(`where resolution is null`) · MySQL `(resolution, target_kind, target_id)` 인덱스를 탄다. 상태가 바뀌면 같은 트랜잭션에 `moderation.changed` 일을 넣는다(본문은 id 만). 시각은 PostgreSQL `timestamptz` · MySQL `datetime(6)`(UTC).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:moderation-jdbc"))` |
| 함께 오는 모듈 | `moderation`, `platform`, `persistence-jdbc`, `job-queue-jdbc`, `json` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | 없음 (설정은 `moderation` 에서 정한다) |
| 기본 동작 | 조건부. `skeleton.moderation.enabled=true` 이고 `DataSource` · `db-*` 모듈 · `job-queue-jdbc` 가 있으면 저장소가 선다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 켜진 `job-queue-jdbc`, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JdbcModerationStore`, `JdbcModerationTasks` |
| 마이그레이션 | `modules/moderation-jdbc/src/main/resources/db/migration/postgresql`, `modules/moderation-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | 없음 |
| 테스트 | `modules/moderation-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

자세히: [moderation](moderation.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
