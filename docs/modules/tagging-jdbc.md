# tagging-jdbc

`tagging` 의 저장소 포트 `TagStore` 를 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.tagging.enabled=true` 인 앱에서만 선다.**
표 둘: `content_tags`(대상 하나에 태그마다 한 줄, 색인 `(kind, tag, target_id)`)와 `content_tag_targets`(같은 대상을 동시에 바꾸는 요청을 줄 세우는 잠금 줄, 대상마다 하나). 잠금 줄은 태그를 모두 지워도 남고, 태그를 단 적 없는 대상에 `remove` 를 불러도 한 줄 생긴다 — 지우면 그 틈에 온 요청끼리 줄이 갈린다. MySQL 에서 id 는 대소문자를 구분한다(`utf8mb4_bin`).
바꿀 때는 새 태그를 넣고 나서 나머지를 지운다. 그대로 남는 태그의 `created_at` 은 처음 단 때다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:tagging-jdbc"))` |
| 함께 오는 모듈 | `tagging`, `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | 없음 (설정은 `tagging` 에서 정한다) |
| 기본 동작 | 조건부. `skeleton.tagging.enabled=true` 이고 `DataSource` · `db-*` 모듈이 있으면 저장소가 선다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JdbcTagStore` |
| 마이그레이션 | `modules/tagging-jdbc/src/main/resources/db/migration/postgresql`, `modules/tagging-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | `@skeleton/tagging` |
| 테스트 | `modules/tagging-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

자세히: [tagging](tagging.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
