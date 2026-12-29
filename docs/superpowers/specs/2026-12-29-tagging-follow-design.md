# 태그(tagging) · 팔로우(follow) 모듈 설계

두 모듈 모두 대상을 `(kind, id)` 로 가리킨다(신고 · 차단과 같은 방식). 대상의 내용 · 공개 여부 · 권한은 앱이 안다. 모듈 기본은 꺼짐이고, 사용법에 가까운 값(태그 목록, 개수 상한, 대상 종류)은 기본값 없이 앱이 적는다.

## 1. tagging — 정해진 목록에서 고르는 태그

**하는 일**: 앱이 정한 태그 목록을 내주고, 대상에 태그를 달고, 태그로 대상을 찾는다.
**안 하는 일**: 사용자가 새 태그를 지어내기, 운영자가 화면에서 목록 고치기, 추천 점수 계산.

### 목록

`skeleton.tagging.kinds.<kind>` 에 적는다. 적은 순서가 보이는 순서다.

```yaml
skeleton:
  tagging:
    enabled: true
    kinds:
      article:
        max-per-target: 5          # 필수. 기본값 없음
        groups:
          - code: topic
            label: Topic
            tags:
              - { code: travel, label: Travel }
```

- 코드 `[a-z0-9_]{1,40}`, 종류 `[a-z0-9._-]{1,64}`, 이름 1~40자. 한 종류 안에서 태그 코드가 겹치거나, 묶음이 비거나, 상한이 1 미만이면 기동 실패(어느 자리가 틀렸는지 말한다).
- 목록에서 뺀 코드가 표에 남아 있어도 읽을 때 버린다. 다시 넣으면 살아난다.

### 표 `content_tags`

`kind varchar(64)`, `target_id varchar(128)`, `tag varchar(40)`, `created_at`. 기본 키 `(kind, target_id, tag)`, 색인 `(kind, tag, target_id)`. 다른 모듈 · 앱 표로 가는 FK 없음.

### 코드에서 쓰는 곳 `ContentTags`

| 메서드 | 하는 일 |
|---|---|
| `replace(kind, id, codes)` | 통째로 바꾼다. 중복은 버린다. 모르는 코드 · 상한 초과는 400 `errors[].field=tags`. 호출한 쪽 트랜잭션에 묶인다. 같은 대상을 동시에 바꿔도 두 목록이 섞이거나 상한을 넘지 않는다 |
| `of(kind, id)` · `of(kind, ids)` | 목록 순서로 정렬한 태그. 여러 대상은 질의 한 번 |
| `targets(kind, code, after, limit)` | 그 태그가 달린 대상 id 를 id 순서 커서로. 공개 여부는 앱이 거른다 |
| `counts(kind)` | 태그별 대상 수. 공개 여부를 모르는 원본 숫자다 |
| `remove(kind, id)` | 대상이 지워질 때 앱이 부른다 |

동시 교체를 막는 잠금은 두 DB 에서 같게 동작해야 한다: 대상마다 한 줄인 `content_tag_targets(kind, target_id)` 를 넣고(insert-ignore) `for update` 로 잡는다. 앱이 자기 줄을 잠갔는지에 기대지 않는다.

### HTTP

`GET /api/v1/tags/{kind}` → `values: [{ code, label, tags: [{ code, label }] }]`. 모르는 종류 404. 공개 여부는 `skeleton.tagging.http.public-endpoint`(기본 false). 다는 경로는 열지 않는다 — 누가 달 수 있는지는 앱이 안다.

## 2. follow — 대상을 팔로우하고 알림을 켜고 끄기

**하는 일**: 로그인한 사람이 대상을 팔로우 · 취소하고, 알림을 켜고 끄고, 자기 목록을 본다. 앱은 알림 받을 사람을 묶음으로 읽는다.
**안 하는 일**: 알림 보내기(`notification*` 의 일), 팔로워 명단 공개, 사람 사이의 승인.

### 대상을 아는 곳 `FollowTargetSource` (앱이 빈으로 낸다)

`kinds: Set<String>` 와 `visible(viewerAccountId, kind, ids): Set<String>`. 종류 하나는 구현 하나만. 없거나 볼 수 없는 대상은 404(구별하지 않는다), 모르는 종류는 400. 취소와 알림 끄기는 대상이 사라져도 된다.

### 표 `follows`

`account_id varchar(128)`, `kind varchar(64)`, `target_id varchar(128)`, `alert_on`, `created_at`. 기본 키 `(account_id, kind, target_id)`, 색인 `(kind, target_id, alert_on, account_id)` 와 목록용 `(account_id, kind, created_at, target_id)`.

