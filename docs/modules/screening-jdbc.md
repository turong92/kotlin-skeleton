# screening-jdbc

`screening` 의 저장소 포트 `ScreeningStore` 를 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.screening.enabled=true` 인 앱에서만 선다** — 꺼진 앱은 이 모듈이 없는 앱과 같다.
표 셋: `screening_terms`(`kind` + `normalized` 기본 키, 원문 `term`), `screening_stats`(`stat_day` + `kind` + `term` 기본 키, `hits`), `screening_rejections`(`id`, `ref`, `terms`, `created_at`; 인덱스 `(created_at desc, id desc)` 로 최신순 키셋 커서). 횟수는 「없으면 0 으로 넣고(두 방언 공통 insert-ignore) 이어서 하나 올린다」라 하루의 첫 두 요청이 겹쳐도 횟수를 잃지 않는다. MySQL 은 종류 · 정규화형 · 통계의 말 열을 `utf8mb4_bin` 으로 두어 대소문자 · 악센트를 같게 보지 않는다. 사전 변경과 운영 기록은 한 트랜잭션이다. 시각은 PostgreSQL `timestamptz` · MySQL `datetime(6)`(UTC). 사용자 데이터는 없다(`ref` 는 앱이 정한 글 번호 같은 값) — 계정 지우기 대상이 아니다. 어드민 서버가 같은 DB 의 `screening_terms` 를 고쳐도 되고, 앱은 `screening.reload()` 로 따라온다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:screening-jdbc"))` |
| 함께 오는 모듈 | `screening`, `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | 없음 (설정은 `screening` 에서 정한다) |
| 기본 동작 | 조건부. `skeleton.screening.enabled=true` 이고 `DataSource` · `db-*` 모듈이 있으면 저장소가 선다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JdbcScreeningStore` |
| 마이그레이션 | `modules/screening-jdbc/src/main/resources/db/migration/postgresql`, `modules/screening-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | 없음 |
| 테스트 | `modules/screening-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

자세히: [screening](screening.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
