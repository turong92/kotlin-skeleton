# follow-jdbc

`follow` 의 저장소 포트 `FollowStore` 를 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.follow.enabled=true` 인 앱에서만 선다.**
표는 `follows` 하나다. 기본 키 `(account_id, kind, target_id)` 가 같은 팔로우를 한 줄로 지킨다 — 동시에 여럿이 와도 먼저 든 줄이 남는다. 색인은 `(kind, target_id, alert_on, account_id)`(알림 받을 사람 · 수)와 `(account_id, kind, created_at, target_id)`(내 목록). MySQL 에서 id 는 대소문자를 구분한다(`utf8mb4_bin`). `removeTarget` 은 팔로우한 계정을 500개씩 읽어 기본 키로, 계정 id 순서로 지운다 — 취소 · 알림 · 탈퇴와 잠그는 순서가 같다(부르는 법: [follow](follow.md)).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:follow-jdbc"))` |
| 함께 오는 모듈 | `follow`, `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | 없음 (설정은 `follow` 에서 정한다) |
| 기본 동작 | 조건부. `skeleton.follow.enabled=true` 이고 `DataSource` · `db-*` 모듈이 있으면 저장소가 선다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JdbcFollowStore` |
| 마이그레이션 | `modules/follow-jdbc/src/main/resources/db/migration/postgresql`, `modules/follow-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | `@skeleton/follow` |
| 테스트 | `modules/follow-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

자세히: [follow](follow.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
