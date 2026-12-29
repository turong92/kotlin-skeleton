# follow

대상 팔로우. 로그인한 사람이 `(kind, id)` 대상을 팔로우하고, 대상마다 새 소식 알림을 켜고 끄고, 자기 목록을 본다. 무엇을 팔로우할 수 있는지는 앱이 `FollowTargetSource` 빈으로 답한다 — 종류(`author`, `topic` …)마다 구현 하나, 종류의 꼴은 `[a-z0-9._-]{1,64}`. 꼴이 다르거나 두 구현이 같은 종류를 다루면 기동에 실패한다.

| 메서드 · 경로 | 하는 일 | 응답 |
|---|---|---|
| `PUT /api/v1/follows/{kind}/{id}` `{alert?}` | 팔로우(멱등). `alert` 를 빼면 새 팔로우는 켬, 있던 것은 그대로. 본문이 없어도 된다 | 200 `{following, alert, since}` |
| `DELETE /api/v1/follows/{kind}/{id}` | 취소 | 204 (팔로우하지 않았어도) |
| `PUT /api/v1/follows/{kind}/{id}/alert` `{on}` | 알림 켜고 끄기 | 200 `{following, alert, since}`, 팔로우하지 않았으면 409 |
| `GET /api/v1/follows/{kind}?cursor&size` | 내 목록, 최근 순. `size` 는 1~100(기본 20) | 200 `values: [{targetId, alert, since}]` + `cursor` |

모두 로그인이 필요하다(401). 모르는 종류, 비었거나 128자를 넘거나 앞뒤에 공백이 있거나 제어 글자가 든 id 는 400 `errors[].field`. 없는 대상과 볼 수 없는 대상은 구별하지 않는 404. 취소와 알림 끄기는 대상이 사라졌어도 된다. 오류 코드: `FOLLOW.NOT_FOLLOWING` 409 · `FOLLOW.LIMIT_REACHED` 409. 팔로우 요청이 한도(`rate-limit`, 기본 한 시간 60번)를 넘으면 429 — 못 찾은 대상도 센다(한도는 `RateLimitStore` 빈, 없으면 서버 메모리).

- **목록의 한 쪽이 비어도 끝이 아닐 수 있다.** 볼 수 없는 대상은 빼고 주지만 커서는 빼기 전 마지막 줄이라 멈추지 않는다. `cursor.hasNext` 가 `false` 일 때까지 읽는다.
- 상한(`max-per-account`)은 모든 종류를 합친 줄 수다. 가려지거나 지워진 대상의 줄도 센다. 세고 나서 넣으므로 동시에 여럿을 보내면 조금 넘을 수 있다.
- 대상 id 는 경로에 들어가므로 `/` 가 없는 값을 쓴다.
- 대상 이름 · 그림은 싣지 않는다. 화면에 필요하면 앱이 자기 경로에서 `Follows.list` 결과에 붙인다.

앱 코드는 `Follows` 를 쓴다. 이 메서드들은 HTTP 로 열리지 않고, 모르는 종류를 건네면 `IllegalArgumentException` 이다:

| 메서드 | 하는 일 |
|---|---|
| `state(accountId, kind, ids)` | 여러 대상의 팔로우 상태. 질의는 한 번이고 물은 id 가 모두 열쇠로 있다 |
| `count(kind, id)` · `counts(kind, ids)` | 팔로우한 계정 수(없으면 0). 여럿도 질의 한 번 |
| `alertAudience(kind, id, afterAccountId, limit)` | 알림을 켠 계정 id 를 id 순서로 한 묶음. **지금 그 대상을 볼 수 없는 사람도 들어 있다** — 받을 수 있는지는 앱이 거른다 |
| `removeTarget(kind, id)` | 대상을 지울 때 앱이 부른다(대상 표로 가는 FK 가 없다). 부르지 않으면 목록에는 안 보여도 상한에는 남는다 |

