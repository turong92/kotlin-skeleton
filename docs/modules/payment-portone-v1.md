# payment-portone-v1

포트원 V1 API(아임포트 REST)를 `payment` 의 제공자로 구현한다. 이미 V1 으로 계약한 상점용이다 — 새로 시작하면 [payment-portone](payment-portone.md)(V2)가 먼저다(웹훅 서명이 있다). 결제창은 프론트의 아임포트 SDK(`IMP.init(impCode)` → `IMP.request_pay`)가 열고, **창이 끝나면 결제도 끝나 있다** — 서버 승인 호출이 없고 서버는 조회로 확정한다(**창 마감형**, [payment.md](payment.md) 의 `captures-at-window-providers`).
주문 번호(`merchant_uid`)는 우리가 정한다 = 주문 id, 결제 번호(`imp_uid`)는 포트원이 정해 결제창이 돌려준다. 주문 번호로도 조회된다(`answersByOrderId=true`). **한 주문 번호에 시도가 여럿일 수 있다** — 포트원은 「이미 결제가 이뤄진 적이 있는」 `merchant_uid` 만 다시 못 쓰게 하므로 ready · failed 뒤에는 같은 번호로 다시 시도된다(가상계좌를 두고 카드로 내기, 결제창을 두 번 열기). 그래서 주문 번호 조회는 `GET /payments/findAll/{merchant_uid}` 로 모든 시도를 받아 결제된 시도를 먼저 고른다(아래 「조회」).

**접근 토큰**: `POST /users/getToken`(`imp_key` · `imp_secret`)으로 받아 `Authorization: <access_token>` 으로 싣는다. 30분짜리라 만료 1분 전까지 같은 토큰을 쓰고 그 뒤 새로 받는다(만료 시각은 응답의 `expired_at − now` 를 우리 시계에 더해 잰다). `401` 을 받으면 토큰을 버린다. 발급이 실패하면 10초 동안 그 실패를 그대로 돌려준다(아임포트 장애 때 요청마다 제한 시간씩 줄 서지 않게). 토큰 발급의 오류는 늘 오류다 — 아임포트는 모르는 주소에도 아임포트 모양의 404 를 내므로, 틀린 `base-url` 은 「결제 없음」이 아니라 토큰에서 깨진다. HTTP 200 이어도 응답 `code` 가 0 이 아니면 실패다(이유 `message` 는 싣지 않는다).

**능력 대응**

| 장부 능력 | 포트원 V1 |
|---|---|
| 결제창 값(`PaymentCheckoutGateway`) | `impCode`(가맹점 식별코드) · `channelKey`(공개 값)와 `merchant_uid` = 주문 id. `imp_uid` 는 결제창이 정하므로 비운다 — 앱이 승인 요청에 실어 온다 |
| 승인(`confirm`) | `GET /payments/{imp_uid}` 조회로 확정 — `paid` → 확정(금액 · 통화는 응답 그대로, 장부가 대조), `ready` → 대기, `failed` · 결제 없음(아임포트의 404) → **확정 거절** — 단 같은 주문 번호에 결제된 다른 시도가 있으면 모름(닫으면 그 돈이 표시 없이 남는다), 다른 주문의 결제 · 그 밖 → 모름 |
| 조회(`PaymentLookupGateway`) | imp_uid 면 `GET /payments/{imp_uid}` — 그 시도가 결제된 적이 없으면 같은 주문 번호에 결제된 다른 시도가 있는지 `findAll` 로 한 번 더 보고, 있으면 **그 시도**를 답한다(결제 키가 달라 장부가 「주문 불일치」로 사람에게 넘긴다). 주문 번호면 `GET /payments/findAll/{merchant_uid}` 에서 결제된 시도(결제 시각 · 취소 금액 · 취소 내역 중 하나라도 있음, 많아야 하나), 없으면 가장 최근 시작한 시도 — 한 쪽(20건)에 다 들지 않으면(`next != 0`) 모름. `paid`(`cancel_amount` 0) → 결제됨, `paid` + 일부 취소 → 부분 환불, `cancelled` → 환불됨(결제 시각 · 취소 금액 · 취소 내역이 모두 없으면 실패), `failed` → 실패, 카드 등의 `ready` → 진행 중. 남은 금액 = `amount − cancel_amount`, `cancel_history` → 이뤄진 환불. 금액은 정수만 읽는다(**KRW 전용** — 소수 금액은 모름). 아임포트 모양(`{"code": …}`)의 404 만 결제 없음 — 앞단 프록시의 404 는 모름 |
| 가상계좌 발급 | `ready` + `vbank_num` 은 **진행 중으로 읽지 않는다**(조회가 모름으로 던진다). 창 마감형의 「진행 중」은 장부가 만료로 닫기 때문이다 — **가상계좌 주문은 입금 전까지 「확인 필요」로 뜨고**(승인 뒤 조회 작업이 끝나면 경보), 입금 웹훅(`paid`)이 맞춘다. 입금 기한(`vbank_date`)이 지났으면 만료 |
| 환불(`PaymentRefundGateway`) | `POST /payments/cancel` 본문 `{imp_uid, amount, reason, checksum}`. `checksum` 은 **이 요청 전** 취소 가능 잔액이라 장부의 `expectedRemaining`(이 환불 뒤 남을 금액) + 환불액을 싣는다 — 잔액이 다르면 포트원이 취소하지 않는다. 장부가 모르면 칸을 뺀다(포트원이 검증을 건너뛴다). 성공 → 환불됨(금액 = `cancel_history` 에서 `cancelled_at` 이 가장 늦은 줄 — 명세가 순서를 말하지 않는다) |
| 웹훅(`PaymentWebhookGateway`) | **서명 없음**(`signed=false`) — 주소의 비밀 조각(`skeleton.payment.webhook.path-token`)이 지킨다. 본문 `{imp_uid, merchant_uid, status}` 에서 어느 결제인지만 읽고 상태는 조회로 확인한다(포트원: 웹훅을 받으면 단건 조회로 내용을 검증). 같은 알림의 재전송은 본문이 같아 한 사건(eventKey = 본문 sha256). `ready`(가상계좌 발급) 알림은 결제 사건으로 넘기지 않는다 — 입금 전 조회는 모름이라 죽은 작업만 남긴다 |

