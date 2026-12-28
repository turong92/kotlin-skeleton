# payment-portone

포트원 V2 API 를 `payment` 의 제공자로 구현한다(국내 PG 여럿을 포트원 한 계약으로). 결제창은 프론트의 포트원 브라우저 SDK(`requestPayment`)가 열고, **창이 끝나면 결제도 끝나 있다** — 서버 승인 호출이 없고 서버는 조회로 확정한다(**창 마감형**, [payment.md](payment.md) 의 `captures-at-window-providers`).
결제 id(`paymentId`)는 우리가 정한다 = 주문 id. 그래서 주문 번호만으로 조회된다(`answersByOrderId=true`). 같은 `paymentId` 로 여러 번 시도해도 성공은 한 번뿐이다(포트원 결제창 문서).

**능력 대응**

| 장부 능력 | 포트원 V2 |
|---|---|
| 결제창 값(`PaymentCheckoutGateway`) | `storeId` · `channelKey` (공개 값) 와 `paymentId` = 주문 id. 앱이 `requestPayment` 에 그대로 넘긴다 |
| 승인(`confirm`) | `GET /payments/{paymentId}` 조회로 확정 — `PAID` → 확정(금액 · 통화는 응답 그대로, 장부가 대조), `VIRTUAL_ACCOUNT_ISSUED` · `READY` · `PAY_PENDING` → 대기, `FAILED` · `PAYMENT_NOT_FOUND` 404 → **확정 거절**(닫힌 주문의 늦은 결제는 웹훅 · 다시 열기가 되살린다), 결제창에 넘긴 `channelKey` 와 다른 채널 · 그 밖 → 모름 |
| 조회(`PaymentLookupGateway`) | 같은 조회. `PAID` · `PARTIAL_CANCELLED` · `CANCELLED` · `FAILED` · `READY`/`PAY_PENDING` → 장부 상태(`paidAt` 없는 `CANCELLED` 는 결제된 적이 없어 실패), 남은 금액 = `amount.total − amount.cancelled`, 취소 `SUCCEEDED` → 이뤄진 환불, `REQUESTED` → 검토 중 환불. 포트원의 `PAYMENT_NOT_FOUND` 404 만 결제 없음 — 다른 404(앞단 프록시 · 틀린 `base-url`)는 모름 |
| 시험 채널 · 상점 대조 | 응답의 `channel.type`(`LIVE` · `TEST`)이 `test-mode` 와 다르거나 `storeId` 가 설정과 다르면 승인 · 조회 모두 모름이다. 결제창의 채널 키는 브라우저가 고르므로, 같은 상점의 시험 채널로 돈 없이 「결제」한 주문이 실서버에서 확정되지 않게 한다 |
| 가상계좌 발급 | `VIRTUAL_ACCOUNT_ISSUED` 는 **진행 중으로 읽지 않는다**(조회가 모름으로 던진다). 창 마감형의 「진행 중」은 장부가 만료로 닫기 때문이다 — **가상계좌 주문은 입금 전까지 「확인 필요」로 뜬다**(승인 후 조회 작업이 끝나면 `CONFIRM_UNRESOLVED` 경보). 입금 웹훅(`Transaction.Paid`)이 맞추고, 입금 기한(`method.expiredAt`)이 지났으면 만료로 닫는다. 발급 알림(`Transaction.VirtualAccountIssued`)은 결제 사건이 아니다. 경보가 싫으면 가상계좌 채널을 쓰지 않는다 |
| 환불(`PaymentRefundGateway`) | `POST /payments/{paymentId}/cancel` 본문 `{storeId, amount, reason, currentCancellableAmount}`. `currentCancellableAmount` 는 **이 요청 전** 잔액이라 장부의 `expectedRemaining`(이 환불 뒤 남을 금액) + 환불액을 싣는다 — 잔액이 다르면 포트원이 취소하지 않는다. 장부가 모르면 칸을 뺀다. 응답 취소 `SUCCEEDED` → 환불됨, `REQUESTED` → 대기, `FAILED` → 실패. 결과에 취소 금액(`cancellation.totalAmount`, 요청 통화)을 실어 장부가 응답을 맞춰 본다 |
| 웹훅(`PaymentWebhookGateway`) | 서명 있음 — Standard Webhooks(`webhook-id` · `webhook-timestamp` · `webhook-signature`, HMAC-SHA256(`id.timestamp.원문`), 키 = `whsec_` 뒤를 base64 로 푼 바이트, 시각 허용 `signature-tolerance`). `Transaction.*` 만 결제 사건이고 `data.paymentId` 로 주문을 찾는다. 본문의 상태 · 금액은 읽지 않는다(포트원: 웹훅 내용은 신뢰할 수 없다 — 조회로 확인) |