**`removeTarget` 과 트랜잭션**: 대상을 먼저 안 보이게(또는 지우고) 커밋한 뒤, **트랜잭션 밖이나 새 트랜잭션에서** 부른다. 팔로우한 계정을 묶음으로 읽어 한 줄씩 지우므로 도는 사이에 들어온 팔로우는 남을 수 있고, 이미 무언가를 읽은 MySQL 트랜잭션 안에서 부르면 그 뒤에 들어온 줄을 보지 못한다. 남은 줄은 다시 부르면 지워진다. 한 트랜잭션에서 여러 대상을 지울 때는 **`(kind, id)` 순서로** 부르고, **MySQL 이면 그 트랜잭션을 `READ COMMITTED` 로 연다** — 기본 격리 수준에서는 이미 사라진 줄을 지울 때 그 자리의 간격까지 커밋 때까지 잠근다. 지운 줄은 커밋 때까지 잠겨 있으니 뒤에 오래 걸리는 일을 두지 않는다. 팔로워가 아주 많은 대상은 요청 안에서 기다리지 말고 대기 작업에서 부른다.

**계정 id 를 내보내지 않는다.** 누가 팔로우하는지 보는 경로는 없고, `alertAudience` 의 결과는 서버 안에서만 쓴다 — 응답이나 로그에 싣지 않는다. 탈퇴하면 그 계정의 줄을 모두 지운다(`AccountErasureListener`). 계정이 곧 대상인 종류라면 탈퇴 때 그 대상의 줄은 앱이 `removeTarget` 으로 지운다.

## 앱에서 붙이는 법

```kotlin
@Bean
fun followTargets(authors: AuthorRepository) = object : FollowTargetSource {
    override val kinds = setOf("author")
    override fun visible(viewerAccountId: String, kind: String, ids: Set<String>) = authors.publicIds(ids)
}
```

`FollowTargetSource` 는 `Follows` 를 쓰는 서비스와 다른 빈으로 둔다 — 한 빈이 둘 다 하면 서로를 기다려 기동에 실패한다.

## 새 글 알림

알림을 보내는 것은 앱의 일이다. `notification` 이 있으면 대기 작업 안에서 묶음마다 보낸다:

```kotlin
var after: String? = null
while (true) {
    val batch = follows.alertAudience("author", authorId, after, 500)
    if (batch.isEmpty()) break          // 빈 recipientIds 는 전체 공지라 모두에게 간다 - 보내지 않는다
    notifications.publish(
        NotificationEvent(topic = "posts", type = "post.published", recipientIds = batch.toSet(), title = title, link = "/posts/$postId"),
    )
    after = batch.last()
}
```

글을 낸 트랜잭션이 커밋된 뒤에 돌린다. 도중에 실패해 처음부터 다시 돌면 같은 알림이 두 번 갈 수 있으니, 끝낸 묶음의 마지막 id 를 남겨 거기서 잇는다. 묶음을 도는 사이에 취소한 사람은 다음 묶음부터 빠진다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:follow"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.follow` — [docs/config/modules/follow.yml](../config/modules/follow.yml) |
| 기본 동작 | 꺼짐. `skeleton.follow.enabled=true` 로 켜면 `Follows` 와 경로가 선다. |
| 부팅에 필요한 것 | 켰을 때: `skeleton.follow.max-per-account`(기본값 없음), `FollowTargetSource` 빈 하나 이상, 저장소 `FollowStore`(`follow-jdbc` 가 낸다). 없으면 무엇이 빠졌는지 말하고 기동에 실패한다. |
| 교체 지점 | `FollowStore`, `Follows`, `FollowErasure`, `FollowController` |
| 마이그레이션 | 없음 (스키마는 `follow-jdbc`) |
| 프론트 짝 | `@skeleton/follow` |
| 테스트 | `modules/follow/src/test` (저장까지 가는 시험은 follow-jdbc 에 있다) |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
