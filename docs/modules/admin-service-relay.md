# admin-service-relay

통합 어드민 서버가 앱 api 를 서비스 자격으로 대신 부르는 쪽. 받는 쪽은 [`admin-service-caller`](admin-service-caller.md) 다.

앱(어드민)은 컨트롤러 하나에서 허용 목록([RelayRoute])을 만들고 `AdminServiceRelay.handle` 을 부른다. 모듈은 컨트롤러를 열지 않는다.

```kotlin
private val routes = RelayRoute(
    from = "/api/v1/admin/shop",          // 어드민의 경로 머리
    to = "/api/v1/admin",                 // 앱 api 의 경로 머리
    rules = listOf(
        RelayRule("GET", "/orders", "payment.read"),
        RelayRule("POST", "/orders/{orderId}/refunds", "payment.refund"),
    ),
)

@RequestMapping("/api/v1/admin/shop/**")
fun relay(authentication: Authentication?, request: HttpServletRequest) = relay.handle(authentication, request, routes)
```

동작:

- 허용 목록에 적은 method · 경로만 넘긴다(HEAD 는 GET 규칙). `..` · 빈 마디 · 인코딩 · `;` 는 어느 규칙과도 맞지 않는다. 목록 밖 404, 그 route 들의 권한이 하나도 없으면 403
- 규칙마다 `OperatorAccess` 권한을 확인한다(익명 · 미인증 401, 부족 403)
- 앱에는 `X-Admin-Service-Token` · `X-Admin-Operator` · Content-Type · Accept 만 보낸다. 응답은 상태 코드 · 본문 · Content-Type 만 돌려주고 `Cache-Control: no-store`
- base-url 은 https 만(루프백 http 는 로컬 개발용). 리다이렉트를 따라가지 않는다
- 요청 본문 상한 413, 응답 상한 502, 시간 초과 504, 앱의 401 · 403 은 502 `ADMIN.APP_API_REJECTED`
- GET · HEAD 가 아니면 `OperatorAuditLog` 에 `admin-relay.relayed`(method · 경로 · 상태, 본문 없음; 권한 거절은 `DENIED`)
- `projects` 모드에서는 지금 프로젝트의 `config` 에 직접 적은 값만 읽는다(공통 값으로 내려가지 않는다): `skeleton.projects.<id>.config.admin-service-relay.base-url` · `service-token`

받지 않는 것: 파일 스트리밍(본문은 메모리에 올린다), 재시도, 앱 여러 개를 한 설정에 담기(프로젝트로 나눈다).

| 항목 | 값 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:admin-service-relay"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.admin-service-relay` — [docs/config/modules/admin-service-relay.yml](../config/modules/admin-service-relay.yml) |
| 기본 동작 | 꺼짐 — `base-url` · `service-token` 이 둘 다 있어야 넘긴다(아니면 404). `timeout` 30s · `max-request-bytes` 1MB · `max-response-bytes` 5MB |
| 부팅에 필요한 것 | 없음 |
| 교체 지점 | `AdminServiceRelay` 빈 |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 |
| 테스트 | `modules/admin-service-relay/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
