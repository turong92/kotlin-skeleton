# user-block

사용자 차단. 로그인한 사람이 **글 · 댓글을 가리켜** 그 작성자를 막고, 풀고, 자기 목록을 본다. 대상은 `(kind, id)` 이고, 누가 썼는지는 종류별 `UserContentSource`(platform `common.content`)가 답한다 — 앱이나 글을 가진 모듈이 빈으로 꽂는다. 없는 종류는 400, 없거나 볼 수 없는 대상은 404.
**계정 id 를 내보내지 않는다.** 차단은 계정이 아니라 응답에 나가는 **공개 작성자 id** 하나에 걸린다. 계정 단위로 막으면 이름을 여럿 쓰는 사람의 다른 글도 함께 사라져 같은 사람임이 드러난다. 목록에도 차단 줄의 id 와 지금 표시 이름만 싣고, 해제는 그 줄의 id 로 한다. 이름은 게시판 범위 없이(`AuthorContext("user-block")`) 묻는다 — 게시판마다 다른 닉네임을 주는 앱은 그 게시판에서 보이던 것과 다른 이름이 나올 수 있다. 계정 id 는 탈퇴 정리에만 쓴다. 비회원 · 탈퇴한 작성자는 막을 사람이 없어 `409 USER_BLOCK.NO_AUTHOR`.
차단당한 사람에게 알리지 않는다. 같은 차단을 다시 하면 이미 있는 줄을 돌려주고, 해제는 없는 id · 남의 id 여도 204 다. 상한(`max-blocks`)은 세고 나서 넣으므로 동시에 여럿을 보내면 약간 넘을 수 있다. 탈퇴하면 그 계정이 건 줄과 그 계정에 걸린 줄을 모두 지운다(`AccountErasureListener`).
글을 거르는 쪽은 `BlockedAuthors` 를 쓴다: `all(blockerId)` 가 차단한 공개 작성자 id 전부를 준다(쿼리의 `not in` 용). **이 모듈은 글을 숨기지 않는다** — 거르는 일은 부르는 쪽의 몫이다. `board` 는 두 모듈이 함께 있으면 스스로 거른다: 목록 · 전체 수에서 빼고, 글 상세는 404, 댓글은 자리만 남긴다(본문 · 이름 null). 자기 글 목록과 운영자에게는 거르지 않는다. `author-profile` 을 나중에 켜면 계정 id 로 저장된 옛 차단은 그 계정의 첫 프로필로 옮겨진다(`user-block-jdbc` 의 넘겨받기 고리). 옛 글과 **같은 트랜잭션은 아니다** — 한 계정의 글과 차단을 이어서 옮기는 아주 짧은 사이에는 그 사람의 옛 글이 보일 수 있고, 차단 쪽만 실패하면 다시 옮길 때까지(그 사람의 다음 프로필 목록 조회나 다음 기동) 보인다. 자기 `UserBlockStore` 를 쓰거나 `AuthorIdentities` 를 직접 구현한 앱은 스스로 옮겨야 한다 — 안 옮기면 옛 차단이 풀린다.

| 메서드 · 경로 | 하는 일 | 응답 |
|---|---|---|
| `POST /api/v1/blocks` `{kind, id}` | 그 글 · 댓글의 작성자를 차단 | 200 `{id, displayName, tag, createdAt}` |
| `GET /api/v1/blocks?page&size` | 내 차단 목록, 최근 순 | 200 쪽 |
| `DELETE /api/v1/blocks/{id}` | 해제 | 204 |

오류: `USER_BLOCK.SELF_BLOCK` 400 · `USER_BLOCK.NO_AUTHOR` 409 · `USER_BLOCK.LIMIT_REACHED` 409. 로그인하지 않으면 401. `kind`(64자) · `id`(128자)가 비었거나 길면 한도를 세기 전에 400 `errors[].field`. 차단 요청이 한도(`rate-limit`, 기본 한 시간 60번)를 넘으면 429 — 못 찾은 대상도 센다(한도는 `RateLimitStore` 빈, 없으면 서버 메모리).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:user-block"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.user-block` — [docs/config/modules/user-block.yml](../config/modules/user-block.yml) |
| 기본 동작 | 꺼짐. `skeleton.user-block.enabled=true` 로 켜면 `UserBlocks` · `BlockedAuthors` 와 경로가 선다. |
| 부팅에 필요한 것 | 켰을 때: 저장소 `UserBlockStore`(`user-block-jdbc` 가 낸다). 없으면 무엇을 얹을지 말하고 기동에 실패한다. |
| 교체 지점 | `UserBlockStore`, `UserBlocks`, `BlockedAuthors`, `UserBlockErasure`, `UserBlockController` |
| 마이그레이션 | 없음 (스키마는 `user-block-jdbc`) |
| 프론트 짝 | 없음 |
| 테스트 | `modules/user-block/src/test` (저장까지 가는 시험은 user-block-jdbc 에 있다) |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