**확정 거절**은 허용 목록(`PortOneErrorMapper.DEFINITIVE_CODES` = `INVALID_REQUEST` · `UNAUTHORIZED` · `FORBIDDEN`, 4xx 일 때만)뿐이다. `CANCELLABLE_AMOUNT_CONSISTENCY_BROKEN` · `PAYMENT_ALREADY_CANCELLED` · `CANCEL_AMOUNT_EXCEEDS_CANCELLABLE_AMOUNT` 는 응답을 잃은 우리의 앞선 취소 결과일 수 있어 모름이다(다시 보내지 않고 조회가 가린다). 조회의 오류는 확정이 아니다.

**기동 가드**: 켰는데 `skeleton.payment.captures-at-window-providers` 에 `provider-id`(기본 `portone`)가 없거나 `skeleton.payment.webhook.enabled=false` 거나 `webhook-secret` 이 `whsec_` + base64 키로 풀리지 않으면 환경과 무관하게 기동 실패(`PortOneWindowGuard`). 장부가 창 마감형인 줄 모르면 마감이 지난 주문을 조회 없이 닫고, 웹훅이 꺼져 있으면 늦게 끝난 결제를 아무도 다시 열지 않는다.

웹훅 주소는 `/api/v1/payments/webhooks/portone`. 포트원 콘솔에서 웹훅 버전 `2024-04-25`(Standard Webhooks)를 고른다. 이번 판에 없는 것: 빌링키(정기 결제) · 수동 승인(컨펌 프로세스) · V1 API.

프로젝트 여럿([multi-project](../multi-project.md) "결제"): 프로젝트마다 자기 `payment-portone.*`. 단일 모드에서만 기동 가드가 선다(창 마감 목록 · 웹훅 스위치는 공통 설정이라 앱이 맞춘다).

출처(2026-12-28 에 읽었다): API https://developers.portone.io/api/rest-v2/payment (OpenAPI https://raw.githubusercontent.com/portone-io/developers.portone.io/main/src/schema/v2.openapi.json) · 결제창 https://developers.portone.io/opi/ko/integration/start/v2/checkout · 웹훅 https://developers.portone.io/opi/ko/integration/webhook/readme-v2 · 서명 https://github.com/standard-webhooks/standard-webhooks/blob/main/spec/standard-webhooks.md . 진짜 포트원으로는 아직 재지 않았다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:payment-portone"))` |
| 함께 오는 모듈 | `platform`, `payment`, `crypto` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.payment-portone` — [docs/config/modules/payment-portone.yml](../config/modules/payment-portone.yml) |
| 기본 동작 | 꺼짐. `enabled=true` 와 두 비밀(`api-secret` · `webhook-secret`)이 있어야 켜진다 — 하나라도 비면 이 결제사만 없다(서버는 뜬다). 켜면 창 마감 목록 · 웹훅 스위치를 확인한다(위 「기동 가드」) |
| 부팅에 필요한 것 | 켰으면 `skeleton.payment.captures-at-window-providers` 에 `portone`, `skeleton.payment.webhook.enabled=true`(기본). |
| 교체 지점 | `PortOnePaymentProvider` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 (앱이 포트원 브라우저 SDK 에 storeId · channelKey · paymentId 를 넘긴다) |
| 테스트 | `modules/payment-portone/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