**확정 거절**은 토큰 거절(`401`)과 승인 확인의 「없음 · 실패」뿐이다. V1 은 거절 이유를 코드로 나누지 않아(대부분 `code=-1` + 사람 말) 「이미 취소됨」 · 「잔액(checksum) 불일치」처럼 응답을 잃은 우리의 앞선 취소가 낳았을 수 있는 거절을 가를 수 없다 — 그 밖의 취소 오류와 200 + `code != 0` 은 모름이다(다시 보내지 않고 조회가 가린다). 조회 · 토큰 발급의 오류는 확정이 아니다.

**시험 결제 가르기**: 결제 응답의 필수 칸 `sandbox`(「결제가 발생한 포트원 채널의 테스트 채널 여부」)를 모든 응답(imp_uid 조회 · `findAll` 의 각 시도 · 취소 응답)에서 `test-mode` 와 맞춰 보고, 다르면 읽지 않는다(모름). 가맹점 식별코드 · 채널 키는 공개 값이라 사용자가 같은 상점의 테스트 채널로 같은 `merchant_uid` · 같은 금액을 결제할 수 있기 때문이다 — 실서버(`test-mode=false`)는 그런 결제를 결제로 읽지 않는다(주문은 「확인 필요」로 사람에게 간다). imp_uid 조회는 기본으로 테스트 채널 결제를 빼고 404 를 주므로, `test-mode=true` 면 `include_sandbox=true` 를 붙인다(`findAll` 에는 이 칸이 없다 — 시험 결제를 주는지는 재지 않았다). 가맹점 대조는 할 수 없다(응답에 가맹점 식별코드가 없다 — API 키가 상점 하나에 묶인다).

**기동 가드**: 켰는데 `skeleton.payment.captures-at-window-providers` 에 `provider-id`(기본 `portone-v1`)가 없거나, `skeleton.payment.webhook.enabled=false` 거나, `skeleton.payment.webhook.path-token` 이 비면 환경과 무관하게 기동 실패(`PortOneV1WindowGuard`). 장부가 창 마감형인 줄 모르면 마감이 지난 주문을 조회 없이 닫고, 웹훅이 닿지 않으면(서명 없는 결제사의 경로는 비밀 조각이 없으면 늘 404) 늦게 끝난 결제를 아무도 다시 열지 않는다.

웹훅 주소는 `/api/v1/payments/webhooks/portone-v1/{path-token}`. 포트원 콘솔의 웹훅 설정에서 Content-Type 을 `application/json` 으로 고른다(폼 본문은 받지 않는다). 포트원은 기본 1회만 보내므로 재발송을 켜 둔다. 이번 판에 없는 것: 빌링키(정기 결제) · 가상계좌 환불(환불 계좌 칸) · 결제 사전 등록(`/payments/prepare`).

프로젝트 여럿([multi-project](../multi-project.md) "결제"): 프로젝트마다 자기 `payment-portone-v1.*`. 단일 모드에서만 기동 가드가 선다(창 마감 목록 · 웹훅 설정은 공통 설정이라 앱이 맞춘다).

출처(2026-12-28 에 읽었다): API https://developers.portone.io/api/rest-v1/payment (OpenAPI https://raw.githubusercontent.com/portone-io/developers.portone.io/main/src/schema/v1.openapi.json) · 토큰 https://developers.portone.io/api/rest-v1/auth · 취소 https://developers.portone.io/opi/ko/integration/cancel/v1/basic · 웹훅 https://developers.portone.io/opi/ko/integration/webhook/readme-v1 . 진짜 포트원으로는 아직 재지 않았다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:payment-portone-v1"))` |
| 함께 오는 모듈 | `platform`, `payment`, `crypto` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.payment-portone-v1` — [docs/config/modules/payment-portone-v1.yml](../config/modules/payment-portone-v1.yml) |
| 기본 동작 | 꺼짐. `enabled=true` 와 두 비밀(`imp-key` · `imp-secret`)이 있어야 켜진다 — 하나라도 비면 이 결제사만 없다(서버는 뜬다). 켜면 창 마감 목록 · 웹훅 스위치 · 비밀 조각을 확인한다(위 「기동 가드」) |
| 부팅에 필요한 것 | 켰으면 `skeleton.payment.captures-at-window-providers` 에 `portone-v1`, `skeleton.payment.webhook.enabled=true`(기본), `skeleton.payment.webhook.path-token`. |
| 교체 지점 | `PortOneV1PaymentProvider` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 (앱이 아임포트 SDK 에 impCode · channelKey · merchant_uid 를 넘긴다) |
| 테스트 | `modules/payment-portone-v1/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
