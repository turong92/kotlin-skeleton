# payment-danal

다날 ONE API 의 카드 결제를 `payment` 의 제공자로 구현한다. **서버 승인형**이다: 결제창(프론트의 다날 SDK, `DanalPayments(clientKey)`)이 인증을 마치면 서버가 `POST /payments/confirm` 으로 승인한다. 인증은 `Authorization: Basic base64(secret-key + ":")`.

**조회가 없는 판이다** — 조회 · 결과 통보(NOTI) · 웹훅 · 가상계좌를 구현하지 않는다(`PaymentLookupGateway` 없음). 응답을 잃은 승인 · 취소는 장부가 「확인 필요」로 남기고 운영자가 다날 관리 화면에서 맞춘다.

**능력 대응**

| 장부 능력 | 다날 |
|---|---|
| 결제창 값(`PaymentCheckoutGateway`) | `clientKey`(공개 값)와 `method=CARD`. 거래 id 는 결제창이 정한다 — 앱이 승인 요청에 실어 온다 |
| 승인(`PaymentConfirmGateway`) | `/payments/confirm` 에 `method` · `transactionId` · `merchantId` · `amount`(장부 값) · `orderId`(주문 id). 응답 `code=SUCCESS` 이고 `transactionId` 가 같을 때만 승인 — 금액은 장부 값을 돌려준다 |
| 환불(`PaymentRefundGateway`) | `/payments/cancel` 에 늘 부분 취소 `cancelType=P` + 금액(문자열). `refundsWithoutLookup=true` |
| 조회 · 웹훅 | 없다 |

**확정 거절**: 승인에서 4xx(401 · 429 제외) 또는 200 본문의 `code` 가 `LIMIT_` · `INVALID_` · `INACTIVE_` · `UNREGISTERED_` 로 시작할 때만. 처리 중 · 시스템 · 기타 · 처음 보는 코드, 5xx, 401(자격 오류, code `UNAUTHORIZED`), 시간 초과, 읽지 못한 응답, 다른 거래를 가리킨 성공은 모두 모름이다. `LIMIT_` 은 `LIMIT_OR_BALANCE` 분류. **취소의 오류는 접두어 코드도 모두 모름이다** — 「금액이 맞지 않음」이 응답을 잃은 우리의 앞선 취소 때문일 수 있다.

**환불**: 취소 응답에 금액 칸이 없어, 깨끗한 `SUCCESS` 는 **요청한 금액**의 취소로 읽는다(`amount` = 요청 금액, `remaining` 은 지어내지 않고 비운다, `providerOperationId` = 응답의 취소 거래 id). 응답에 원거래 번호(`originalTid`)가 오면 요청한 거래 번호와 같을 때만 성공이고, 다르면 모름이다. 장부는 깨끗한 답이면 환불을 닫고, 모르는 답은 줄을 `PENDING` 으로 두고 사람이 맞춘다.

**원화만**: 기본 `supported-currencies=[KRW]`. 다른 통화의 결제창은 열지 않고(`PaymentUnavailableException`), 승인은 보내기 전에 확정 거절(`UNSUPPORTED_CURRENCY`, 아무것도 보내지 않았으니 주문은 실패로 닫힌다), 취소는 보내기 전에 거절한다. 승인 응답의 `orderId` 가 주문 id 와 다르면 모름이다.

**모름이면 경보 둘**: 승인 · 환불이 모름으로 남으면 사람 확인 경보(`PAYMENT_REVIEW_NEEDED`)와 작업이 멈춘 경보(`JOB_DEAD`) 둘이 함께 온다.

**부분 취소만 쓰는 이유**: 다날의 전체 취소(`C`, 기본값)는 앞선 환불이 없을 때만 맞는데, 장부의 환불 요청에는 앞선 환불이 있었는지가 실려 오지 않는다. 금액 없는 `cancel()`(남은 전부)은 보내지 않고 거절한다.

**기동 가드**(`DanalKeyGuard`): 비밀 키가 `SK_` 로 시작하지 않으면(클라이언트 키 `CL_` 를 넣은 경우 등), 클라이언트 키 칸에 `SK_` 키가 있으면 기동 실패. `test-mode=false` 인데 `SK_TEST_` 키면 경고. 장부가 있으면 `skeleton.payment.reconcile.first-delay` 가 `confirm-timeout` 보다, `skeleton.payment.refund.settle-delay` 가 `refund-timeout` 보다 길어야 한다(아니면 기동 실패). 프로젝트 모드에서는 다날을 켠 프로젝트마다 같은 검사를 하고 메시지 앞에 `project '<id>': ` 를 붙인다. 메시지에 값은 싣지 않는다.

프로젝트 여럿([multi-project](../multi-project.md) "결제"): 프로젝트마다 자기 `payment-danal.*`.

출처(2026-12-28 에 읽었다): 승인 https://developers.danalpay.com/reference/server/confirm · 취소 https://developers.danalpay.com/reference/server/cancel · 인증 헤더 https://developers.danalpay.com/reference/server/header · 결제창 https://developers.danalpay.com/reference/client/auth . 문서에 오류 응답 예시 · HTTP 상태가 없어 거절 분류는 코드 접두어로만 한다. 진짜 다날로는 아직 재지 않았다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:payment-danal"))` |
| 함께 오는 모듈 | `platform`, `payment`, `crypto` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.payment-danal` — [docs/config/modules/payment-danal.yml](../config/modules/payment-danal.yml) |
| 기본 동작 | 꺼짐. `enabled=true` 와 `secret-key` · `merchant-id` 가 있어야 켜진다 — 하나라도 비면 이 결제사만 없다(서버는 뜬다). 켜면 키 칸을 확인한다(위 「기동 가드」) |
| 부팅에 필요한 것 | 켰으면 `SK_` 비밀 키와 가맹점 id(CPID). |
| 교체 지점 | `DanalPaymentProvider` |
| 마이그레이션 | 없음 |
| 프론트 짝 | 없음 (앱이 다날 SDK 에 clientKey 를 넘긴다) |
| 테스트 | `modules/payment-danal/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
