# user-block-jdbc

`user-block` 의 저장소 포트 `UserBlockStore` 를 JDBC(PostgreSQL · MySQL)로 구현한다. **`skeleton.user-block.enabled=true` 인 앱에서만 선다.**
표 하나 `user_blocks`: 차단한 계정 · 차단한 공개 작성자 id(둘이 unique) · 탈퇴 정리용 계정 id(색인). 같은 차단이 동시에 들어와도 한 줄이다. MySQL 에서 id 들은 대소문자를 구분한다(`utf8mb4_bin`).
작성자 프로필(`author-profile`)을 나중에 켜면 계정 id 로 저장된 옛 차단(두 id 가 같은 줄)을 그 계정의 첫 프로필 id 로 옮긴다(`AuthorAdoptionListener`, 이름 `user-block`). 새 id 를 이미 차단한 사람의 옛 줄은 지워 한 줄만 남긴다. 다시 불러도 같다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:user-block-jdbc"))` |
| 함께 오는 모듈 | `user-block`, `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | 없음 (설정은 `user-block` 에서 정한다) |
| 기본 동작 | 조건부. `skeleton.user-block.enabled=true` 이고 `DataSource` · `db-*` 모듈이 있으면 저장소가 선다. |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JdbcUserBlockStore`, 넘겨받기 고리는 빈 이름 `userBlockAuthorAdoptionListener` |
| 마이그레이션 | `modules/user-block-jdbc/src/main/resources/db/migration/postgresql`, `modules/user-block-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | 없음 |
| 테스트 | `modules/user-block-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

자세히: [user-block](user-block.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
