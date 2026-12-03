# screening

글을 올리기 전에 거르는 **사전 검사**. 사전은 종류(`kind`: 앱이 정한다 — 예 `block` · `crisis`) · 운영자가 쓴 원문 · 정규화형으로 DB 에 있고(어댑터 `screening-jdbc`), 검사는 메모리 사전으로 한다 — 요청마다 DB 를 치지 않는다. 사전을 고친 인스턴스는 곧바로 새 사전을 보고, 표를 직접 고친 쪽(다른 서버·어드민)은 **`screening.reload()`** 를 부르면 따라온다(앱은 깨울 때마다 부르면 된다). 읽는 동안 오류가 나면 직전 사전을 그대로 쓰고, 한 번도 못 읽었으면 빈 사전이라 DB 장애가 글쓰기를 막지 않는다(실패하면 열어 두는 방향).

**정규화** `ScreenText.normalize` — 호환 문자(전각 · 한글 호환 자모)를 정리하고 공백 · 구두점 · 한글 채움 문자를 걷어 자모를 음절로 다시 합친다. 검사(`check`)는 여기에 우회 표기(`ㅅㅣ발`, 숫자 · 영문을 자모로 보기, 3번 넘는 반복 압축)를 더한 몇 가지 눈으로 본다. 결과는 `ScreeningResult`(종류별 걸린 말).

**쓰는 법** 앱 코드에서 `screening.check(text)` → `result.hits("block")`. 막았으면 `screening.count("blocked", term)`(UTC 일별 횟수) · `screening.recordRejection(ref, terms)`(거절 기록)를 남긴다 — 둘 다 실패해도 로그만 남고 요청은 계속된다.

**운영자 경로**(`skeleton.screening.admin.enabled=true` 일 때만 — 꺼져 있으면 404; 익명 401 · 권한 없음 403). 권한 `screening.read` · `screening.manage` — 기본 역할 없음, 전권(`ADMIN`)만. 사전을 바꾸면 같은 트랜잭션에서 `OperatorAuditLog` 에 남는다(`screening.term.added|removed`, 대상 = `종류:정규화형`).

| 메서드 · 경로 | 권한 | 하는 일 |
|---|---|---|
| `GET /terms?kind=` | read | 사전 목록 `{kind, normalized, term}` |
| `POST /terms` | manage | `{kind, term}` — 정규화한 길이가 `min-term-length`~`max-term-length` 밖이면 400. 이미 있으면 그대로 200 |
| `DELETE /terms?kind=&term=` | manage | 204 · 없으면 404 |
| `GET /stats?days=` | read | 일별 · 종류별 · 말별 횟수(1~90일, 기본 7) |
| `GET /rejections?cursor=&size=` | read | 거절 기록, 최신순 키셋 커서(`created_at desc, id desc`), `size` 1~100 |

**켜는 법**: `screening-jdbc` 를 얹고(마이그레이션 적용) `skeleton.screening.enabled=true`, 운영자 경로는 `admin.enabled=true`.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:screening"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.screening` — [docs/config/modules/screening.yml](../config/modules/screening.yml) |
| 기본 동작 | 꺼짐. `skeleton.screening.enabled=true` 로 켜면 `Screening` 이 선다. 운영자 경로는 `admin.enabled` 도 있어야 열린다(꺼져 있으면 404). |
| 부팅에 필요한 것 | 켰을 때: 저장소 `ScreeningStore`(`screening-jdbc` 가 낸다). 없으면 무엇을 얹을지 말하고 기동에 실패한다. 운영자 경로는 `OperatorAccess`(`platform`)가 판정하고 `OperatorAuditLog` 가 있으면 기록한다. |
| 교체 지점 | `ScreeningStore`, `Screening`, `ScreeningAdminController`, `screeningPermissionDeclaration` |
| 마이그레이션 | 없음 (스키마는 `screening-jdbc`) |
| 프론트 짝 | `@skeleton/screening` |
| 테스트 | `modules/screening/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
