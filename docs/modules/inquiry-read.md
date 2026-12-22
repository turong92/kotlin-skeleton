# inquiry-read

문의의 읽기 부품 — 모델(`Inquiry` …)과 읽기 포트 `InquiryAdminReader`, 그 JDBC 구현. 다른 프로세스(통합 어드민)가 앱 DB 를 직접 읽을 때 이것만 더한다. 공개 컨트롤러 · 저장소 · 마이그레이션은 들어 있지 않고 select 만 해서 읽기 전용 DB 계정으로 돈다. `inquiry` 를 쓰면 함께 온다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:inquiry-read"))` |
| 함께 오는 모듈 | 없음 |
| 컴파일 전용 | `persistence-jdbc` |
| 설정 접두사 | 없음 |
| 기본 동작 | 조건부 — `DataSource` 와 `persistence-jdbc` 가 있으면 `InquiryAdminReader` 가 선다. 없으면 모델 타입만 |
| 부팅에 필요한 것 | 읽기를 쓰려면 `DataSource` 와 `db-*` 모듈 하나, `inquiry-jdbc` 마이그레이션이 적용된 DB(적용은 그 앱이 한다) |
| 교체 지점 | `InquiryAdminReader` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/inquiry-read/src/test` |

자세히: [inquiry](inquiry.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
