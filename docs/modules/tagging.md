# tagging

정해 둔 목록의 태그. **목록은 설정이 정하고**(종류 → 묶음 → 태그, 적은 순서가 보이는 순서) 사용자는 그 안에서만 고른다. 대상은 `(kind, id)` 이고, 대상이 있는지 · 바꿔도 되는 사람인지 · 공개인지는 부르는 앱이 본다.
코드를 짜는 쪽은 `ContentTags` 하나만 쓴다:

| 메서드 | 하는 일 |
|---|---|
| `replace(kind, id, codes)` | 통째로 바꾸고 바뀐 태그를 목록 순서로 돌려준다. 같은 코드는 한 번만 센다. 목록에 없는 코드 · `max-per-target` 초과는 400 `errors[].field=tags`(`Unknown` · `Size`) |
| `of(kind, id)` · `of(kind, ids)` | 목록 순서. 여럿을 물어도 질의는 한 번이고, 물은 id 가 모두 열쇠로 있다 |
| `targets(kind, code, after, limit)` | 그 태그가 달린 대상 id 를 id 순서로. 다음 쪽은 마지막 id 를 `after` 로 |
| `counts(kind)` | 태그마다 대상 수(없으면 0) |
| `remove(kind, id)` | 대상이 지워질 때 앱이 부른다 (대상 표로 가는 FK 가 없다) |

설정에 없는 종류, 비었거나 앞뒤에 공백이 있거나 128자를 넘는 id 는 앱의 실수라 `IllegalArgumentException` 이다.

- **공개 여부는 앱이 거른다.** `targets` · `counts` 는 감춘 대상까지 센다. 거르고 나면 한 쪽이 `limit` 보다 짧을 수 있으니 거르기 전 마지막 id 를 커서로 쓴다.
- **트랜잭션**: `replace` · `remove` 는 부른 쪽 트랜잭션에 묶여 같이 되돌아간다. 같은 대상을 동시에 바꾸면 한 줄로 서서 뒤에 온 목록이 통째로 남는다. 한 트랜잭션에서 여러 대상을 바꿀 때는 **`(kind, id)` 순서로** 부르고, **MySQL 이면 그 트랜잭션을 `READ COMMITTED` 로 연다** — 기본 격리 수준에서는 지우기가 이웃 대상과 맞닿은 간격까지 커밋 때까지 잠가서 순서를 지켜도 물릴 수 있다(그대로 두려면 실패한 트랜잭션 전체를 다시 시도한다). 같은 이유로 `replace` 뒤에 오래 걸리는 일을 두지 않는다. 같은 트랜잭션에서 바꾼 결과가 필요하면 `of` 로 다시 읽지 말고 `replace` 가 돌려준 값을 쓴다 — MySQL 은 트랜잭션 처음에 본 모습이 섞일 수 있다.
- **목록에서 뺀 태그**는 표에 남아 있어도 읽을 때 버린다. 다시 넣으면 살아난다. 다만 그사이 `replace` 를 부른 대상에서는 지워진다. 코드는 저장되는 값이라 바꾸지 말고 이름(`label`)만 바꾼다.
- 상한을 줄여도 이미 달린 것은 그대로 읽힌다. 다음 `replace` 부터 새 상한이 걸린다.

| 메서드 · 경로 | 하는 일 | 응답 |
|---|---|---|
| `GET /api/v1/tags/{kind}` | 고를 수 있는 목록 | 200 `values: [{code, label, tags: [{code, label}]}]`, 모르는 종류 404 |

태그를 다는 경로는 없다 — 누가 바꿀 수 있는지는 앱만 안다. 목록 경로에 로그인이 필요한지는 앱의 보안 설정이 건다(`auth` 가 있으면 기본이 로그인 필요, `http.public-endpoint=true` 면 연다). 보안 모듈이 없는 앱에서는 열려 있다.

코드는 `[a-z0-9_]{1,40}`, 종류는 `[a-z0-9._-]{1,64}`(점이 들면 yml 에서 `"[travel.guide]"` 로 적는다), 이름은 1~40자. 한 종류 안에서 태그 코드와 묶음 코드는 각각 겹치지 않는다. 종류가 하나도 없거나, `max-per-target` 이 빠졌거나 1 미만이거나, 묶음이 비었으면 어느 자리인지 말하고 기동에 실패한다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:tagging"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.tagging` — [docs/config/modules/tagging.yml](../config/modules/tagging.yml) |
| 기본 동작 | 꺼짐. `skeleton.tagging.enabled=true` 로 켜면 `ContentTags` 와 목록 경로가 선다. |
| 부팅에 필요한 것 | 켰을 때: `skeleton.tagging.kinds`(기본값 없음)와 저장소 `TagStore`(`tagging-jdbc` 가 낸다). 없으면 무엇이 빠졌는지 말하고 기동에 실패한다. |
| 교체 지점 | `TagStore`, `ContentTags`, `TagController` |
| 마이그레이션 | 없음 (스키마는 `tagging-jdbc`) |
| 프론트 짝 | `@skeleton/tagging` |
| 테스트 | `modules/tagging/src/test` (저장까지 가는 시험은 tagging-jdbc 에 있다) |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