### 코드에서 쓰는 곳 `Follows`

`follow` · `unfollow` · `setAlert` · `state(account, kind, ids)`(질의 한 번) · `count(kind, id)` · `counts(kind, ids)` · `alertAudience(kind, id, afterAccountId, limit)`(알림 켠 계정을 계정 id 커서로) · `removeTarget(kind, id)`.

`alertAudience` 는 서버 안에서만 쓴다. 계정 id 는 어떤 응답에도 나가지 않는다.

### HTTP (로그인 필요)

| 경로 | 하는 일 | 답 |
|---|---|---|
| `PUT /api/v1/follows/{kind}/{id}` `{alert?}` | 팔로우. 다시 불러도 같다. `alert` 생략: 새 줄은 켬, 있는 줄은 그대로 | 200 `{following, alert, since}` |
| `DELETE /api/v1/follows/{kind}/{id}` | 취소. 없어도 204 | 204 |
| `PUT /api/v1/follows/{kind}/{id}/alert` `{on}` | 알림. 팔로우하지 않았으면 409 `FOLLOW.NOT_FOLLOWING` | 200 |
| `GET /api/v1/follows/{kind}?cursor&size` | 내 목록, 최근 순(시각 + id 커서). 지금 볼 수 없는 대상은 뺀다 | 200 `{targetId, alert, since}` |

- 설정: `skeleton.follow.enabled`, `max-per-account`(필수, 기본값 없음), `rate-limit`(`user-block` 과 같은 꼴과 값). 상한은 409 `FOLLOW.LIMIT_REACHED`. 세고 나서 넣으므로 동시 요청에서 조금 넘을 수 있다(`user-block` 과 같다).
- 탈퇴하면 그 계정의 줄을 모두 지운다(`AccountErasureListener`). 계정이 곧 대상인 종류는 앱이 `removeTarget` 을 부른다.

## 3. 나눔과 규칙

- 모듈 넷: `tagging` · `tagging-jdbc` · `follow` · `follow-jdbc`. 모양은 `user-block` · `user-block-jdbc` 를 그대로 따른다(자동 설정, 저장소가 없으면 무엇을 얹을지 말하고 기동 실패, 교체 지점, `noOptional` 시험이 필요하면 그 꼴).
- 두 모듈은 서로 모른다. 다른 모듈도 고치지 않는다.
- 문서 네 장, `docs/config/modules/*.yml` 두 장, `docs/minimal-composition.md`, 모듈 색인, `modules/AGENTS.md` 한 줄씩, `capabilities.json`(짝 프런트 `tagging` · `follow`), CHANGELOG.
- workbench 에 얹는다. sample 은 찍기 시험의 목록까지 바뀌므로 이번에 넣지 않는다.
- 진행 중인 다른 작업과 겹치지 않게 `dashboard*` · `payment-jdbc` · `auth-session-jdbc` · `account` 는 건드리지 않는다.

## 4. 프런트 (react-skeleton)

- `@skeleton/tagging`: `createTagsApi`(목록), `TagPicker`(묶음별 `FilterChip`, 상한에 닿으면 안 고른 것은 못 누르고 이유를 말한다, 값은 코드 배열), `TagList`(달린 태그 — 링크를 만드는 함수는 prop, 없으면 글자만), `TagFilter`(한 줄로 밀리는 거르기, 하나 고르고 다시 누르면 풀림).
- `@skeleton/follow`: `createFollowsApi`, `FollowButton`(팔로우 · 취소, 보내는 중 · 실패 되돌림, `aria-pressed`), `FollowAlertToggle`. 로그인하지 않았을 때 할 일은 prop.
- 새 알약을 그리지 않고 `@skeleton/ui` 의 `FilterChip` · `Button` · `Switch` 를 쓴다. 문구는 prop(기본 영어).

## 5. 확인

- 두 DB 에서: 동시 교체가 섞이지 않음, 동시 팔로우가 한 줄, 커서가 같은 시각에서도 빠지거나 겹치지 않음, 여러 대상 질의가 한 번, 탈퇴 정리.
- HTTP: 401 · 400 · 404 · 409 · 429, 계정 id 가 응답에 없음.
- 꺼짐이 기본: 켜지 않으면 빈도 경로도 없다. 켰는데 필수 값이 없으면 기동 실패.
- 문서 · 카탈로그 시험(`:modules:platform:test`), 마이그레이션 잠금, 찍기 `--quick`.
