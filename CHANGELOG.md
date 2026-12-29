# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

- dashboard: 유입 흐름도 카드 — 개요 응답 `flow`(출처 → 가장 멀리 간 단계 두 열, 퍼널과 같은 묶음 · 상한 · 캐시, 흐름도만 실패하면 `flow` 만 `ERROR`), 카드 키 `flow`. 새 계약 `DashboardCohortSegments`(platform `common.dashboard`, `account-jdbc` 가 가입 출처 스위치가 켜졌을 때만 기여 — 없으면 `flow` 는 `null`)와 `DashboardFunnelStep.reachedAccounts`(기본 `null` = 흐름도에서 빠짐, `auth-session-jdbc` · `payment-jdbc` 단계가 구현). `DashboardAssembler` 생성자: `maxCohort` 뒤에 기본값 있는 매개변수 다섯(`segments` · `waterfall` · `targets` · `targetsAvailable` · `now`) — 이름 인자로 넘긴다. 견본 앱은 `skeleton.account.signup-source.enabled: true`.
- account: 가입 출처 — `skeleton.account.signup-source.enabled`(기본 false)를 켜면 `SIGN_UP` 때 쿠키 `sk_signup_source`(`v=1&utm_source=&utm_medium=&utm_campaign=&ref=<호스트>`, 서버가 다시 거름)를 `account-jdbc` 의 새 표 `account_signup_sources`(새 마이그레이션, 두 방언)에 계정당 한 줄 남긴다(처음 값 유지, 시드 · 운영자 생성 제외). 계정을 지우면 줄도 지운다. `AccountProperties` 생성자 끝에 기본값 있는 `signupSource` 가 더해졌다.
- dashboard: 매출 계단 카드 — 기여 계약 `DashboardWaterfall`(platform `common.dashboard`), 개요 응답 `waterfall`(기여 빈이 없으면 `null`, 실패는 이 카드만 `ERROR`), 카드 키 `waterfall`. `payment-jdbc` 가 `payment.revenue-bridge` 를 기여한다: 할인 전 → 할인 → 결제 → 환불 → 순매출(= 순매출 타일) → 수수료 → 세금 → 정산받을 돈, 모르는 수수료는 추정하지 않고 `pending` · `unreported.<결제사>` 겹으로 남긴다. `DashboardAssembler` 생성자 변경은 위 흐름도 줄 참고.
- payment-paddle: 결제(`transaction.completed` 의 `details.totals.fee` · `earnings` · `tax`)와 이뤄진 환불 · 차지백 조정(`totals`)의 수수료를 `payment_fee_lines` 에 남긴다(Paddle 은 늘 수수료 소스). 수수료가 아직 비어 있으면 적지 않는다. `PushedPayment` · `PushedRefund` 에 기본값 있는 `fee` · `earnings`(환불은 `tax` 도) 칸, `PaymentPushGateway.reportsFees`(기본 false)가 더해졌다.
- payment: 정산 대사가 결제사가 말한 수수료 · 지급액을 `payment_fee_lines`(새 마이그레이션, 두 방언)에 줄마다 남긴다 — `payment-toss` 는 정산 줄의 `amount − payOutAmount` 를 수수료로 · `paidOutDate` · `transactionKey` 를 읽고(`payOutAmount` 가 없으면 「읽지 못함」, `fees[]` 합이 그 식과 다르면 수수료 「모름」, 취소 줄은 `amount == -cancelAmount`(음수)이고 `amount` · `payOutAmount` 부호가 같을 때만 수수료를 읽는다), 맞지 않거나 수수료가 빈 줄은 적지 않는다. 같은 날 결제 · 전액 취소(취소 줄만 온다)는 그날 취소 줄이 모두 환불 수수료 줄이 되고 합이 결제 금액 전부일 때만 결제 줄을 적는다(수수료 = 되돌린 수수료 합의 부호 반대, 지급액 = 결제 금액 − 수수료 — 계단의 정산받을 돈이 0 이 된다). **앱이 저장소를 직접 구현했으면 컴파일이 깨진다**: `PaymentLedgerTx.upsertFeeLine` 이 기본 구현 없이 더해졌다.
- dashboard: 요일 × 시간 히트맵 — `GET /api/v1/admin/dashboard/heatmap/{metricKey}?from&to`(`dashboard.read`)가 시간별 타일 하나를 대시보드 시간대의 요일 × 시간 칸(`totals`, 그 기간에 실제 있던 시의 수 `hours`)으로 접는다. 새 계약 `DashboardMetric.hourly`(기본 `false`, 돈 타일은 켜면 기동 실패), 내장 셋(`account.signed-up` · `payment.paid-count` · `coupon.used`)이 `true`. 개요 타일에 `hourly`, 화면 설정 카드 키에 `heatmap`, 오류 `DASHBOARD.HEATMAP_NOT_FOUND`.
- dashboard-cloudflare: 시간별 방문 · 페이지뷰 적재 — 적재기가 하루치를 `datetimeHour` 로도 읽어 일별 표에 `visits_hour` · `pageviews_hour`(대시보드 시간대의 시, 0 인 시도 적는다)로 적는다. 마이그레이션 없음. 방문 · 페이지뷰 타일이 `hourly`(시간대가 정시 단위일 때만 — 30 · 45분 시간대는 끈다). 지난 날의 시간 칸은 이 판을 올린 날부터 쌓이고, 시간 줄이 없는 최근 날(7일 안 — 자정 ~ 새벽 적재 사이의 어제, 적재가 실패한 날)은 그날 전체를 Cloudflare 에 직접 물어 메운다(캐시는 날마다 하나, 지난 날은 1시간). 그보다 오래된 시간 줄 없는 날이 걸린 시간별 질의는 `NO_HISTORY`. 오늘 시간 칸도 하루 전체를 물어 범위 끝이 지금을 따라 움직여도 캐시 주기당 한 번 부른다.
- dashboard: 타일 목표 — 관리 화면에서 타일마다 하루 목표를 넣는다(`GET /api/v1/admin/dashboard/targets`, `PUT` · `DELETE …/targets/{metricKey}`, 새 권한 `dashboard.manage`, 저장은 `dashboard-jdbc` 의 새 표 `dashboard_targets`). 개요의 타일마다 `canSetTarget` 과 `target`(하루 목표 × 기간 일수, 칸마다 목표 선) 이 붙는다. 날마다 더해지는 타일만 목표를 받는다 — 새 계약 `DashboardMetric.additive`(기본 `false`), 내장 타일 여섯이 `true`. 목표 저장소가 없으면 `canSetTarget` 은 모두 `false`. 매출이 없는 기간의 0 한 줄은 설정 통화를, 그것이 비면 저장된 목표 통화를 쓴다(증감이 같은 통화로 비교되고, 설정 통화가 비어도 목표 진도가 보인다).
- jdbc 모듈 저장소가 select * 대신 칸을 적는다 — PgBouncer 트랜잭션 풀링 뒤에서 칸을 더하는 마이그레이션이 남은 준비 문장 때문에 0A000(cached plan must not change result type) 간헐 500 을 냈다. NoSelectStarRulesTest 가 모든 모듈 main 을 막는다(허용 목록 없음).
- payment: `PaymentService` 를 폐기 예정(`@Deprecated`)으로 — 락 · 중복 막기 없이 결제사를 바로 불러 같은 요청이 두 번 오면 두 번 결제 · 환불된다. 장부 없는 조립 호환으로 빈은 그대로 등록되고, 장부(`PaymentOrders`)가 있는 조립에서 부르면 첫 호출에 WARN 한 줄(동작은 그대로). 결제 · 환불은 장부의 `PaymentOrders` · `PaymentRefunds` 로. 다음 큰 판에서 지운다. 공개된 `PaymentProviderRouter.resolve` 나 결제사 빈을 직접 부르는 것도 같은 우회다.

### follow — 대상 팔로우와 알림 켜고 끄기 (2026-12-29)

- 새 모듈 `follow` · `follow-jdbc`(`skeleton.follow`, 기본 꺼짐): 로그인한 사람이 `(kind, id)` 대상을 팔로우 · 취소하고 대상마다 알림을 켜고 끈다(`/api/v1/follows/{kind}/{id}` · `…/alert` · 목록 `/api/v1/follows/{kind}`). 앱은 `FollowTargetSource` 빈으로 종류와 볼 수 있는 대상을 답하고, `Follows` 로 여러 대상의 상태 · 수를 질의 한 번에 읽고 `alertAudience` 로 알림 받을 계정을 묶음으로 얻는다(서버 안에서만). `max-per-account` 는 기본값이 없어 빠지면 기동에 실패한다. 탈퇴하면 그 계정의 줄을 지운다. 새 마이그레이션 `follows`(두 방언). 알림 보내기와 대상을 지울 때 `removeTarget` 부르기는 앱의 일이다.

### tagging — 정해 둔 목록의 태그 (2026-12-29)

- 새 모듈 `tagging` · `tagging-jdbc`(`skeleton.tagging`, 기본 꺼짐): 설정이 정한 종류 · 묶음 · 태그 안에서만 골라 `(kind, id)` 대상에 단다. `ContentTags` 의 `replace`(통째 교체, 모르는 코드 · 상한 초과는 400 `errors[].field=tags`) · `of`(여럿도 질의 한 번) · `targets`(id 커서) · `counts` · `remove`, 목록 경로 `GET /api/v1/tags/{kind}`(`http.public-endpoint` 로 공개). 목록과 `max-per-target` 은 기본값이 없고 틀린 자리를 말하며 기동에 실패한다. 새 마이그레이션 `content_tags` · `content_tag_targets`(두 방언). 태그를 다는 경로와 공개 여부는 앱의 일이다.

### payment — 운영자 응답에 손 마감 칸 (2026-12-28)

- `AdminOrder.manualResolution`(늘 온다): 손 마감의 문이 열린 주문 — 조회 없는 결제사이거나 창 마감 결제사의 표시된 `PENDING`(`stuckCapture`). `PaymentManualResolutions` 가 받아 주는 판정을 그대로 쓴다(판정 함수 하나를 응답과 경로가 같이 부른다). `AdminRefund.manualResolvableAt`(늘 온다): `PENDING` 줄을 손으로 닫을 수 있는 가장 이른 때(보낸 때 + `refund.settle-delay`), 조회되는 결제사 · 닫힌 줄은 `null`. 화면이 기본 결제사(모두 조회됨)에서 늘 `409` 로 끝나는 단추를 보이지 않게.

### payment — 결제사 정산 내역 일괄 대사 (2026-12-28)

- `skeleton.payment.settlement-reconcile`(기본 꺼짐): 결제사 모듈의 `PaymentSettlementSource`(지금은 `payment-toss` 의 `TossSettlementSource`, `GET /v1/settlements`)가 준 하루치 결제 · 취소 줄을 장부와 맞춘다 — 결제사엔 있고 장부엔 없음 · 장부 결제가 결제사에 없음 · 금액 · 통화 다름 · 취소 합계 다름. **장부를 고치지 않고** 날짜당 경보 한 번(`PAYMENT_SETTLEMENT_MISMATCH`, 읽지 못하면 `PAYMENT_SETTLEMENT_RECONCILE_FAILED`)과 `payment_settlement_runs` 한 줄(새 마이그레이션, 두 방언)만 남긴다 — 고치는 길은 운영자의 「결제사와 맞추기」. 날짜당 한 번은 DB 기본 키가 지킨다. 기동 때 가장 최근 날짜부터 걸고 지난 날짜는 소급하지 않는다.
- **앱이 저장소를 직접 구현했으면 컴파일이 깨진다**: `PaymentLedgerStore` 에 `listOrdersPaidBetween` · `listRefundsCompletedBetween` · `findSettlementRun`, `PaymentLedgerTx` 에 `insertSettlementRunIfAbsent` · `recordSettlementRun` 이 기본 구현 없이 더해졌다(`payment-jdbc` · 메모리 대역은 구현함). 직접 구현한 앱은 다섯을 채운다.
- 리뷰 반영: 결제 줄은 결제 키마다 합친 뒤 견주고, 주문 번호로 짝짓는 것은 장부 주문에 결제 키가 없을 때만(키가 다르면 「장부엔 없음」). 토스 정산 조회는 따로 이름 붙인 외부 HTTP 클라이언트 `skeleton.payment-toss.settlement-client-name`(기본 `payment-toss-settlement`)을 쓴다 — 요청 단위 `settlement-timeout`(60s)은 클라이언트 단위 `response-timeout`(기본 5s)보다 길어질 수 없어 `skeleton.http.clients.payment-toss-settlement.response-timeout: 60s` 를 같이 둔다(짧으면 `TossKeyGuard` 경고). 결제 뒤 다시 조회는 지급이 늦어 이미 지난 회차를 지금 작업 하나로 합친다. 문서: 되살린 환불 줄 · 큐 `stale-lock-timeout` · 경보 두 번(`JOB_DEAD`) · 웹훅 판단의 틈 · 쪽 상한 끝.

### payment — 웹훅 없는 결제사의 결제 뒤 다시 조회 (2026-12-28)

- `skeleton.payment.paid-recheck`(기본 꺼짐, `after: [1d, 3d, 7d]`, 1~5개): 웹훅이 없거나 꺼진, 조회되는 결제사의 주문을 지급할 때 회차마다 `payment-paid-recheck` 작업을 걸어 결제사에 다시 묻고 「결제사와 맞추기」와 같은 `converge` 로 맞춘다 — 결제사 콘솔에서 직접 한 취소 · 환불이 장부에 들어온다(`PROVIDER` 줄 + `REFUND_MISMATCH`). 조회 실패 회차는 다음 회차로(경보 없음). `PaymentFulfillment` 에 선택 인자 `paidRecheck`, 빈 `PaidRecheckTaskHandler`.

### payment-danal — 다날 카드 결제사, 조회 없음 (2026-12-28)

- 새 모듈 `payment-danal`(`skeleton.payment-danal`, 기본 꺼짐): 다날 ONE API 카드 결제. 결제창 값(`clientKey`), 서버 승인(`/payments/confirm`, 금액은 장부 값, 응답 `transactionId` 대조), 취소(`/payments/cancel`, 늘 부분 취소 `P` + 금액). 조회 · 결과 통보 · 가상계좌 · 웹훅은 없다. 승인 확정 거절은 4xx(401 · 429 제외) 또는 200 본문에서 `LIMIT_` · `INVALID_` · `INACTIVE_` · `UNREGISTERED_` 코드일 때만이고, 나머지 · 5xx · 401 · 시간 초과 · 읽지 못한 응답은 모름. 취소 오류는 모두 모름. 취소 응답에 금액 칸이 없어 깨끗한 `SUCCESS` 는 요청 금액의 환불로 읽고(`remaining` 은 비움, 원거래 번호가 오면 대조 - 다르면 모름), 승인 응답의 `orderId` 도 주문 id 와 대조한다. 원화만(`supported-currencies` 기본 `[KRW]`, 다른 통화는 보내기 전에 거절). 비밀 키가 `SK_` 가 아니거나 클라이언트 키 칸에 `SK_` 키가 있으면 기동 실패(프로젝트 모드는 프로젝트마다, `project '<id>': `), 장부가 있으면 `reconcile.first-delay` · `refund.settle-delay` 가 승인 · 취소 제한 시간보다 짧거나 같을 때 기동 실패, 시험 모드가 아닌데 `SK_TEST_` 면 경고. 프로젝트 모드 키 `payment-danal.` 추가. workbench 가 `payment-danal` · `payment-portone` · `payment-portone-v1` 을 꺼진 채 싣는다(설정 스니펫 시험) - 두 포트원 스니펫의 `skeleton.payment` 줄은 주석으로 옮겼다.

### payment-portone-v1 — 포트원 V1(아임포트) 결제사 (2026-12-28)

- 새 모듈 `payment-portone-v1`(`skeleton.payment-portone-v1`, 기본 꺼짐): 결제창 값(`impCode` · `channelKey`, `merchant_uid` = 주문 id) · 접근 토큰 자동 발급 · 갱신 · imp_uid / 주문 번호 조회로 확정 · 취소(`checksum` 잔액 확인) · 서명 없는 웹훅(주소의 비밀 조각, 조회로만 확정). 승인 확인의 「없음 · 실패」는 확정 거절, 아임포트 모양이 아닌 404 는 모름. 가상계좌 발급은 진행 중으로 닫지 않는다(입금 기한이 지나면 만료, 발급 알림은 결제 사건이 아님). 결제 응답의 `sandbox` 를 `test-mode` 와 대조(다르면 모름, 시험 모드는 `include_sandbox=true`). 주문 번호 조회는 `findAll` 로 결제된 시도를 먼저 고르고, 결제되지 않은 시도를 물어도 같은 주문의 결제된 시도를 답한다(확정 거절하지 않는다). 토큰 발급 오류는 결제 없음으로 읽지 않고 실패를 10초 기억한다. 취소 금액은 `cancelled_at` 이 가장 늦은 줄. 금액은 정수만(KRW 전용). 켰는데 `captures-at-window-providers` 에 `portone-v1` 이 없거나 웹훅이 꺼져 있거나 `webhook.path-token` 이 비면 기동 실패. 프로젝트 모드 키 `payment-portone-v1.` 추가.

### payment-portone — 포트원 V2 결제사 (2026-12-28)

- 새 모듈 `payment-portone`(`skeleton.payment-portone`, 기본 꺼짐): 결제창 값(`storeId` · `channelKey`, `paymentId` = 주문 id) · 조회로 확정 · 주문 번호 조회 · 취소(`currentCancellableAmount` 잔액 확인) · Standard Webhooks 서명 웹훅. 가상계좌 발급은 진행 중으로 닫지 않는다(입금 웹훅이 맞추고, 입금 기한이 지나면 만료, 발급 알림은 결제 사건이 아님). 응답의 `channel.type` 이 `test-mode` 와 다르거나 `storeId` 가 다르면 모름(시험 채널 결제가 실서버에서 확정되지 않게). 포트원의 `PAYMENT_NOT_FOUND` 404 만 결제 없음, 승인 확인의 「없음 · 실패」는 확정 거절, 취소 결과에 금액, `paidAt` 없는 취소는 실패. 창 마감형이라 켰는데 `captures-at-window-providers` 에 `portone` 이 없거나 웹훅이 꺼져 있거나 웹훅 비밀이 키로 풀리지 않으면 기동 실패. 프로젝트 모드 키 `payment-portone.` 추가.
### payment — 창 마감 결제사 (2026-12-28)

- `skeleton.payment.captures-at-window-providers`(기본 `[]`) · `capture-close-grace`(기본 `1h`): 결제창이 끝나는 순간 돈을 잡는 결제사의 `PENDING` 을 장부가 묻지 않고 닫지 않는다. 만료 작업은 마감 + 유예에 돌고(그 전에는 재시도), 유예 뒤 한 번 묻는다 — 결제됐으면 `PAID`, 「진행 중」이면 `EXPIRED`, 물을 수 없으면(결제사 빈 없음 · 모드가 다름 · 조회 능력 없음) `CONFIRM_UNRESOLVED` 표시 후 작업 끝(작업이 죽어도 같은 표시). 유예 안의 승인은 받는다. 결제창 그만둠은 닫지 않고 한 번 묻는다. 닫힌 주문의 늦은 승인은 승인을 다시 부르지 않고 결제 키로 물어 결제됐으면 `REOPENED_PAID` + 지급. 같은 품목의 새 주문은 그 결제사의 마감 지난 `PENDING` 을 닫지 않고 `409 OPEN_ORDER_EXISTS`. 목록이 비면 지금과 같다.
- 주문 번호로 못 묻는 결제사(카카오페이)의 결제 키 없는 표시된 줄은 `sync` 가 빈 답을 「결제 없음」으로 보지 않는다(`404`, 손 마감). 조회 능력이 없는 결제사의 닫힌 주문에 온 늦은 승인은 표시 없이 `409 ORDER_NOT_PAYABLE`, 창 마감 `PENDING` 의 `resolve-unpaid` 는 마감 + 유예 전이면 `409 ORDER_NOT_CLOSABLE`.
- `GET /payments/config` 에 `testModes`(결제사 id → 테스트 키인가)를 더했다 — 결제사가 여럿일 때 화면이 고른 결제사의 시험 표시를 그린다.
- 창 마감 결제사의 `CONFIRMING`(결제창을 열고 그만둔 뒤 승인만 부름)은 조회가 「진행 중」이고 마감 + 유예가 지났으면 조회 작업이 표시 · 경보 없이 `EXPIRED` 로 닫는다(전이표에 `CONFIRMING` → `EXPIRED` 추가, 늦은 결제는 `REOPENED_PAID`). 결제 없음(null) · 조회 실패는 그대로 묻다가 `CONFIRM_UNRESOLVED`. 답이 이 주문의 결제(결제 키 · 주문 번호)일 때만, 결제창 주문(구독 과금 제외)만, 승인 시작 + 유예도 지났을 때만 닫는다. 「결제사와 맞추기」도 같은 판정으로 표시된 `CONFIRMING` 을 닫고, 그 사이 닫힌 줄에 돌아온 승인 응답은 `REOPENED_PAID` 로 다시 연다.

### payment — 조회 없는 결제사의 손 마감 (2026-12-28)

- 운영자 경로 다섯(`skeleton.payment.admin.enabled`): `POST /orders/{id}/clear-refund-review`(`payment.operate`) — 줄은 모두 닫혔는데 남은 `REFUND_MISMATCH` 를 주문 단위로 푼다, `POST /orders/{id}/resolve-paid` · `POST /orders/{id}/resolve-unpaid`(`payment.operate`) — 결제사가 끝내 답하지 않은 `CONFIRM_UNRESOLVED` 주문을 `PAID` · `FAILED` 로, `POST /refunds/{id}/resolve`(`payment.operate`, `succeeded: true` 는 `payment.refund` 도) — 정산 작업이 손을 뗀(보낸 지 `refund.settle-delay` 가 지난) `PENDING` 환불 줄을 `SUCCEEDED` · `FAILED` 로, `POST /orders/{id}/record-refund`(`payment.refund`, `Idempotency-Key`) — 결제사 관리 화면에서 한 환불을 `origin` `PROVIDER` 의 `SUCCEEDED` 줄로 적는다.
- 조회 능력이 없는 결제사의 줄에만 열린다(조회되는 결제사 · 이미 깨끗한 줄은 `409`). 결제사를 부르지 않고 기록만 한다. `confirmedAtProvider: true` 필수, 금액이 장부와 다르면 새 오류 `409 PAYMENT.MANUAL_AMOUNT_MISMATCH`. 행동마다 `OperatorAuditLog` 한 줄.
- `clear-refund-review` 가 줄의 못 본 성공 · 두 번 나감 표시(손으로 닫은 줄을 웹훅 승인이 되살린 것)를 `sync` 와 같은 규칙으로 확인하고 푼다 — 조회가 없는 주문은 `sync` 로 못 지워 영구히 막혔다. 열린 줄이 있으면 여전히 `409`.
- `POST /refunds/{id}/resolve` 의 `succeeded: true` 는 줄에 이미 있는 결제사 번호를 다른 번호로 덮어쓰지 않는다(`409 REFUND_NOT_ALLOWED`) — 덮어쓰면 그 번호의 승인 웹훅이 두 번 셌다.
- 운영자 환불 본문에 예전 이름 `expectedRemaining` 이 오면 `400`(전에는 무시하고 낡은 화면 검사 없이 나갔다).
- `PaymentAdminController` 생성자에 `PaymentManualResolutions` 인자가 늘었다 — 컨트롤러를 직접 만들거나 상속한 앱은 인자를 하나 더 넘긴다.

### payment — 조회 없는 결제사의 환불 · 운영자가 본 화면 확인 (2026-12-28)

- 운영자 환불(`POST /api/v1/admin/payments/orders/{id}/refunds`)이 선택 칸 `expectedRefundable`(화면이 본 이 환불 전의 환불 가능액 = 결제액 − 환불된 금액) · `customerId` 를 받는다(서비스 `PaymentRefunds.refund(…, expectedRefundable, customerId)`). 보내면 주문 줄 락 안에서 장부와 맞춰 보고, 다르면 결제사를 부르지 않고 `409 PAYMENT.REFUND_STALE_VIEW`. 보내지 않으면 예전과 같다. 결제사 환불 요청에는 장부가 센 **환불 뒤 남을 금액**이 `PaymentRefundRequest.expectedRemaining` 으로 실린다 — 남은 금액을 받는 결제사가 쓴다(화면 칸과 뜻이 달라 이름도 다르다).
- `PaymentRefundGateway.refundsWithoutLookup`(기본 `false`). 환불 응답이 결과를 분명히 말하는 결제사만 `true` 로 겹쳐 쓴다. 그러면 조회 능력(`PaymentLookupGateway`)이 없어도 서버 환불이 열린다: 환불 전 확인은 장부만 보고, 깨끗한 답(환불됨 · 확정 거절)만 끝으로 친다. 모르는 답은 줄을 `PENDING` 으로 두고 정산 작업이 `REFUND_MISMATCH` 를 찍고(경보) 멈춘다 — 자동으로 닫지 않는다. `refundBlock` 도 같은 규칙. 기본값은 그대로라 기존 결제사의 동작은 바뀌지 않는다.

### payment — 같은 품목의 열린 주문은 하나 (2026-12-28)

- `skeleton.payment.open-order-guard.enabled`(기본 **켬** — 이중 청구 방지). 같은 계정 · 품목 · 수량의 결제창 주문이 `PENDING` · `CONFIRMING` 인 동안 키가 다른 새 주문을 만들지 않는다: 마감 전 · 같은 모드 · 같은 금액 · 같은 결제사의 `PENDING` 이면 그 주문을 돌려주고, 확인 중이면 `409 PAYMENT.ORDER_CONFIRMING`(`data.orderId`), 그 밖은 `409 PAYMENT.OPEN_ORDER_EXISTS`(보통 `data.orderId`). 새 마이그레이션 `V20261228050200__payment_orders_open_item_key`. 결제사가 받았다고 답한 적 있는 표시 줄은 운영자가 처리할 때까지 같은 품목 구매를 막는다.
- **동작 변경**(기본 켬이라 설정을 건드리지 않은 앱도 받는다): 같은 품목을 **다른 `Idempotency-Key`** 로 다시 주문하면 전에는 늘 `201`(새 주문)이었다. 이제 위 규칙대로 그 주문의 `200` replay 이거나 `409` 다. 같은 품목을 동시에 여러 번 사는 것이 정상인 앱은 `enabled=false`.
- 마감이 지난 `PENDING` 은 결제사 종류에 따라 닫는다. 서버 승인형(Toss · 카카오 · 네이버)은 조회 없이 닫고 새 주문을 만든다(마감 뒤에는 서버가 승인하지 않는다). 푸시형(Paddle — 웹훅이 사실이라 결제창 안에서 이미 결제됐을 수 있다)은 거래 번호로 **조회해서** 맞추고, 결제됐거나 · 물어 볼 수 없거나 · 아직 진행 중이면 닫지 않고 `409 OPEN_ORDER_EXISTS`. 거래를 만들지 못한 줄만 조회 없이 닫는다.
- 모드 전환(테스트 키 ↔ 실키): 지금 결제사와 모드가 다른 서버 승인형 `PENDING` 은 마감 전이라도 닫고 새 주문을 만든다(승인이 모드를 거절하므로 돈이 움직일 수 없다). 푸시형은 닫지 않고 `409 OPEN_ORDER_EXISTS`.
- 판단은 잠근 줄로 한다 — 마감 경계에서 승인이 먼저 이기면 `409 ORDER_CONFIRMING`. 열린 주문이 동시 요청으로 두 번 연달아 닫히면 500 대신 `data` 없는 `409 OPEN_ORDER_EXISTS`(다시 시도하면 된다).
- 유니크는 상태로 정해진다: `open_item_key` 는 결제창 주문에 한 번 쓰고 닫혀도 지우지 않으며, 유니크는 열린 상태(`PENDING` · `CONFIRMING`)의 줄에만 걸린다(PostgreSQL 부분 인덱스, MySQL 가상 생성 열 `open_item_slot`). 이 열을 모르는 옛 판이 닫은 줄도 새 주문을 막지 않는다.
- `V20261228050200__payment_orders_open_item_key` 두 방언 파일을 push 전에 다시 썼다(유니크를 상태 파생으로 — 위 줄). 아직 어디에도 나가지 않은 파일이라 `perl scripts/migrations-lock.pl --rewrite` 로 두 줄을 다시 잠갔다(`docs/schema-management.md` 의 예외 줄). 이 파일을 이미 migrate 한 개인 DB 는 Flyway 체크섬이 어긋나므로 새로 만든다.
- 푸시형 결제사의 **만료 작업**(`payment-order-expire`)도 마감 뒤 거래 번호로 조회해서 닫는다(가드와 같은 함수): 결제 없음 → `EXPIRED`, 마감 직전 결제 · 웹훅 지연 → `PAID`, 조회 실패 · 진행 중 · 모드가 다르면 닫지 않고 재시도. 거래를 만들지 못한 줄만 조회 없이 닫는다. 전에는 조회 없이 `EXPIRED` 로 닫고 늦은 웹훅이 다시 열었다.
- 버린 결제창: Paddle 은 결제를 시작하지 않은 거래(`draft` · `ready`)를 조회하면 늘 진행 중이라 답해 주문이 `PENDING` 에 남고 같은 품목을 다시 살 수 없었다. 이제 마감 뒤 조회가 그런 거래를 보면(새 선택 능력 `PaymentTransactionCancelGateway`, 스냅샷 `cancellable`) 결제사에서 취소하고(`PATCH /transactions/{id}` `status=canceled` — 취소된 거래는 복구 메일로도 결제되지 않는다) `EXPIRED` 로 닫는다. 취소가 실패하면 닫지 않고 재시도한다. 결제가 진행 중인 거래(`billed` · `paid` · `past_due`)는 취소하지 않는다. 만료 작업은 마감 전에는 결제사에 묻지 않는다.

### payment — 같은 환불이 두 번 나가지 않게 (2026-12-28)

- 환불 전 확인을 시작할 때 결과를 모르던(`PENDING`) · 닫혀 있던(`FAILED`) 줄이 그 사이 성공으로 되살아나면 새 환불을 보내지 않는다(`409 REFUND_NOT_ALLOWED`, 줄을 만들지 않으므로 같은 키로 다시 보내면 맞춘 장부 위의 새 결정이다). 구독 중도 해지의 환불만 해지 작업이 금액을 다시 센다.
- 번호 없이 `NOT_APPLIED` 로 닫은 줄을 결제사 취소와 시간 창으로 짝짓는다(같은 금액, 보낸 1분 전 ~ 닫은 뒤 2일, 여럿이면 가장 늦게 보낸 줄, 차지백 제외). 창 밖은 결제사 쪽 줄로 남는다.
- `NOT_APPLIED` 로 닫은 줄을 결제사에 다시 묻는 작업 `payment-refund-recheck` 를 더했다(`skeleton.payment.refund.recheck-after`, 기본 `[3h, 24h]` — 닫은 뒤 3시간 · 24시간에 한 번씩, 빈 목록이면 묻지 않는다). 늦게 이뤄졌으면 그 줄을 되살린다.
- 되살린 줄보다 늦게 같은 금액이 다시 나갔으면(또는 먼저 나갔어도 그 끝을 모르면) 줄에 `failureCode` `REFUNDED_TWICE` 를 남기고 주문에 `REFUND_MISMATCH` 를 찍는다. 자동 맞추기로는 풀리지 않고, 표시가 찍힌 **뒤에** 누른 `sync` 만 푼다.
- 닫혀 있던 줄이 웹훅 · 재조회 · 맞추기로 되살아나면(운영자가 본 장부에 없던 성공) 두 번이 아니어도 줄에 `LANDED_UNSEEN` 을 남기고 `REFUND_MISMATCH` 를 찍는다. 그 줄을 보낸 요청의 응답이 되살리면 표시하지 않는다. 표시가 남은 줄이 있으면 새 환불은 `409 REFUND_NOT_ALLOWED`(옛 화면의 두 번째 클릭 · 재조회가 먼저 되살린 경우 포함)이고, 표시가 찍힌 뒤 누른 `sync` 가 풀어 준다 — `LANDED_UNSEEN` 은 지우고 `REFUNDED_TWICE` 는 `REFUNDED_TWICE_REVIEWED` 로 남긴다(이력 `REFUND_LANDING_REVIEWED`). 검토 이유 칸을 다른 돈 쪽 이유가 쥐고 있어도 막고 경보를 내며, 그 이유가 풀린 뒤 표시가 남아 있으면 다음 맞추기가 `REFUND_MISMATCH` 를 다시 세운다.
- 구독 중도 해지의 환불이 이 표시(또는 `REFUND_MISMATCH`)에 막히면 해지는 끝내고 환불 줄은 만들지 않으며 결과는 `NOT_SENT` 다 — 해지 작업이 다시 오고, 운영자가 `sync` 로 맞춘 뒤에는 맞춘 장부로 금액을 다시 셈해 보낸다. (전에 이 줄은 「환불 줄은 `FAILED`」라고 적었지만 실제로는 줄이 없고 응답만 `FAILED` 였다 — 작업이 끝나 손님 몫이 아무 표시 없이 사라질 수 있었다.)
- 작업이 시도를 다 쓰도록 막혀 있으면 주문에 `SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED` 를 찍는다. 칸을 `REFUND_MISMATCH` 가 쥐고 있으면 경보를 내고 이력에 `REVIEW_FLAGGED` `HELD_SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED` 를 남기며, `REFUND_MISMATCH` 가 풀리는 맞추기가 그 이유를 다시 세운다(일반 규칙: `alertWhenHeld` 로 찍지 못한 이유는 `HELD_<이유>` 이력으로 남는다). **공개 API 변경**: `PaymentLedgerTx.listEvents(orderId)` 가 생겼다 — 저장소를 직접 구현한 앱은 더해야 한다.
- **동작 변경**: 장부가 몰랐던 결제사 쪽 취소(콘솔 환불 · 짝짓기 창 밖의 늦은 취소)를 자동 맞추기 · 웹훅 · 환불 전 확인이 `PROVIDER` 줄로 넣으면 줄에 `LANDED_UNSEEN` 을 달고 `REFUND_MISMATCH` 를 찍는다. 사람이 누른 맞추기가 넣은 줄 · 차지백 줄도 같다(그 맞추기는 자기가 넣은 줄을 지우지 못해 다음 맞추기가 지운다, 차지백 경고 줄은 `CHARGEBACK_WARNING_UNSEEN` → 맞추기 뒤 `CHARGEBACK_WARNING`). 전에는 표시가 없어 콘솔 환불을 모르고 연 화면의 같은 환불이 그대로 나갔다(두 번 환불). 이제 「결제사와 맞추기」를 한 번 눌러야 다음 환불이 나간다. 스토어(App Store · Google Play) · 조회 능력이 없는 결제사의 웹훅 환불은 표시하지 않는다 — 서버가 환불을 보내지 못하고 맞추기도 없어, 달면 주문이 영영 `REFUND_MISMATCH` 에 남았다.
- 되살린 줄의 `completed_at` 은 장부가 그 성공을 안 시각이다(두 줄이 둘 다 늦게 이뤄져도 두 번으로 센다).
- `skeleton.payment.refund.recheck-after` 는 짝짓기 창(2일) 이하여야 한다 — 넘으면 기동이 거부된다.
- **공개 API 변경**: `RefundReconcileTaskHandler` 생성자 두 번째 자리에 `tasks`(`PaymentTasks`)가 들어갔다. `DefaultPaymentTaskRunner` 를 직접 조립한 앱은 `RefundRecheckTaskHandler` 를 더해야 한다 — 없으면 `payment-refund-recheck` 작업이 `PaymentTaskPermanentException` 으로 죽은 작업으로 쌓인다. `PaymentRefundNotAllowedException` 에 `message` 생성자 인자(기본값 있음)가, `ConvergeContext` 에 `answeringRefundId`(기본 `null`)가 생겼다.

### 세션 — 안 쓴 후속 토큰 되찾기 · 밀려난 세션 알리기 (2026-12-28)

- `skeleton.auth-session.reuse-unused-successor`(기본 `false`). `true` 면 쓴 토큰을 다시 내밀어도 그 후속이 같은 세션에 있고 아직 안 쓰였으면 시간과 상관없이 같은 후속을 준다(갈래 없음). 후속이 쓰였으면 `reuse-grace` 안이어도 재사용 → 세션 종료. `reuse-memory` 를 정하면 기동이 거부된다(쓴 토큰을 기억하는 동안만 동작하므로). 켜 두면 stage · prod 의 `reuse-grace=0s` 경고가 나지 않는다. **대가**: 주인이 오래 갱신하지 않는 사이 도둑이 옛 토큰을 내밀면 안 쓴 후속을 받고, 그 뒤 번갈아 갱신하는 한 재사용이 탐지되지 않는다(`reuse-grace` 는 유예가 지나면 닫힌다).
- 세션 상한(`max-sessions-per-account`)으로 닫힌 세션의 `/auth/refresh` 는 `401 AUTH.SESSION_EVICTED`(전에는 `AUTH.REFRESH_INVALID`). 만료보다 먼저 본다. 클라이언트는 로그아웃 처리 — 이유만 다르게 보여 줄 수 있다.

### 약관 — 새 판을 알리기만 하는 선택 (2026-12-28)

- `skeleton.legal.reconsent.block-outdated`(기본 `true` = 지금 동작). `false` 면 옛 판에 동의한 채인(`OUTDATED`) 사람은 `missing` 에 들지 않아 막히지 않는다(상태는 `OUTDATED` 로 보이고 동의 기록은 만들지 않는다). 처음 · 철회는 그대로 막는다. 재동의 필터만이 아니라 `ConsentService.requireCurrent` 에도 걸린다.

### 계정 탈퇴 — 소셜 재인증으로 받는 1회용 삭제 표 (2026-12-28)

- 스위치 `skeleton.account.deletion.social-reauth`(기본 `false` = 이전과 같다). 아래 두 가지는 켠 앱에만 있다 — 꺼져 있으면 `delete/reauth` 는 `404 COMMON.NOT_FOUND` 이고 주소가 있는 계정은 메일 코드로 지운다(주소 없는 계정의 소셜 삭제는 스위치와 무관).
- `POST /api/v1/account/delete/reauth {socialReauth}` 가 제공자 코드를 확인하고 5분짜리 1회용 삭제 표(계정 · 세션에 묶임, 세션 id 가 없는 호출은 계정에만)를 준다. 비밀번호가 있는 계정은 `400 ACCOUNT.REAUTH_FAILED`. `POST /account/delete {deletionTicket}` 가 그것을 쓴다. `account-jdbc`(실제 트랜잭션)에서는 표 쓰기 · 상태 변경 · 세션 닫기가 한 트랜잭션이라 마지막 관리자로 거절되면 표도 되살아난다.
- 비밀번호 없는 계정은 주소가 있어도 삭제에 소셜 재인증을 쓸 수 있다(삭제만 — 다른 재인증은 그대로). 정지 · 마지막 관리자 · 삭제 막는 모듈은 코드를 쓰기 전에 거절한다.
- 이메일 · 아이디 게이트 허용 목록에 `POST /account/delete/reauth` 를 더했다.

### 이미지 빌드에서 비밀 파일 빼기 (2026-12-28)

- `.dockerignore` 가 `.env` · 비밀 설정 yml · SSM 덤프 · CI 자격증명 · terraform 상태를 뺀다. 빌드나 실행에 쓰던 파일이 아니라 동작은 그대로다.

### DB 시험 도우미 — 모듈마다 베끼던 것을 방언 모듈 한 벌로 (2026-12-25)

- `-jdbc` 모듈 39개가 `postgresTest` · `mysqlTest` 에 따로 들고 있던 `DbTestcontainers` · `DbTestDatabase` 78개 파일이 `db-postgresql` · `db-mysql` 의 `src/testFixtures` 한 벌씩이 된다. 제품 코드와 시험 내용은 그대로다.
- 트리거를 만드는 모듈(`legal-jdbc` · `audit-jdbc`)은 시험 MySQL 옵션을 `skeleton.test.mysql-options` 로 준다. `TestContainerRulesTest` 가 모듈에 베껴 온 도우미를 막는다.
- **모듈을 복사해 쓰는 앱**이 같이 받을 것: ① `db-postgresql` · `db-mysql` 중 쓰는 쪽의 `src/testFixtures` 와 `build.gradle.kts` ② 루트 `build.gradle.kts` 의 `implementation(testFixtures(project(dialectModule)))` 한 줄. 이 둘이 없으면 새로 받은 `-jdbc` 모듈의 DB 시험이 컴파일되지 않는다. ③ 새 `platform` 을 받으면 ① ② 도 **같은 커밋에서** 받고, 가진 `-jdbc` 모듈 **전부**의 옛 도우미를 지우고 import 를 더한다 — `platform` 의 `TestContainerRulesTest` 가 둘 다 본다. 앱이 직접 만든 `-jdbc` 모듈도 같다.

### 주기 청소 — 한 프로젝트의 실패가 다음 프로젝트를 건너뛰지 않는다 (2026-12-25)

- 프로젝트 모드(`skeleton.projects`)에서 계정 삭제 정리 · 세션 정리 · 업로드 정리(회원 · 비회원) · 게시판 공개 첨부 맞추기가 한 프로젝트에서 실패하면 뒤 프로젝트를 건너뛰던 것을 고쳤다. 실패는 프로젝트 이름과 함께 경고로 남는다. 계정 · 세션 · 게시판은 끝까지 돈 뒤 첫 실패를 다시 던져 깨우기 응답이 전처럼 실패를 알리고, 업로드 정리의 `run()` 은 프로젝트 모드에서 던지지 않고 지운 수만 돌려준다.
- 타이머 등록이 platform 의 `TaskScheduler.repeat` · `ProjectRegistry?.runEach` 로 모인다. 간격 · 첫 실행 · 설정 이름은 그대로다. `SessionPurgeScheduler(간격, SessionPurge)` 생성자는 없어졌다 — `SessionPurgeScheduler(간격) { purge.runOnce() }` 로 부른다.

### 목록 커서 — 같은 변환을 platform 하나로 (2026-12-25)

- `payment` · `point` 가 따로 들고 있던 「시각 · id」 커서 변환이 platform 의 `TimeIdCursor` 하나가 된다. 커서 글자 · 틀린 커서의 `400` 은 그대로라 이미 나간 커서도 계속 읽힌다.
- 친구 초대 목록과 운영 신고 대기열 · 거절 기록은, 읽히지만 DB 가 못 받는 커서(아주 먼 시각 · 제어 문자)에 500 대신 `400` 을 준다.
- 이 두 절의 모듈(payment · point · campaign · moderation · screening · notification · notification-push · notification-legal · storage · board · account · auth-session)을 복사해 쓰는 앱은 **platform 을 먼저 받는다**(위 「DB 시험 도우미」 ① ② ③ 도 함께).

### ai · ai-gemini · ai-anthropic — AI 에게 JSON 답 하나 받기 (2026-12-25)

- 새 모듈 셋(스타터에 없음). `AiClient.answer(지시 + 글 · 그림 + JSON 스키마)` 가 JSON 객체나 이름 붙은 실패(`TIMEOUT` · `HTTP_STATUS` · `REFUSED` · `TRUNCATED` · `BAD_SHAPE` …)와 다시 해 볼 만한지를 돌려준다. 예외를 던지지 않는다.
- 어댑터가 없거나 키가 비면 `DISABLED` 이고 서버는 뜬다. 둘 다 넣으면 `skeleton.ai.provider` 로 고른다. 모델 기본값은 없다 — 키만 있고 모델이 비면 기동 실패.
- 스스로 다시 부르지 않고, 끊긴 연결에서도 다시 보내지 않는다. 프롬프트 · 답 · 키 · 공급자 오류 본문은 로그와 예외에 남지 않는다.
- 용도마다 다른 공급자를 쓰려면 `skeleton.ai.purposes`(공급자: [용도, …]). 시간 상한은 `AiRequest.timeout` 이 어댑터 설정을 이긴다.
- 보내기 직전에 `AiCallGate` 가 막으면 `LIMITED`, 던지면 `INTERNAL` 이고 어느 쪽이든 보내지 않는다. 문은 보낼 공급자와 모델을 받는다. `AiUsageListener` 로 호출마다 용도 · 모델 · 토큰을 받는다 — 답이 없는 호출도 설정한 모델이 채워지고, 연결조차 못 한 호출은 `connected` 가 거짓이다.
- 새 모듈 `ai-usage-jdbc`: 하루 호출 수 · 토큰 수 한도(앱 전체 · 용도별)를 적으면 넘는 호출을 보내지 않고, 날짜 · 용도 · 회사 · 모델별 사용량을 DB 에 쌓는다(`AiUsage.between`). 한도를 안 적으면 세기만 한다. 마이그레이션 `ai_usage` 가 늘고, DB 가 없는 앱에 넣으면 기동이 실패한다.
- `skeleton.ai.provider` 를 채운 앱에서 `purposes` 에 없는 용도가 처음 불리면 용도마다 한 번 로그를 남긴다. 어댑터가 둘이면 `provider` 를 비우고 모든 용도를 적는 것을 권한다.
- 공급자의 `retry-after` 는 `Failure.retryAfter`(하루에서 자름)에, `x-should-retry` 는 `retryable` 에 반영한다. 키가 있는데 `base-url` 이 https 가 아니면 기동 실패(localhost 제외).
- 켜기 전에 처리방침에 외부 AI 전송 · 국외 이전을 적는다([ai](docs/modules/ai.md)).

### board — 신고로 가린 글 · 차단한 사람의 글을 뺀다 (2026-12-25)

- `moderation` · `user-block` 을 함께 쓰면 스스로 이어진다. 둘 다 없거나 꺼져 있으면 응답도 쿼리도 전과 같다. 새 마이그레이션 없음.
- 신고 · 차단의 `kind` 는 `board.post` · `board.comment`. 공개(PUBLISHED)된 것만 가리킬 수 있다. 차단은 신고가 쌓여 자동으로 가려진 것도 **그것을 신고한 사람에게서만** 받는다(나머지는 404) — 문턱을 넘긴 신고 바로 뒤의 `POST /blocks` 가 404 가 아니다(`UserContentSource.findToBlock`, 기본은 `find` 와 같다).
- 신고 처리가 가리면 HIDDEN 이 되고(`ModeratedBy.REPORTS`), 풀리면 **신고 처리가 가린 것만** 되살아난다. 운영자가 게시판에서 직접 가린 것 · 글쓴이가 지운 것은 그대로다.
- **신고로 가린 글은 신고 관리에서 푼다.** 신고 쪽이 아직 숨김인 글 · 댓글을 게시판 운영 경로에서 공개로 되돌리면 `409 BOARD.HIDDEN_BY_REPORTS` — 게시판에서만 풀면 신고 쪽이 숨김으로 남아 새 신고가 쌓여도 다시 가려지지 않기 때문이다. 신고 모듈을 끄면 막지 않는다. 새 포트 `BoardReportHolds`.
- 차단한 사람의 글은 목록 · 전체 수에서 빠지고 상세는 404. 댓글은 자리만 남는다(`status` PUBLISHED 인데 `body` · `authorName` 이 null). 그 댓글에는 답글 · 반응을 달 수 없고 알림도 오지 않는다. 차단한 사람의 글에 달린 답글도 알리지 않는다. 자기 글 목록과 운영자에게는 거르지 않는다.
- 차단이 50명까지인 사람의 글 전체 수는 전체에서 차단한 작성자의 글 수를 빼서 센다(검색이 없을 때) — 큰 게시판에서 빠르다. 차단이 더 많으면 전처럼 한 번에 센다. 결과는 같다.
- 자기 저장소를 쓰는 앱: `PostQuery.excludedAuthors` 를 쿼리에 반영해야 차단이 목록에 먹는다. `hideByReport` · `restoreFromReport` 는 기본 구현이 있다.
- 신고된 글을 임시저장으로 돌렸다가 다시 공개하는 길도 같은 409 로 막는다(글쓴이 · 글 주인의 승인 포함). 임시저장은 신고가 풀려도 임시저장으로 남는다.
- 글쓴이 · 글 주인의 상태 변경이 그 사이 내려진 가리기 · 삭제를 덮지 못한다. **자기 저장소를 쓰는 앱**: `PostChange.unlessModerated` 면 HIDDEN · DELETED 인 글에 쓰지 않고 null, `setStatus(…, ModeratedBy.OWNER)` 는 `postOwnerMayModerate` 가 아니면 null 을 준다.
- 신고 · 차단 대상 id 는 응답에 나간 표기 그대로만 받는다(`"012"` · `"+12"` 는 404).
- 바깥 트랜잭션 안에서 쓴 글 · 댓글(신고 처리가 가린 것 포함)의 공개 첨부 정리는 커밋 뒤 요청 스레드 밖에서 돈다 — 저장소를 기다리는 동안 DB 연결을 붙잡지 않는다. 끊기면 매분 도는 큐가 맞춘다.
- 요청 구동 배포(인스턴스 0대)의 깨우기가 공개 첨부 큐를 맞춘다(`OnRequestTask` `board-public-attachments`) — 전에는 타이머가 없으면 끊긴 정리가 이어지지 않아 가린 글의 사진이 공개로 남았다. 글을 가리다 끊기면 댓글 사진까지 다시 맞춘다(전에는 하루 한 번의 전체 대조까지 남았다).

### moderation — 사용자 신고 경로 (2026-12-25)

- `skeleton.moderation.reports.enabled`(기본 꺼짐): 로그인한 사람이 `POST /api/v1/reports` 로 신고한다. 받으면 언제나 204 — 재신고 · 숨김 여부 · 신고 수를 알려 주지 않는다. 자기 글은 `400 MODERATION.SELF_REPORT`.
- platform: 새 포트 `UserContentSource`(`common.content`) — 종류별로 대상이 있는지 · 이 사람이 볼 수 있는지 · 누가 썼는지 · 사본을 답한다. `board` 가 글 · 댓글의 것을 내고, 다른 종류는 앱이 꽂는다.
- 새 `ModerationListener`: 대상 상태가 바뀐 뒤 같은 트랜잭션에서 불린다. 빈이 없으면 전과 같다.
- 계정이 완전히 지워지면 그 사람이 낸 신고의 `reporter_id` 를 되돌릴 수 없는 표지로 바꾼다. 신고 수와 숨김은 그대로다. 새 마이그레이션 없음.
- 사용자 신고의 사본은 `[note] 메모`(있을 때만) · 빈 줄 · `[content]` 줄 · 글 모양이다. 메모는 제어문자를 지우고 한 줄로 편다. 신고자가 탈퇴하면 메모를 뺀다.
- 자기 저장소를 쓰는 앱: `ModerationStore.anonymizeReporter` 를 구현해야 한다(메모는 `ReportSnapshots.withoutNote` 로 뺀다).
- 켠 앱은 `moderation.changed` 잡의 처리기를 두어야 한다(할 일이 없으면 빈 것). 견본 앱이 신고 · 차단을 켜고 그 본을 둔다.

### 사용자 차단 모듈 추가 — user-block · user-block-jdbc (2026-12-25)

- 글 · 댓글을 가리켜 그 작성자를 차단 · 해제하고 내 목록을 본다(`/api/v1/blocks`, 기본 꺼짐). 차단은 공개 작성자 id 에 걸리고 계정 id 는 응답에 나가지 않는다. 탈퇴하면 양쪽 줄을 지운다. 글을 거르는 읽기 포트 `BlockedAuthors`.
- 새 표 `user_blocks`(두 방언 `V20261224191342__user_blocks`).
- `author-profile` 을 나중에 켜도 옛 차단이 풀리지 않는다 — 계정 id 로 저장된 줄을 그 계정의 첫 프로필로 옮긴다(빈 `userBlockAuthorAdoptionListener`). 자기 `UserBlockStore` 를 쓰는 앱은 `AuthorAdoptionListener` 를 직접 둔다.
- `author-profile` 의 기동 실행기는 계정 하나의 옛 행(글 · 차단)을 모두 옮긴 뒤 다음 계정으로 간다. 하나라도 실패한 계정은 `adopted_at` 을 채우지 않아 다음 목록 조회나 기동이 다시 한다. 프로젝트 모드에서는 프로젝트마다 돈다(전에는 프로젝트 문맥이 없어 돌지 못했다).
- 차단 요청은 한 계정이 한 시간에 60번까지(`skeleton.user-block.rate-limit`, 넘으면 429). 못 찾은 대상도 센다.
- 신고 · 차단 요청의 `kind` · `id`(신고는 `reason` 도)가 비었거나 너무 길면 400 `errors[].field` — 전에는 빈 `id` · 긴 `id` 가 404 였다.

### inquiry — 운영자의 답을 메일로 (2026-12-25)

- `skeleton.inquiry.reply-mail.enabled`(기본 꺼짐, 켰는데 `notification-mail` · `job-queue-jdbc` 가 없으면 기동 실패): 답을 문의한 사람의 답장 이메일로 보낸다. 작업을 답 저장과 같은 트랜잭션에서 넣고, 보낼 때 문의를 다시 읽는다. 문구는 ko · en 내장, `InquiryReplyMails` 빈으로 바꾼다. 문의 원문은 로그인해서 보낸 문의에만 싣는다. 새 마이그레이션 없음.
- **탈퇴하면 문의의 답장 이메일을 비운다**(답장 메일을 켜지 않은 앱도. 전에는 계정 연결만 끊고 이메일은 남겼다). 본문은 그대로 남는다.
- **직접 구현한 `InquiryRepository` 는 `forgetReplyEmail(accountId)` 를 더해야 한다.** 이미 `InquiryReplyListener` 로 메일을 보내던 앱은 둘 중 하나만 쓴다(둘 다면 두 통).

### notification-mail — 멱등 키, 실패 로그의 주소 가리기 (2026-12-25)

- `MailMessage.idempotencyKey`(기본 null): 같은 키는 같은 `Message-ID` 로 나간다. 안 주면 전과 같다.
- 발송 실패 로그의 오류 문장에서 이메일 주소를 가린다(메일 서버의 거절 문장에 받는 주소가 그대로 실렸다). `MailSendResult.detail` 은 그대로.

### review · review-jdbc — 사진 키 한 번에 읽기 (2026-12-25)

- `ReviewStore.photoKeysOf`(기본 구현 있음): 내 리뷰 줄의 사진 저장 키를 사진마다가 아니라 목록 한 쪽에 한 문장으로 읽는다. 응답은 그대로. 직접 만든 `ReviewStore` 는 고칠 것 없다.

### notification-jdbc — 여러 명 저장을 한 번에, 내 알림 목록 색인 (2026-12-25)

- 묶기 열쇠가 없는 이벤트는 받는 사람 200명씩 넣기 한 문장 · 읽기 한 문장으로 저장한다(전에는 한 명에 두 문장). 돌려주는 값과 순서 · 중복 무시는 그대로. 부르는 쪽 트랜잭션이 없으면 묶음 단위로 커밋된다. 묶기 열쇠가 있는 이벤트는 그대로 한 명씩.
- persistence-jdbc: `SqlDialect.insertIgnoreRows`(기본 구현 있음) — 여러 줄 `insertIgnore`. 직접 만든 방언의 `insertIgnore` 가 소문자 ` values (` 를 한 번 쓰는 꼴이 아니면 이 함수도 직접 만들어야 한다(아니면 여러 명 알림 저장이 예외로 끝난다).
- 새 마이그레이션 `V20261224165100__notification_inbox_recipient_index`: `notification_inbox (recipient_id, event_created_at, event_id)`. 목록이 그 사람의 줄을 모두 읽어 정렬하지 않는다. 줄이 많은 표는 한가한 때 배포한다.

### job-queue-jdbc — 종료 신호에 안 돈 잡을 바로 돌려놓기 (2026-12-25)

- 집었지만 시작하지 않은 잡은 도는 잡이 끝나기를 기다리지 않고 신호 즉시 `PENDING` 으로 돌아간다(시도를 쓰지 않는다). 전에는 도는 잡이 끝나야 돌려놓았고 요청 구동은 기다리지도 않아, 강제로 내려가면 시작도 안 한 잡이 시도 1회를 쓴 채 `stale-lock-timeout` 까지 굳었다. DB 가 답하지 않아도 종료를 1초 넘게 더 잡지 않는다. 설정 · 마이그레이션 없음.

### job-queue-jdbc — 정리 간격 분리, `updated_at` 색인 (2026-12-25)

- `skeleton.job-queue.maintenance-interval`(기본 30초): 지난 잠금 복구 · 미처리 종류 확인 · 보관 정리는 이 간격으로만 돈다. 전에는 노는 큐도 `poll-interval`(2초)마다 돌았다. 집기 폴링은 그대로. 죽은 워커의 잡은 `stale-lock-timeout` 뒤 최대 이만큼 더 늦게 돌아온다(전에는 2초).
- 새 마이그레이션 `V20261224165000__jobs_updated_index`: `jobs (status, updated_at, id)` 색인. 보관 정리와 상태를 고른 관리 목록이 표 전체를 훑지 않는다. 줄이 많은 표는 한가한 때 배포한다.

### 빌드 · 시험 — 종료 대기 제거, 빌드 캐시 (2026-12-25)

- `apps/sample` · `apps/api` · `apps/workbench` 시험: `skeleton.scheduler.shutdown-await-termination: 0s`. 멈춰 둔 캐시 컨텍스트가 닫힐 때마다 10초씩 기다리던 것을 없앴다. 운영 기본값(10초)은 그대로.
- `org.gradle.caching=true`. 레포의 다른 파일을 읽는 시험(`platform` · `migration-flyway` · `persistence-jdbc` · `apps/api` · `apps/sample`)에 빠져 있던 입력을 적었다 — 전에는 그 파일만 바뀌면 `UP-TO-DATE` 로 넘어갔다. nightly 전체 빌드는 `--no-build-cache`.

### job-queue-jdbc — 잡 처리 중 일꾼 id 가 바뀌어도 임대 유지 (2026-12-22)

- 폴링 · `runNow` 가 집을 때의 `workerId` 로 임대 갱신 · 종료 · 돌려주기를 한다. 도는 중에 `stop` → `start` 하면 새 id 로 0행이 되어 결과가 버려지고 잡이 다시 돌 수 있었다.

### inquiry-read — 문의 읽기 부품 분리 (2026-12-22)

- 새 모듈 `inquiry-read`: 문의 모델 · `InquiryAdminReader` · JDBC 읽기를 `inquiry` · `inquiry-jdbc` 에서 옮겼다(패키지 그대로, `inquiry` 가 `api` 로 데려온다). 읽기만 하는 앱은 쓰기 쪽 자동설정 · 마이그레이션 없이 이것만 더한다. 직접 `inquiry-jdbc` 의 읽기 빈을 쓰던 앱은 바꿀 것 없음. 다른 앱에서 검증.

### admin-service-relay — 어드민이 앱 api 대신 부르기 (2026-12-22)

- 새 모듈(`skeleton.admin-service-relay`, 기본 꺼짐): method · 경로 허용 목록(`RelayRoute`)과 권한, 경로 조작 차단, 크기 · 시간 상한, https 강제, 앱의 401 · 403 → 502, 쓰기 감사 기록. 받는 쪽은 `admin-service-caller`. `projects` 모드는 프로젝트가 직접 적은 값만 읽는다. 다른 앱에서 검증.
- 익명 · 미인증 `Authentication` 은 401. 권한 거절은 감사 기록에 `DENIED`. `RelayRoute` 의 규칙이나 `handle` 의 routes 가 비면 이유를 말하는 `IllegalArgumentException`. 꺼져 있으면 본문을 읽기 전에 404.

### persistence-jdbc — DB 장애 격리: 503 · 읽기 전용 GET (2026-12-22)

- `skeleton.persistence-jdbc.isolation.enabled`(기본 꺼짐): DB 때문에 못 한 요청만 503 — `DATABASE.UNAVAILABLE` · `DATABASE.STATEMENT_TIMEOUT` · `DATABASE.SCHEMA_BEHIND`(PostgreSQL · MySQL SQLState), 원인 메시지는 싣지 않는다.
- `…isolation.read-only-get`(기본 꺼짐): GET/HEAD 컨트롤러를 읽기 전용 트랜잭션 하나로. 쓰기가 있는 GET 은 `@WithoutReadOnlyGet`(platform) — 모듈의 프로필 목록 · 초대 코드 · AdMob 콜백에 붙였다.
- 읽기 전용 GET 은 연결을 첫 SQL 에서 잡는다(`DataSource` 를 지연 연결로 감싼다). `@WithoutReadOnlyGet` 을 글 상세 · 대기실 상태 · 사진 · 첨부 · 아바타 GET 에도 붙였고, REQUEST 디스패치만 감싼다. 503 은 요청 오류 기록에 남는다.
- 지연 연결에 격리 수준 기본값도 정한다(Hikari 설정, 없으면 PostgreSQL · MySQL url). 비워 두면 DB 에 처음 닿기 전까지 DB 를 안 쓰는 GET 도 `connectionTimeout` 을 기다렸다.
- `@WithoutReadOnlyGet` 을 쓰기가 있는 GET 에 더 붙였다: 영상 조각 목록 · 운영자의 프로필–계정 연결 조회(감사 기록) · `/account/me`(아바타 줄).

### admin-access-cloudflare — Cloudflare Access 뒤의 운영 경로 (2026-12-22)

- 새 모듈 `modules/admin-access-cloudflare`(`skeleton.admin-access`, 기본 꺼짐): `Cf-Access-Jwt-Assertion` 을 앱이 검증하고(서명 · 발급자 · AUD · 만료, 키 회전) 허용 메일만 운영자로 인증한다. `deploy/cloudrun` 에 옵트인 Access 블록(`access_allowed_emails` · `access_team_domain`, 기본 만들지 않음). 다른 앱에서 검증.
- 쓰기 요청은 자기 출처(`Sec-Fetch-Site` · `Origin`)에서 온 것만 받는다(다른 출처 화면은 `allowed-origins`). JWKS 받기 5초 상한.
- `deploy/cloudrun`: Access 와 `cloudrun.monitoring` 을 함께 켜면 경보 중계 `<domain>/_alert-relay` 만 여는 bypass 애플리케이션을 만든다(전에는 Access 가 Monitoring 웹훅을 막았다). Access 비밀 사전 검사가 `secrets` 선언도 본다.
- `deploy/cloudrun`: 같은 경우 업타임 체크의 `<domain><api_prefix>/health` 도 bypass 한다(막혀서 거짓 경보가 계속 왔다). bypass 애플리케이션은 App Launcher 에 내놓지 않는다.
### point · ads-web-rewarded — 포인트 보유 상한 (2026-12-22)

- `skeleton.point.balance-limit`(기본 없음)은 **무료 적립(보상)에만** 건다. 새 `PointWallet.earnReward(…, limit?)` 가 상한을 넘기면 `POINT.EARN_LIMIT` 로 통째로 거절한다(`point` 지급기 · AdMob SSV 가 쓴다). `earn` · `earnWithin` · `PointOperations.earn` · 운영자 조정은 상한을 안 본다. `PointWallet` 을 직접 구현했으면 `earnReward` 를 더한다. 웹 보상형 광고는 가진 양 + 보상량이 상한을 넘으면 세션을 열기 전에(지급 때 걸려도) 409 `ADS_WEB_REWARDED.BALANCE_LIMIT`. `RewardIssuer.isFull(accountId, params)`(기본 false), `PointWallet.balanceLimit` 추가. `PointStore.earn` 에 `balanceLimit` 인자가 늘었다 — 직접 구현한 저장소는 고쳐야 한다. 다른 앱에서 검증.

### ads-admob — 콘솔 「URL 확인」 시험 호출은 200 (2026-12-22)

- 서명이 맞고 광고 단위가 시험 단위(`1234567890`)이며 `user_id` 가 없으면 200, 적립 없음. 서명 확인은 그대로이고 `ad-units` 가 비면 여전히 400. `AdmobSsvVerifier.verify` 의 반환이 `AdmobReward?` 가 됐다(null = 시험 호출) — 직접 부르는 코드는 고쳐야 한다. 다른 앱에서 검증.
- **바로잡음**: 서명은 받은 쿼리 그대로가 아니라 **퍼센트 디코딩한 글자**로 확인한다(구글이 그렇게 서명한다 — 보상 이름이 한글이면 진짜 콜백이 전부 `BAD_SIGNATURE` 였다). 값도 서명된 그 글자에서만 읽는다(구분자를 `%26` 으로 다시 인코딩해 금액을 바꿔 치는 위조를 막는다). 실제 콘솔 호출 원문으로 회귀 시험. 다른 앱에서 실제 콜백으로 검증.

### 배포 이미지 — `ENV LANG=C.UTF-8` (2026-12-22)

- `Dockerfile` · `Dockerfile.crac` · `Dockerfile.native` 실행 단계에 넣었다. 로케일이 없으면 JVM 이 환경변수를 ASCII 로 읽어 한글 값이 U+FFFD 로 깨졌다. CRaC 이미지는 다시 구워야 반영된다. 지킴 시험 `DeployImageLocaleTest`. 다른 앱에서 검증.

### captcha-turnstile — 연결 끊김은 한 번 다시, `idempotency_key` (2026-12-22)

- 연결 풀의 낡은 연결이 끊긴 것(IOException)은 새 연결로 한 번 더 부른다. 두 시도가 같은 `idempotency_key` 를 실어 첫 시도가 토큰을 이미 소비했어도 같은 답이 온다. 타임아웃 값 · 결과 모양은 그대로. 다른 앱에서 검증.

### job-queue-jdbc · booking — CRaC 복원 뒤 인스턴스 id 를 새로 정한다 (2026-12-22)

- 체크포인트에 굳은 값을 복원한 인스턴스들이 함께 썼다: 일꾼은 같은 `locked_by` 로 서로의 임대를 자기 것으로 알았고, 자리 사건 중계는 남의 메시지를 자기 것으로 버렸다. 두 곳 모두 `start()`(복원 뒤 스프링이 다시 부른다)마다 새로 정한다. `skeleton.job-queue.worker-id` 를 직접 정했으면 그대로. `RedisBookingSeatRelay` 생성자의 `instanceId: String` 은 `newInstanceId: () -> String` 이 됐다. 다른 앱에서 검증.

### Cloud Run 배포 — 웹 CNAME 은 Pages 프로젝트의 실제 `subdomain` 을 가리킨다 (2026-12-22)

- `<name>-web.pages.dev` 를 손으로 조립하지 않는다. 프로젝트 이름을 남이 이미 쓰면 하위 도메인에 접미사가 붙어 CNAME 이 남의 사이트를 가리켰다. 다른 앱에서 검증.

### Cloud Run `db: external` — 앱은 풀러, 마이그레이션은 직결 (2026-12-11)

- **동작 변경**: `db: external` 이면 `operator_only` 에 `SPRING_FLYWAY_URL` 도 있어야 한다(없으면 plan 이 거부한다). 앱 연결 `SPRING_DATASOURCE_URL` 은 PgBouncer 트랜잭션 모드 풀러(보통 6432)로, Flyway 는 직결(보통 5432)로 — 풀러로는 DDL · 세션 잠금을 돌리지 않는다. 공용 클러스터의 작은 `max_connections` 를 앱 여럿이 직결로 넘기지 않기 위해서다. 이미 배포한 앱은 비밀 그릇을 만든 뒤 값을 넣고 배포한다. CRaC 이미지는 비밀이 체크포인트에 굳으므로 바꾸면 다시 굽는다. 확인법(`pg_stat_activity.client_addr` 빈값 = 풀러 경유) · 절차: `docs/deploy-cloudrun.md` 1절 4.
- **바로잡음**(2026-12-22): `spring.flyway.url` 만 주면 Boot 는 datasource 계정을 물려주지 않아 기동이 실패한다(다른 앱 dev 실측). `db: external` 이면 `env:` 에 `SPRING_FLYWAY_USER: "${spring.datasource.username}"` · `SPRING_FLYWAY_PASSWORD: "${spring.datasource.password}"` 가 있어야 하고, 없으면 plan 이 거부한다.

### storage-s3 — S3 클라이언트 · 서명기를 처음 쓸 때 만든다 (2026-12-09)

- `S3Client` · `S3Presigner` 빈이 `@Lazy` 가 되고(콜드스타트: 기동 때 SDK 클라이언트 생성이 큰 몫), 프로젝트 모드도 프로젝트마다 `LazyResource` 로 첫 호출에 만들어 종료 때 만들어진 것만 닫는다. 설정 검증(키 쌍 · 지역 · 키 접두사 · OPAQUE 키)은 기동 때 그대로 멈춘다. `S3PresignedStorageService` 생성자가 클라이언트 · 서명기 대신 공급 함수(`clientSource` · `presignerSource`)를 받는다(직접 만들어 쓰던 앱은 `{ client }` 로 감싼다). 앱이 두 빈을 직접 정의해 바꾸는 길은 그대로.

### 레포 스킬 `cold-start` (2026-12-09)

- `.claude/skills/cold-start/SKILL.md` — scale-to-zero 앱의 기동 줄이기 규칙(상시 인스턴스 · 주기 깨우기 금지, TCP 시작 확인, 무거운 연결 부품은 처음 쓸 때 · 배경에서, 운영에 안 쓰는 스타터 빼기, 재는 법). 짝은 react-skeleton 의 `fast-first-paint`.
- `scripts/new-project.sh` 가 `.claude` 중 `skills/` 만 새 프로젝트로 가져간다(나머지 `.claude` 는 전처럼 뺀다).

### admin-service-caller — 통합 어드민의 서비스 자격 호출 모듈 (2026-12-07)

- 새 모듈. 헤더 `X-Admin-Service-Token`(상수 시간 비교) + `X-Admin-Operator` 로 들어온 요청을 설정한 계정 하나로 인증하고, 권한은 `skeleton.admin-service.permissions` 로만 준다(`*` 는 기동 때 거절). `HttpSecurity` · `OperatorAccess` 에 `BeanPostProcessor` 로 붙고, 토큰 또는 계정 id 가 비면 꺼짐(기본). 문서 `docs/modules/admin-service-caller.md`.

### inquiry · inquiry-jdbc · job-queue-jdbc — 통합 어드민용 관리 메커니즘 (2026-12-07)

- `inquiry`: 운영자 답(`InquiryReply`, 문의마다 한 번 — 둘째는 409 `INQUIRY.ALREADY_REPLIED`) · `POST /api/v1/admin/inquiries/{id}/reply`(`inquiry.handle`, 감사 `inquiry.replied` 에 본문 없음) · `InquiryReplyListener`(답 뒤, 던지면 답도 되돌아간다 — `InquiryAdminService.reply` 와 컨트롤러가 `TransactionOperations` 로 저장 · 리스너 · 감사를 한 트랜잭션으로 묶는다) · 읽기 전용 포트 `InquiryAdminReader`(목록 거름 · 쪽 · 상세). 응답 줄에 `reply` 가 붙고 `InquiryRepository` 에 `reply(id, reply)` 가 늘었다(직접 구현한 저장소는 더한다).
- `inquiry-jdbc`: 마이그레이션 `V20261207100000__inquiry_reply.sql`(더하기만 — `reply_body` · `replied_at` · `replied_by`, PostgreSQL · MySQL) · `JdbcInquiryAdminReader`.
- `job-queue-jdbc`: `JdbcJobAdminReader`(목록 · 상세 · 종류×상태 개수, 읽기 전용) · `JobAdminService.retry`(DEAD 만 대기로 — 아니면 409 `JOB.NOT_RETRYABLE`, 없으면 404 `JOB.NOT_FOUND`; 커밋 뒤 일꾼 · `JobWake` 깨우기). 마이그레이션 없음.

### notification-scheduled — 예약 광고 푸시도 프로젝트 광고 게이트로 (2026-12-04)

- `ScheduledPushSweep` 이 전역 게이트 하나 대신 `AdvertisingGates.current()` 로 야간 판정과 「(광고)」 표기를 읽는다(프로젝트가 없으면 지금과 같다). 훑기는 프로젝트 문맥 밖에서 한 표를 모든 프로젝트가 같이 쓰므로, 프로젝트가 자기 `notification.advertising.*` 를 적었으면 기동 때 멈춘다(`AdvertisingGates.projectsWithOwnGate()`).

### account · platform — 재가입 차단 키를 프로젝트별로 (2026-12-04)

- `account.blocks.secret` 을 프로젝트 `config` 에서 읽는다(`ProjectConfigKeys.SUPPORTED`). 프로젝트 문맥이 있고 그 프로젝트가 키를 직접 적었으면 `AccountBlocks` 의 해시(`blocked` · erase 의 차단 행 · 로그인 아이디 해시)가 그 키로 돈다 — 한 프로세스가 여러 앱 DB 를 오가는 운영 도구가 앱이 저장한 차단 행과 맞출 수 있다. 공통 키는 상속하지 않고 안 적은 프로젝트 · 문맥 없는 일은 전역 키 그대로라 기본 동작은 같다. `AccountBlocks` 는 키를 해시할 때마다 읽는 함수로도 받는다(`ByteArray` 생성자는 그대로).

### account · account-password — 운영자 계정 만들기 (2026-12-04)

- `POST /api/v1/admin/accounts`(권한 `account.create`, `AdminService.createAccount`): 이메일 · 비밀번호 계정을 운영자가 만든다 — 이메일은 확인된 것으로 치고 메일은 보내지 않는다, 역할은 `default-roles`, 중복 · 차단 409, 규칙 위반 400, 이벤트 `ACCOUNT_CREATED_BY_ADMIN`. 새 포트 `PasswordRules`(`AccountCore.passwordRules`); `PasswordCredentials` + `PasswordRules` 가 **둘 다** 있을 때만 핸들러가 등록된다(없으면 같은 경로의 `POST` 는 405). `account-password` 의 `PasswordPolicy` 가 `PasswordRules` 를 겸한다.
- 새 설정 `skeleton.account.password.http-enabled`(기본 `true` = 지금 그대로): `false` 면 `account-password` 의 공개 HTTP 경로만 닫고 두 포트는 남긴다 — 가입 화면 없이 운영자만 계정을 만드는 운영 도구용. 닫히는 것은 가입 · 찾기 · 재설정뿐 아니라 로그인한 사용자의 `password/change` 와 정책 조회도 포함한다. 이때 `GET /auth/methods` 의 `signUp.password` 는 `false`.
- 운영자 계정 만들기는 `OperatorAuditLog` 에 `account.account.created`(대상 `account`, 새 계정 id)를 계정을 넣는 트랜잭션 안에서 한 줄 남긴다.

### notification · notification-broadcast — 공지 종류 · 광고 게이트를 프로젝트별로 (2026-12-04)

- `notification.broadcast.{types, channels}` · `notification.push.types` · `notification.advertising.{types, fallback-zone, body-suffix, title-prefix, night-start, night-end}` 를 프로젝트 `config` 에서 읽는다(`AdvertisingGates`, `BroadcastScopes`, `PushTypeScopes`; 목록은 덮기). 공지 검사뿐 아니라 푸시 채널 · 푸시 처리기 · 기본 푸시 factory · 광고 메일이 같은 프로젝트 값으로 돈다(프로젝트 푸시 종류로 푸시가 나가고, 프로젝트에서만 광고인 종류도 야간에 보류된다). 새 설정 `skeleton.notification.broadcast.channels`(선언 빈 없이 허용할 채널 이름). 프로젝트가 없으면 동작 그대로.
- 동의 판정(`consent-type` · `night-consent-type`) · 통지 · 보내는 이 이름(`sender-name`)은 앱 하나에 하나(공통 값) - 프로젝트 `config` 에 적으면 조용히 무시하지 않고 기동이 실패한다. 프로젝트가 광고를 켜려면 공통 `advertising.types` 도 켜져 있어야 하고(동의 어댑터가 그 키로 선다), `body-suffix` 는 그 프로젝트가 직접 적어야 한다(공통 값을 물려받지 않는다). 광고 키를 비워 적은 프로젝트(`types: ""`)는 공통 게이트로 떨어지지 않고 광고가 꺼진다.

### migration — MySQL 인라인 인덱스 표식 (2026-12-04)

- moderation-jdbc `V20261204010000__moderation.sql` · screening-jdbc `V20261204090000__screening.sql`(MySQL, 아직 main 에 없는 파일)의 인라인 인덱스 · unique key · `character set … collate` 를 `/* [jooq ignore start] */ … /* [jooq ignore stop] */` 안으로. 인덱스 내용은 그대로. `migrations.lock` 의 두 파일 해시를 `--rewrite` 로 갱신.

### 스켈레톤 묶음 리뷰 반영 — platform · moderation · moderation-jdbc (2026-12-04)

- 경로 모드(`skeleton.project-routing.mode=path`): 정규형이 아닌 경로(`//` · `/./` · `/../` · 접두사 마디의 `;`)는 `400 COMMON.INVALID_PATH`, 접두사는 정확히 `/apps/{id}`, 서블릿 경로 · pathInfo 는 한 곳에서 만든다. 비동기 재디스패치에서 404 가 나던 것을 첫 디스패치의 프로젝트를 이어 받게 고침.
- moderation: `dismiss` 가 운영자가 가린 대상을 되살리지 않고, 되살릴 때 옛 신고를 다시 세지 않는다(`countSince`). `moderation.changed` 일은 대상 상태뿐 아니라 **미해결 신고 집합이 바뀔 때**(첫 신고 접수 · 세는 신고의 첫 도착 · 인정/기각으로 닫음)도 넣는다. 새 `Moderation.forget(kind, id)`(앱이 글을 영구 삭제할 때). `ModerationStore` 에 `openReportExists` · `forget` 이 더해지고 `insertReport` 는 Boolean 을 돌려준다.
- moderation-jdbc: 신고 · 문턱 조회를 잠금 읽기(`for share`)로(MySQL REPEATABLE READ 의 바깥 트랜잭션에서 중복 · 문턱을 놓치던 것), 중복 키는 `accepted=false`. MySQL `V20261204010000__moderation.sql`(아직 main 에 없는 파일)의 종류 · id · 신고자 열을 `utf8mb4_bin` 으로 — `migrations.lock` 의 그 파일 해시를 `--rewrite` 로 갱신.
- 카탈로그: moderation · screening 의 화면 짝을 `@skeleton/moderation` · `@skeleton/screening` 으로.

### 프로젝트 모드를 넓힘 — 프로젝트마다 DB 서버 · 시간 제한 · 풀, 경로로 판정 — platform · persistence-jdbc · migration-flyway (2026-12-04)

- `skeleton.projects.<id>.datasource` 에 `url` · `connect-timeout` · `statement-timeout` · `min-idle` · `idle-timeout` 추가(모두 비우면 지금처럼 공통 값). 스키마 겹침 검사와 계정 검사는 (DB 서버 url, 스키마) · (서버, 계정) 쌍으로 센다. 프로젝트의 `url` 로 풀 · 마이그레이션이 붙는다.
- `skeleton.project-routing.mode=host|path`(기본 `host`). `path` 면 `/apps/{id}` 로 프로젝트를 정하고 접두사를 떼어 앱에 넘긴다(`hosts` 는 비워도 됨, 모르는 id 는 `404 COMMON.UNKNOWN_PROJECT`).
- `/health` 가 프로젝트 풀을 보지 않게 하려면 Boot 표준 `management.health.db.enabled=false`(문서화만, 기본 그대로).
- `skeleton.project-accounts.verify-on-startup=false` 로 기동 때 계정 검사(= 프로젝트 풀 연결)를 끈다(기본 true, 지금과 같음).
- 시험: `persistence-jdbc` 에 `postgresTest` 묶음(컨테이너 둘로 한쪽 서버 정지 시험).

### 신고 · 자동 숨김 모듈 추가 — moderation · moderation-jdbc (2026-12-04)

신고 접수(신고자당 한 번) · 문턱 자동 숨김 · 대기열 · 인정 · 기각 · 가리기 · 풀기와 `ModerationVisibility`. 상태가 바뀔 때마다 같은 트랜잭션에 `moderation.changed` 일(id 만)을 넣는다(처리기는 앱의 몫). 운영자 경로 `/api/v1/admin/moderation`(기본 꺼짐). 새 표 `moderation_targets` · `moderation_reports`(PostgreSQL · MySQL 마이그레이션 `V20261204010000`). 기본 꺼짐이라 기존 앱은 그대로다.

### screening · screening-jdbc - 글 올리기 전 사전 검사 (2026-12-04)

- 새 모듈 `screening`(+ 저장소 `screening-jdbc`): **기본 꺼짐**(`skeleton.screening.enabled=false`). 사전(종류 · 원문 · 정규화형)을 메모리로 검사하고 `reload()` 로 다시 읽는다. 표 셋(`screening_terms` · `screening_stats` · `screening_rejections`, PostgreSQL · MySQL 마이그레이션 `V20261204090000`, 새 표). 거절 목록은 `(created_at desc, id desc)` 키셋 커서. 운영자 경로 `/api/v1/admin/screening`(`admin.enabled`, 기본 꺼짐 → 404, 권한 `screening.read` · `.manage`), 사전 변경은 `OperatorAuditLog` 에 같은 트랜잭션으로 남는다.
### Artifact Registry 보관 개수 10 → 2 — deploy/cloudrun (2026-12-03)

`deploy/cloudrun/module` 의 이미지 저장소 정리 규칙이 최근 2개(지금 것 + 롤백 하나)만 남긴다. CRaC 체크포인트 이미지는 수백 MB 라 10개면 무료 한도(0.5GB)를 넘는다. 이미 배포한 프로젝트는 다음 `terraform apply` 때 옛 이미지가 지워진다 — 지운 이미지를 가리키는 옛 리비전으로는 롤백할 수 없다. 후보가 연달아 실패하면 남은 2개가 다 실패 이미지가 되어 서비스 중인 이미지가 지워질 수 있으므로, `deploy-cloudrun.yml` 은 이미지를 올린 뒤 실패 · 취소되면 그 후보 이미지를 지운다(서비스 중인 다이제스트이거나 조회에 실패하면 지우지 않는다). 그래서 배포 계정의 이 저장소 역할이 `artifactregistry.writer` → `repoAdmin` 이다 — 다음 `terraform apply` 전까지는 지우기가 경고만 낸다.

### Cloud Run CPU 상시 할당 옵션 — deploy/cloudrun (2026-12-03)

`deploy/app.yaml` 의 `cloudrun.cpu_always_allocated: true` 면 `render.sh` 가 `deploy-flags.txt` 에 `--no-cpu-throttling` 을 더한다(요청이 없을 때도 CPU — 떠 있는 시간 내내 요금이 붙는다). 없거나 `false` 면 `--cpu-throttling` 을 더한다(플래그를 늘 명시한다 — `gcloud run deploy` 는 빠진 플래그를 이전 리비전 값으로 유지해 한 번 켠 뒤 지워도 꺼지지 않는다). 불리언이 아니면 종료 코드 2. **이미 배포한 프로젝트가 받는 동작 변경**: 콘솔이나 gcloud 로 CPU 상시 할당을 손으로 켜 둔 서비스는 이 칸에 `true` 를 적지 않으면 다음 배포 때 다시 요청 중에만 CPU 를 받는다. 설명: `deploy/cloudrun/README.md` · `docs/cloud-run-scale-to-zero.md`.

### CRaC 문서 바로잡기 — native-image (2026-12-03)

`LD_BIND_NOW=1` + `GLIBC_TUNABLES=glibc.cpu.hwcaps=-AVX,-AVX2,-AVX512F,-AVX_Fast_Unaligned_Load,-XSAVE,-XSAVEC` 를 체크포인트와 복원 양쪽에 두면 다른 CPU 기종에서 복원된 실측을 4번 항목에 적었다(옛 서술 「살지 않았다」는 AVX-512 만 끈 경우). 체크포인트 직전 예열 · keep-alive 설명과, 배포 환경의 Cloud Run Job 으로 실제 비밀 · DB 로 체크포인트를 찍는 방식(문서만)을 더했다.

### CRaC 체크포인트 직전 예열 · keep-alive 비우기 — platform (2026-12-03)

`skeleton.crac.warm-up.paths`(공개 읽기 GET 경로 목록, 기본 비어 있음)를 선언하면 `-Pcrac` 로 찍는 체크포인트 직전(`-Dspring.context.checkpoint=onRefresh`, 웹 서버를 열기 전)에 MockMvc 로 그 경로를 `rounds`(기본 3)번 방문한다. `tls-handshake: true` 면 메모리 TLS 핸드셰이크도 한다(기본 꺼짐). 선언이 없으면 아무 일도 하지 않고, `org.crac` 가 클래스패스에 없으면(일반 실행 · 시험 · 네이티브) 빈 자체가 서지 않는다. 방문은 앱의 필터 체인을 타되 원점 관문(`ClientIpFilter`)은 뺀다 — `edge-secret` 모드는 체크포인트 때 비밀을 몰라 403 이다. 끝으로 예열이 JDK 로 연 keep-alive 연결이 닫힐 때까지 기다린다(열린 소켓은 체크포인트를 막는다; `-Dhttp.keepAlive=false` 는 스냅샷에 굳어 복원한 서비스의 keep-alive 도 꺼지므로 쓰지 않는다). 이 스켈레톤으로 만든 다른 앱의 실측: 콜드 첫 요청 1.45s → 0.7s 대. 루트 `build.gradle.kts` 의 `-Pcrac` 는 `spring-test` 도 실행 클래스패스에 올린다. 설정: `docs/config/modules/platform.yml`.

### Cloud Run 기동 확인 기본을 TCP 로 — deploy (2026-12-02)

`render.sh` 가 이제 기본으로 `--startup-probe=tcpSocket.port=<port>,periodSeconds=1,timeoutSeconds=1,failureThreshold=240` 을 낸다. 선언에 `cloudrun.startup_probe: http` 를 적으면 예전처럼 health 경로(아래 2026-11-24 항목) — **이미 배포한 프로젝트가 받는 동작 변경**. 요청이 기다리는 콜드 스타트에서 health 한 번 왕복을 뺀다(Spring 앱은 Flyway 가 먼저 DB 에 붙어 DB 가 죽으면 TCP 여도 기동이 실패한다). 대신 배포 때 미리 뜬 인스턴스의 마무리(포트가 열린 뒤 도는 Runner · Ready 이벤트)가 늘 수 있다 — 고르는 법과 콜드 스타트 줄이는 순서(Next.js SSR 포함)는 `docs/cloud-run-scale-to-zero.md` 3절. 그 밖의 값은 거부(종료 2).

### 문서: Cloudflare 없이 Cloud Run 에 — 직접 둔 엣지 (2026-12-01)

`docs/deploy-cloudrun.md` 7절: 직접 운영하는 엣지(nginx 등)를 `edge-secret` 의 엣지로 쓰는 계약(비밀 · 클라이언트 주소 · 나라 헤더 덮어쓰기, 주소는 Cloud Run 앞단이 붙인 `X-Forwarded-For` 끝 항목 — 앞에 홉이 더 있으면 그만큼 앞, `X-Forwarded-Host` · `-Proto` · `-Port` 는 바깥 값으로 덮어쓰고 `Forwarded` · `X-Forwarded-Prefix` · `X-Real-IP` 는 비우기, 원점 TLS 검사), 비밀 · SHA-256 만들기, `proxy` 모드가 맞지 않는 까닭. `deploy/cloudrun` terraform 은 여전히 Cloudflare 자원을 늘 만든다. 문서만 바꿨다 — 앱 쪽 헤더 이름 설정은 바로 아래 항목.

### edge-secret 의 헤더 이름을 설정으로 — platform · catalog (2026-12-01)

`skeleton.web.client-ip.origin-auth-header` · `client-ip-header` · `country-header`(기본 `X-Origin-Auth` · `CF-Connecting-IP` · `CF-IPCountry`)로 `edge-secret` 모드가 읽는 헤더 이름을 바꾼다. Cloudflare 가 아닌 엣지(Cloud Run 앞에 직접 둔 nginx 등)가 CF 이름을 흉내 내지 않아도 된다. 원점 호스트 자체가 Cloudflare 프록시 뒤에 있으면 Cloudflare 가 아닌 엣지가 `CF-Connecting-IP` 를 실은 요청을 Cloudflare 가 거절하므로, 그때는 다른 이름이 필수다. 바꾸면 CF 이름은 읽지 않는다. `cloudflare` 모드는 그대로 CF 헤더만 읽는다. 이름은 HTTP token(RFC 7230)이어야 하고 셋이 서로 달라야 한다(대소문자 무시) — 비었거나 어긋나면 기동 실패. 카탈로그 공개 읽기의 `Vary` 는 설정한 나라 헤더를 싣는다(`PaymentCountryRouting.countryHeader`). `edge-secret` 은 클라이언트 주소 · 나라 헤더가 정확히 한 값일 때만 믿는다 — 같은 이름 헤더가 여럿이면(엣지가 덮어쓰지 않고 덧붙인 경우) 소켓 주소 · 나라 없음으로 본다. 설정하지 않으면 동작은 그대로다. `docs/client-ip.md` 에서 「나라 헤더는 cloudflare 모드에서만 믿는다」던 문장을 edge-secret 도 읽는다로 바로잡았다.

### 멈춘 WebP 통과 — storage-image (2026-11-25)

`skeleton.storage.image.webp-passthrough=true`(기본 꺼짐)면 `display` 상자 안의 멈춘 WebP 는 `display` 를 다시 인코딩하지 않고 원본 그대로 쓴다(그림 마디만 있을 때 - EXIF · XMP · 다른 마디가 있으면 지금처럼 다시 인코딩). 지금까지는 브라우저가 이미 줄여 올린 WebP 도 JPEG 로 다시 만들어 오히려 커질 수 있었다. `thumb` 은 그대로 만든다(그 디코드가 내용 확인). 짝: `@skeleton/storage` 업로더의 브라우저 WebP 변환 옵션.

### Cloud Run 기동 확인을 HTTP `/health` 로 — deploy · platform (2026-11-24)

`deploy/cloudrun/render.sh` 가 `--startup-probe=httpGet.path=<선언 health, 없으면 /health>,periodSeconds=1,timeoutSeconds=1,failureThreshold=240` 을 낸다. 기본 TCP 확인은 포트가 열리면 기동이 끝났다고 보고, 요청 없는 인스턴스(배포 때 미리 뜬 것)에 CPU 를 거의 주지 않아 마무리가 10~30초 늘어졌다. 확인이 도는 동안은 CPU 가 붙는다. `edge-secret` 모드의 원점 관문은 이제 GET · HEAD `/health` 를 비밀 없이 통과시킨다(확인 요청은 헤더를 싣지 않는다 — 엣지도 이 경로는 열어 두므로 새로 드러나는 것은 없다. CF 헤더는 믿지 않는다). 이미 배포한 프로젝트는 두 파일(`render.sh` 의 플래그 한 줄, `ClientIpFilter.exempt`)을 옮기면 된다.

### 세션 상한을 넘으면 가장 오래 안 쓴 세션부터 닫는다 — auth-session (2026-11-23)

`max-sessions-per-account` 를 넘을 때 닫는 세션을 「먼저 만든 것」에서 「마지막 사용이 가장 이른 것」(LRU)으로 바꿨다. 같은 계정으로 새 로그인이 여러 번 들어와도(자동 시험 · 여러 브라우저) 매일 쓰는 기기의 세션이 밀려나지 않는다. 설정 · 와이어 · DB 변경 없음.

### 재사용 탐지 사건에 UA · 경과 초 — auth · auth-session · account (2026-11-23)

`REFRESH_REUSE_DETECTED` 가 옛 토큰을 내민 요청의 user-agent 와, 그 토큰이 쓰인 뒤 몇 초 만에 다시 왔는지(`reused_after_s`)를 싣는다(계정 사건 `detail` 의 `ua` · `reused_after_s`). 응답 유실(짧다) · 묵은 토큰을 든 다른 클라이언트(길다)를 가를 수 있다. `SessionEvent` 에 기본값 있는 필드 둘을 더했을 뿐이라 듣는 쪽은 그대로 돈다.

### 비밀번호 가입 · 로그인을 모듈로 분리 — account-password · auth-password (2026-11-23)

소셜 · 링크만 쓰는 서비스가 비밀번호 코드를 모듈째 뺄 수 있다. 와이어는 그대로다(경로 · DTO · 에러 코드 · `skeleton.account.*` 설정 · `ReauthInput.currentPassword`, DB 변경 없음). 패키지 이름도 그대로다.

- **`account-password`**: 가입 · 이메일 코드 확인 · 재전송, 비밀번호 찾기 · 재설정 · 변경 · 정책 · 해시, `PasswordSignInMethod`, 로그인 시도 제한 · 기록(`LoginThrottle` · `LoginRecorder`). `account` 에는 `PasswordCredentials` · `ResetLinkIssuer` 포트만 남고, 비밀번호 줄이 있는 시드 계정이 있는데 이 모듈이 없으면 기동 실패다.
- **`auth-password`**: `POST /api/v1/auth/login`(`PasswordLoginService` · `PasswordLoginController` · `RequiredLoginIdentifier` · `AuthNativeHints`).
- **`auth` 에 남은 것**(account-password 가 `LoginHooks` 를 구현하므로 auth-password 로 옮기면 모듈끼리 의존이 생긴다): `LoginHooks` · `LoginAttempt` · `LoginFailure`, 기본 `PasswordEncoder`(BCrypt, 시드 계정 해시용), `AuthTokenResponse` · `InvalidCredentialsException`.
- **옮겨야 할 것**: 앱의 `build.gradle.kts` 에 `implementation(project(":modules:account-password"))` · `implementation(project(":modules:auth-password"))` 두 줄(없으면 가입 · 로그인 경로가 사라진다). **둘은 같이 둔다 · 같이 뺀다** — 한쪽만 두면 한도 고리가 없거나 로그인 경로가 없다. 스타터(`apps/api`)는 둘 다 가진다.
- 시험: 비밀번호 흐름 시험은 두 모듈로 옮겼고, 다른 모듈 시험은 비밀번호 없이 계정을 만든다. 진짜 로그인 + 진짜 한도 · 기록 고리 조합은 `apps/sample` 의 `PasswordLoginHooksIntegrationTest`.

### 출시 전 체크리스트 (2026-11-23)

- **`docs/launch-checklist.md`**: 켠 기능(로그인 · 광고 · 결제 · 메일)별로 방침에 넣을 값 · 업체 개인정보 문의처 · 소셜 앱 dev/prod 분리 · 광고 심사 순서 · 결제 사업자 표시 · 클라우드 계정 준비. 빈 값은 기존 legal 사실 가드(`{{키}}`)로 잡는다 — 새 가드 코드는 없다.

### prod 가 아닌 환경은 검색 색인 금지 (2026-11-22)

- **platform `NoIndexFilter`**: `skeleton.env` 가 `local` · `stage` 면 서버 응답에 `X-Robots-Tag: noindex, nofollow`(오류 응답 포함). 비었거나 `prod` 면 그대로. 늘 등록하고 켤지는 실행 때 정한다(네이티브 AOT). robots.txt `Disallow` 로 막지 않는다 — `docs/deploy.md` §4.

### Cloud Run + Cloudflare 배포 틀 (2026-11-18)

선언 한 장(`deploy/app.yaml`) + `v*` 태그로 GCP Cloud Run(서울, 최소 0 · 최대 1, 네이티브)과 Cloudflare(Pages · Worker · R2)에 올리는 길. 순서와 사람이 할 일은 [docs/deploy-cloudrun.md](docs/deploy-cloudrun.md). 스켈레톤 기본값은 바뀌지 않는다(새 설정은 꺼짐 또는 빈 값).

- **원점 보호** `skeleton.web.client-ip.mode=edge-secret`(platform): `X-Origin-Auth` 의 SHA-256 이 `edge-secret-sha256`(1~2개) 중 하나일 때만 요청을 받고(아니면 403, 값 · 해시는 로그에 없다) 그때만 `CF-Connecting-IP` · `CF-IPCountry` 를 읽는다. 필터는 늘 등록되고 mode 는 실행 때 판정한다(네이티브에서 굳지 않는다). `EdgeSecretExemptPaths` 로 모듈이 정확히 일치하는 POST 경로를 면제한다(job-queue-jdbc 가 깨우기 주소를 낸다).
- **`JobWake` 포트**(platform `common/wake`, 기본 빈 없음): `job-queue-jdbc` 가 잡을 넣으면 커밋 뒤(롤백이면 없음) 그 실행 시각에, drain 이 끝나면 남은 가장 이른 시각으로 깨우기를 예약하고, drain 은 프로세스마다 한 번에 하나(겹치면 `busy: true` + `wake.busy-retry` 뒤 재요청). `notification-scheduled` 의 `ScheduledPushes.schedule` 도 `CREATED` · `REPLACED` 일 때 `runAt` 을 예약한다. `DrainResult.busy` · `WakeResponse.busy` 가 더해졌다. `JobWake` 빈이 없으면 지금 동작 그대로.
- **새 모듈 `job-queue-wake-cloudtasks`**(`JobWake` 의 Cloud Tasks 공급자): 메타데이터 서버 토큰(키 파일 없음), `scheduleTime` 은 지금~29일로 맞춰 올림, 앞선 예약 뒤의 요청은 합치고 HTTP 는 락 밖에서 부른다. 설정 `skeleton.job-queue-wake-cloudtasks.*`(project · region · queue · target-url 이 다 차야 켜지고 실행 때 판정). 보호 환경에서 구글 주소가 기본이 아니거나 target-url 이 https 가 아니거나 깨우기 비밀이 비면 기동 실패. 깨우기 비밀은 태스크 정의에 남으므로 큐 `viewer` 를 따로 주지 않는다.
- **`deploy/cloudrun/`**(terraform + Worker): Artifact Registry · 실행 · 배포 서비스 계정 · WIF · Secret Manager · Tasks 큐 `<name>-drain` · Scheduler `<name>-tick` · Worker `<name>-api-proxy`(`api_prefix` 아래만 원점으로) · Pages · R2. 앞단 LB · VPC 커넥터 · NAT 없음. 래퍼는 `cloud <env> terraform`.
- **배포 워크플로** `.github/workflows/deploy-cloudrun.yml` + `deploy/cloudrun/render.sh`: 선언을 플래그 · env 파일 · 빌드 인자로 바꿔 이미지를 만들고 후보 리비전 → `scripts/post-deploy-check.sh` 통과 뒤 트래픽 100%. 선언 값의 특수 문자는 그대로 전달하고 비밀은 이름만 다룬다.
- **`Dockerfile.native` 빌드 환경**: 빌드 인자 `BUILD_ENV_B64`(`KEY='값'` 줄)로 선언 env 를 빌드 때 읽는다(모듈 켜기/끄기가 빌드 때 굳으므로). 인자가 없으면 기존 빌드와 같다. `render.sh` 는 셸 · 빌드 도구를 바꾸는 예약 이름을 거부한다. `native` 워크플로 `workflow_dispatch` 에 `full` 입력.
- **바깥 감시(선택)** `cloudrun.monitoring`: 선언에 있을 때만 업타임 체크 · 경보 정책 2(업타임 실패, Cloud Run 5xx) · webhook_basicauth 채널 · Discord 중계 Worker(`deploy/cloudrun/alert-relay.js`)를 만든다(기본 꺼짐). `worker.js` 는 GET/HEAD `<api_prefix>/health` 한 경로만 원점 `/health` 로 다시 쓴다(나머지 허용 목록 규칙은 그대로). 켜는 법 · 비용: [deploy/cloudrun/README.md](deploy/cloudrun/README.md).
- 앱 · 배포 쪽 규칙: [docs/cloud-run-scale-to-zero.md](docs/cloud-run-scale-to-zero.md), 설정 [docs/client-ip.md](docs/client-ip.md) · [docs/modules/job-queue-wake-cloudtasks.md](docs/modules/job-queue-wake-cloudtasks.md). react-skeleton 의 Pages 배포 워크플로(`deploy-pages.yml`)는 그 레포에 있다.

### native-image - 이미지 처리 · 포인트 · 광고 확인, 진짜 amd64 실측, ffmpeg 이미지, CRaC 비교 (2026-11-18)

- `tools/native-check-extra` + `scripts/native-smoke-extra.sh`(`native-test.sh --app native-check-extra [--ffmpeg]`): `storage-image`(ImageIO · WebP · CMYK JPEG · 앱 안 ffmpeg) · `point` · `ads-web-rewarded` · `ads-admob` 이 네이티브로 빌드 · 기동 · 흐름 29항목 통과(PostgreSQL 18, 진짜 amd64). `storage-image-imageio` 가 AWT JNI · TwelveMonkeys 힌트(`reachability-metadata.json`)를 낸다 — 없으면 ImageIO 를 처음 쓰는 순간 기동이 실패했다.
- `Dockerfile.native`: 빌드 인자 `FFMPEG=1`(기본 꺼짐)로 실행 이미지에 ffmpeg, `runtime-base` 단계, 실행 파일 곁의 공유 라이브러리(`libawt*.so` 등)까지 복사.
- 선택 `Dockerfile.crac` + `scripts/crac-build.sh`(`-Pcrac`): Zulu CRaC Warp 체크포인트 이미지. 네이티브와 나란히 잰 비교 표와 제약(소켓 · 환경 고정 · 마이그레이션 · 비밀)은 docs/native-image.md. 진짜 amd64 실측으로 docs/native-image.md · docs/cloud-run-scale-to-zero.md 숫자 갱신.

### notification-fcm - 받아 준 메시지 name 을 DEBUG 로 (2026-11-18)

- FCM HTTP v1 이 2xx 로 받은 메시지의 응답 `name`(`projects/<p>/messages/<id>`)을 `FcmSender` 로거에 DEBUG 로 남긴다 — 푸시가 안 왔을 때 "FCM 이 받았는가"를 서버 로그로 가른다. 토큰 · 본문 · 자격증명은 남기지 않고, 응답을 못 읽어도 결과는 그대로 `Delivered`.

### ads-web-rewarded - 웹 보상형 광고(GPT) 세션 (2026-11-18)

- 새 모듈 `ads-web-rewarded`(기본 꺼짐, `skeleton.ads-web-rewarded.enabled=true` + 저장소 `WebRewardStore`): `POST /api/v1/ads/web-rewarded/sessions`(열기 — 상한이 찼으면 409 `ADS_WEB_REWARDED.DAILY_LIMIT`)와 `…/{sessionId}/grant`(한 번만 보상). 서버가 웹 광고 시청을 증명할 수 없어서 1회용 세션 · 최소 경과 시간(`min-elapsed` 7s) · 계정/IP 하루 상한(`account-daily-limit` · `ip-daily-limit`, 기본 없음, 단위는 보상 횟수)으로 남용을 막는다. 보상은 platform `RewardIssuer`(`reward-type: point` 등 — 종류를 정했는데 지급기가 없거나 params 가 틀리면 기동 실패)이거나, 정하지 않으면 앱이 `WebRewardTokens.redeem` 으로 한 번 쓰는 1회용 토큰(저장은 해시). 지급기 · DB 오류는 전부 되돌려 503 `REWARD_UNAVAILABLE`(세션은 열린 채, 카운터는 그대로). 계정 삭제 시 그 계정의 세션과 계정 카운터를 지운다. `ads-admob` 의 상한과는 따로 센다.
- 보관 기한 `skeleton.ads-web-rewarded.retention`(기본 없음 = 지우지 않는다, 2일 미만이면 기동 실패): 켜면 매일 그보다 오래된 세션 · 하루 카운터 줄을 멱등하게 지운다(아직 쓸 수 있는 토큰이 있는 세션은 남김). 저장 포트 `WebRewardStore` 에 `purgeBefore(cutoff, limit)` 가 더해졌다(직접 구현한 앱은 채운다). `ads-web-rewarded-jdbc` 에 새 마이그레이션 `V20261118130000__ads_web_rewarded_retention_index`(세션 `opened_at` 색인).
- 새 모듈 `ads-web-rewarded-jdbc`(PostgreSQL · MySQL, 새 마이그레이션 `V20261118120000__ads_web_rewarded` — 표 `ads_web_rewarded_sessions` · `ads_web_rewarded_daily_counts`, `migrations.lock` 에 잠금): 세션 줄 잠금으로 같은 세션의 동시 보상은 한 번만, 하루 상한은 조건부 `+1`(insert ignore 뒤 `granted < max` 일 때만)이라 동시 요청이 상한을 못 넘기고, 토큰은 조건부 갱신 한 문장으로 한 번만 쓰인다. 지급기와 이 표가 같은 DB 라는 전제는 `reward` 모듈과 같다.
- platform: `DayWindow.containing(now, zone)` — 하루 경계 한 곳(`ads-admob` 이 이것을 쓴다. `AdmobProperties.dayWindow` 의 반환형이 `Pair` 에서 `DayWindow`(`from` · `to`)로 바뀌었다 — 구조 분해 호출자는 그대로).

### point · point-jdbc · ads-admob - 기간 안 적립 상한 · 광고 하루 상한 (2026-11-18)

- `PointWallet.earnWithin`(기간 상한 `PointEarnLimit(max, from, to)` — 같은 계정 · 같은 `sourceType` 적립 합이 넘으면 409 `POINT.EARN_LIMIT`, 아무것도 안 바뀜) · `earnedIn`, `PointStore.earn(limit=)` · `earnedIn`. 합계는 계정 잠금 안에서 세어 동시 적립도 못 넘기며, 그래서 활성 트랜잭션 안에서 부르면 `IllegalStateException`. 기존 `earn` 은 그대로. **직접 구현한 앱은** `PointWallet`(`earnWithin` · `earnedIn`)과 `PointStore`(`earnedIn`)에 메서드를 채운다.
- ads-admob: `skeleton.ads-admob.daily-limit`(기본 없음 = 상한 없음) · `day-zone`(기본 `UTC`, `ZoneId.of` 가 받는 이름). 상한을 넘는 콜백은 적립 없이 200(구글이 다시 보내지 않게).

### apps/video-worker - 로컬 모드 마스터 재생 목록 · 코덱 문자열 (2026-11-16)

- `local --compat` 이 원본 판 + 호환 판을 묶은 `master.m3u8`(실측 `BANDWIDTH` · `AVERAGE-BANDWIDTH` · `RESOLUTION` · `CODECS`, 낮은 단 먼저)을 출력 폴더에 쓰고 manifest 에 `master.path` 를 더한다. manifest 의 각 판에 RFC 6381 `codec`(예 `avc1.640028,mp4a.40.2`)이 더해진다 — 모르는 코덱이면 null 이고 마스터는 만들지 않는다. 소리 판은 마스터에 넣지 않는다. 마스터는 짧은 변 1080 이하 원본 + 그보다 작고 가벼운 같은 코덱 계열 호환 판일 때만 만든다(BANDWIDTH 는 목표 길이 절반 이상으로 묶어 잰 피크).

### video · video-jdbc · apps/video-worker - 소리 전용 HLS 판: 후속 차선 `AUDIO` (2026-11-16)

- 화면 없이 소리만 틀 때 영상 바이트를 받지 않도록, 원본 단 목록을 입력으로 읽어 소리 트랙만 복사(`-vn -c:a copy`, 재인코딩 없음)한 6초 fMP4 HLS 한 판 `a-<16>/index.m3u8` 을 만드는 후속 차선. 호환 단(`COMPAT`)과 같은 상태 흐름 · 재시도(3회) · 올리기 전 검증(영상 트랙 없음 · 소리 트랙 하나 · `aac` · 길이) · 경보를 따르고, 실패해도 영상은 `PLAYABLE` 그대로다. 출력마다 `-map_metadata -1`.
- **기본 꺼짐**: `skeleton.video.audio.enabled=false` — 앱 yml 이 켠다. 켜면 원본 단이 올라가는 순간 소리가 있는 영상을 `QUEUED` 로 줄 세우고(큐 순서 소리 → 호환 → 사다리), 소리가 없는 영상은 설정과 상관없이 `SKIPPED`. 설정을 켠 뒤에는 청소가 이미 올라간 `PLAYABLE` 영상(`NONE`)을 채운다(소리 없음 → `SKIPPED`).
- 저장: 표 `videos` 에 `audio_status` · `audio_key` · `audio_bytes`(새 마이그레이션 `V20261116170000__video_audio_track`, PostgreSQL · MySQL, `migrations.lock` 에 잠금). 기존 마이그레이션은 건드리지 않았다.
- 재생: `PlaybackGrant.audio`(준비됐을 때만 — 비공개는 출입증 경로 아래), 목록 한 줄 `VideoResponse.audio`(트랙 상태). `VideoPlaylists` 의 `isOwnPlaylist` · `allowed` 두 곳 모두 소리 판의 목록 · 조각을 서명한다. 청소(`SWEEP`)의 보존 목록에 `a-<16>/`.
- 일꾼 로컬 모드: `video-worker local <입력 파일> <출력 폴더> [--compat]` — 서버 · 큐 · 토큰 없이 파일 하나를 `o-<16>/` · `a-<16>/`(소리 없으면 안 만든다) · 포스터 · `manifest.json`(경로 · 길이 · 가로세로 · 바이트 · 코덱 · hasAudio, `--compat` 이면 `c-<16>/` 도)으로 만든다. 서버 모드와 같은 계획 · 검증 코드(`Builds`)를 쓰고 올리지는 않는다. 서버 모드의 기동 · 설정은 그대로.
- 운영: 일꾼 차선 `AUDIO`(`VideoLane` 에 추가 — 토큰 발급 · `VIDEO_WORKER_LANES` · 일꾼 기본 차선), 후속 이벤트 `AUDIO_READY`(`VideoEvents.onTrackReady(video, AUDIO)`), 경보 `VIDEO_AUDIO_STALE`(`monitor.audio-stale-after` 2h), 실패 급증 경보에 소리 판 실패도 센다. 이전에 발급한 일꾼 토큰(`REMUX,COMPAT,LADDER`)은 그대로 쓰이되 소리 판은 못 만든다 — 켜는 앱은 `AUDIO` 가 든 토큰을 새로 발급한다. **`AUDIO` 가 든 토큰을 발급하면 이전 버전으로 롤백할 수 없다**(옛 코드는 `lanes` 의 `AUDIO` 를 못 읽는다 — 롤백하려면 그 토큰을 폐기하고 `AUDIO` 없는 토큰을 다시 발급). 배포 선언 `deploy/video-worker.yaml` · `docker-compose.yml` 의 `VIDEO_WORKER_LANES` 에 `AUDIO` 를 넣었고(서버가 설정을 안 켰으면 일이 안 나가 무해), 로컬 부트스트랩 일꾼(`worker-token-sha256`)은 기동 때 이미 있는 줄의 차선도 모두로 채운다(폐기한 줄은 그대로). `VideoWorkerStore` 에 `updateLanes` 가 더해졌다. 저장 포트 `VideoStore` 에 `markAudioReady` · `queueDeferredAudio` · `countAudioQueuedBefore` 가 더해졌다(직접 구현한 앱은 채운다).

### storage-image-ffmpeg - 움직이는 GIF · WebP 표시본을 앱 안 ffmpeg 로 반복 MP4 로 (2026-11-16)

- 새 모듈 `storage-image-ffmpeg`: **기본 꺼짐**(`skeleton.storage.image.ffmpeg.enabled=false`) - 모듈을 넣기만 해서는 지금과 같다(사본 display). 켜면 `storage-image` 의 `AnimatedDisplayConverter` 확장 지점을 채워 `job-queue-jdbc` 작업(`storage.image.ffmpeg.animated`, 마이그레이션 없음)으로 변환한다 - 별도 일꾼 없이, 서버가 여럿이어도 한 번. 사본 display 가 먼저 쓰이고 변환본(`display.mp4`, 투명이면 `display.webp`)은 `AnimatedDisplays.use` 로 `alt` 에 더해진다. 실패하거나 원본보다 작지 않으면 사본 그대로.
- ffmpeg 안전: 입력은 머리 바이트로 가린 gif · webp 뿐(`-protocol_whitelist file` · `-format_whitelist` · `-codec_whitelist` · `-f` 고정), 프로세스 시간 상한(`timeout`) · 입력 바이트 상한(`max-source-bytes`) · 그림 크기 상한(`max-pixels` 4096 x 4096) · 스레드(`threads` 2) · 출력은 원본 크기에서 멈춤. 원본 메타데이터는 변환본에 남지 않는다. 인코딩 기본값은 `-an` · libx264 `crf 27` · `veryfast` · `yuv420p` · 짝수 크기 · `faststart`(`crf` · `preset` · `pixel-format` 설정). 움직이는 WebP 입력은 ffmpeg 8.0 이상. `video` 의 같은 자리 구현과 둘 다 켜면 이 모듈이 이긴다. 문서 `docs/modules/storage-image-ffmpeg.md`.

### app-control · app-control-jdbc - 재배포 없이 끄고 켜기: 기능 스위치 · 점검 모드 · 모바일 최소 버전 (2026-11-16)

- 새 모듈 `app-control`(+ 저장소 `app-control-jdbc`): **기본 꺼짐**(`skeleton.app-control.enabled=false`). 값은 표 하나(`app_control_entries`, PostgreSQL · MySQL 마이그레이션 `V20261116150000`, 새 표)에 두고 짧은 캐시(`cache-ttl` 5초)로 읽는다 — 만료 뒤 첫 읽기가 표 전체를 쿼리 한 번으로 통째로 바꿔 끼우고, DB 를 못 읽으면 직전 값을 그대로 쓴다(한 번도 못 읽었으면 중립). 바꾼 인스턴스는 바로, 다른 인스턴스는 `cache-ttl` 안에 같은 값을 본다.
- 기능 스위치: 코드 입구 `FeatureFlags.isEnabled("키", default = false)`, 컨트롤러는 `@RequireFeature("키")`(클래스 · 메서드, 꺼지면 `404 APP_CONTROL.FEATURE_DISABLED`). 켜짐 / 꺼짐 둘뿐 — 사용자 · 비율 단위 단계적 공개는 없다. 스위치마다 `clientVisible`(기본 false)이 있어 true 인 것만 클라이언트 설정에 실린다.
- 점검 모드: 켜면 통과 경로 밖의 모든 요청이 `503` + `Retry-After`(끝 예정이 있으면 남은 초, 없으면 `maintenance.retry-after` 5분) + `APP_CONTROL.MAINTENANCE`(안내 문구)로 막힌다. 보안 체인 앞의 필터라 로그인 전 요청도 막고, `/health/**` · `/api/v1/auth/**` · `/api/v1/admin/**` · 설정 경로 · CORS preflight 는 통과한다(`maintenance.pass-paths`). 경로는 `RequestPaths` 로 읽는다.
- 모바일 최소 버전: 플랫폼(`android` · `ios` · `web`)마다 최소 · 권장 버전과 `https` 스토어 주소. 버전은 `1`~`4`칸 숫자를 칸마다 숫자로 비교한다(`1.10` > `1.9`); 서버는 `recommended >= min` 만 확인하고 낡은 앱의 요청을 거절하지는 않는다(클라이언트가 설정을 읽어 판정).
- 클라이언트 설정 `GET /api/v1/app/config`(`config.enabled`, 기본 꺼짐 → 404): 익명 · 점검 중에도 열림. 운영자 경로 `/api/v1/admin/app-control`(`admin.enabled`, 기본 꺼짐 → 404, 권한 `app-control.read` · `.write` 기본 역할 없음): 스위치 · 점검 · 플랫폼 버전을 바꾸고, 바꾼 것은 같은 트랜잭션에서 `OperatorAuditLog` 에 남는다(`app-control.flag.updated` …, 점검 문구 같은 글은 싣지 않는다). 계약: `docs/app-control-http-contract.md`, 모듈: `docs/modules/app-control.md`.
- 플랫폼 버전: `PUT` 은 통째로 바꾸고(주지 않은 칸은 지워진다, `android` · `ios` 는 최소 버전이 있으면 스토어 주소도 필수) `PATCH` 는 준 칸만 바꿔 나머지를 유지한다(배포 스크립트용); 없는 플랫폼 `DELETE` 는 404, 감사 action 은 `app-control.platform.updated|deleted`. 읽기는 프로젝트마다 한 명만 DB 를 읽고 나머지는 직전 값을 바로 받으며 만료는 읽기가 끝난 시각부터 센다(느리게 실패하는 DB 가 요청을 줄 세우지 않는다). 지난 `endsAt` 은 클라이언트 설정에서 빼고, `ProjectUnscopedPaths` 도 점검 중 통과한다.

### account · account-jdbc · audit-jdbc · coupon-jdbc · docs - 리뷰 반영 (2026-11-16)

- 감사 기록의 트랜잭션 설명을 사실대로: `audit-jdbc` 는 호출자가 연 트랜잭션에 합류할 뿐이라 **쓰기 트랜잭션 안에서 부른 곳만** 행동과 함께 커밋 · 롤백된다. 서비스 호출이 커밋된 뒤 컨트롤러가 따로 부르는 곳(여럿)은 기록이 실패하면 행동이 남는다 — 알려진 한계로 `docs/modules/audit-jdbc.md` 에 적었다(호출처 정리는 이번 범위 밖).
- 쿠폰 현황 한 화면에서 상태별 수(`stats()` 의 발급 · 사용 …)도 시험 계정을 뺀다(`JdbcCouponStore.countByStatus`) — 이미 빼던 할인 합계와 맞춘다. 생성자 끝의 `TestAccountFilter`(기본 `NONE`)로 호환된다.
- 보관 기한 지우기는 기준에 하루 여유를 둔다(앱 · DB 시계가 어긋나도 `retention=30d` 가 트리거 경계에 걸려 거절되지 않게). 운영자 조회 검증은 `PageQuery` 와 같은 Bean Validation(`400 Validation failed` + `errors[]`). `AuditOrigin`(접속 IP · 기기 정보를 싣는 빈)은 Spring Security 가 없어도 선다.
- `account_test_marks`(MySQL)에 주석만 더해 `migrations.lock` 의 그 파일 해시를 `--rewrite` 로 새로 잠갔다(아직 어디에도 배포 전 — 의미 변화 없음).
- 속도 제한 문서: 메모리 저장소 경고는 계정 한도(`AccountDeployGuard`)와 경로 필터(`RateLimitDeployGuard`)에 이미 있고 그 밖의 모듈 한도만 경고가 없다. Redis 접두사는 `skeleton.redis.key-prefix`.
### platform · redis-rate-limit · apps/sample - 민감 경로 속도 제한: 예시 · 인스턴스 0~N대 주의 (2026-11-16)

- **스켈레톤 기본은 그대로다**(코드 변경 없음). 가입 · 로그인 · 인증 코드 · 비밀번호 찾기 · 로그인 링크 · 메일 폭탄의 한도는 이미 모듈에 있고 기본으로 켜져 있다 — 키와 모듈 기본 값을 표로 모으고, 조이는 앱 yml 예를 `docs/cloud-run-scale-to-zero.md` 「민감 경로 속도 제한」에 적었다.
- 그 한도들은 `RateLimitStore` 의 **인스턴스마다 따로인 메모리**에서 센다: Cloud Run 에서 인스턴스가 N대면 한도가 약 N 배로 느슨해지고, 0대로 내려가거나 새 리비전이 되면 카운터가 사라진다. `RateLimitDeployGuard` 는 `skeleton.web.rate-limit` 을 켠 앱만 경고하므로 모듈 한도만 쓰는 앱은 이 문제에 경고가 없다는 점도 적었다. 고치는 길: `redis-rate-limit`(경로 필터뿐 아니라 **모듈의 한도 전부**를 공유시킨다 — 문서 · 능력 카탈로그의 「필터를 켤 때만 쓰인다」는 틀린 설명을 고쳤다), 앞단 규칙, 캡차, N 배가 돼도 괜찮은 값. `skeleton.web.rate-limit` 은 규칙이 하나라 목록의 경로가 한 카운터를 나눠 쓴다 — 읽기 규칙과 섞지 않는 이유와 민감 경로 전용 예.
- `apps/sample`: `application.yml` 이 모듈 기본보다 조인 값을 명시한다(가입 IP 5/h · 로그인 IP 20 · 식별자 5 / 10m · 인증 코드 입력 IP 20/h · 비밀번호 찾기 · 로그인 링크 IP 5/h). local 프로필은 한 IP 라 풀어 두고(`application-local.yml`), 시험은 모듈 기본으로 되돌려 돈다(`src/test/resources/config/application.yml`). `SensitiveRateLimitConfigTest` 가 이 키들이 실제로 바인딩되는지 본다(잘못 적은 키는 스프링이 조용히 무시한다).
### audit-jdbc · platform - 운영자 감사 기록을 DB 에 남기고 조회한다 (2026-11-16)

- 새 모듈 `audit-jdbc`: `OperatorAuditLog`(`platform`, 지금까지 아무것도 안 남기는 `NoOpOperatorAuditLog` 뿐이었다)의 DB 구현. 붙이면 그 기본 대신 서고, 앱이 같은 타입의 빈을 두면 물러난다. 표 `operator_audit_log`(PostgreSQL · MySQL 마이그레이션 `V20261116130000`, 새 표): 누가(`actor_id`) · 언제 · 무엇을(`action`) · 대상(`target_type` · `target_id`) · 결과(`result`) · 접속 IP · 기기 정보(지금 처리 중인 요청에서 읽는다 — IP 는 `skeleton.web.client-ip` 규칙) · `detail`(JSON). **더하기만 한다**(`legal-jdbc` 동의 기록과 같은 트리거 방식): 고치기는 항상 막고, 지우기는 기록한 지 30일이 안 된 줄을 막고, PostgreSQL 은 `TRUNCATE` 도 막는다. 기록은 호출자가 연 트랜잭션에 합류한다(쓰기 트랜잭션 안에서 부른 곳만 행동과 함께 커밋 · 롤백된다). MySQL 은 트리거를 만들므로 binlog 가 켜져 있으면 `log_bin_trust_function_creators=1` 이 필요하다(`legal-jdbc` 와 같다).
- 운영자 조회 `GET /api/v1/admin/audit-logs`(**기본 꺼짐** `skeleton.audit.admin.enabled=false` → 404, 권한 `audit.read` — 기본 역할 없이 전권만): 기간(`from` 포함 · `to` 미포함) · 운영자(`actorId`) · 대상(`targetType` · `targetId`) 필터, 새것부터 커서(`cursor`, `size` 1~100). 읽기 전용 — 고치거나 지우는 경로가 없다.
- 보관 기한 `skeleton.audit.retention`(**기본 없음 — 지우지 않는다**): 정하면 그보다 오래된 줄을 하루 한 번 1000줄씩 지운다(`scheduler` 모듈 또는 요청 구동 모드가 없으면 기동 실패). **30일 미만이면 기동 실패**(트리거가 30일 안의 줄을 못 지우는 같은 값).
- `platform`: `OperatorAction` 에 `result: OperatorResult`(`SUCCESS` 기본 · `DENIED` · `FAILED`)가 늘었다. **호환 변경 없음** — 마지막 인자에 기본값이 있어 기존 호출은 그대로 `SUCCESS` 다. 거절 · 실패를 남기려는 호출자는 롤백되는 트랜잭션 밖에서 부른다(`docs/modules/audit-jdbc.md`). 설명: `docs/modules/audit-jdbc.md` · 설정 `docs/config/modules/audit-jdbc.yml`. 시험: `modules/audit-jdbc` — 수정 · 삭제 거절 · 롤백 동행 · 보관 기한 · 필터 · 커서가 두 DB, 권한(익명 401 · 무권한 403)이 `AuditAdminWebTest`.

### account · platform · account-jdbc · payment-jdbc · coupon-jdbc · auth-session-jdbc - 운영 시험 계정 표시와 집계에서 빼기 (2026-11-16)

- 운영자가 계정을 「시험 계정」으로 표시한다: `PUT` · `DELETE` · `GET /api/v1/admin/accounts/{id}/test-account`(`skeleton.account.admin.enabled=true` 일 때만 — 켜고 끄기는 `account.manage`, 읽기는 `account.read`, 멱등, 없는 계정 404 · 지워진 계정 표시 410). 바뀔 때마다 `OperatorAuditLog` 에 `account.test-mark.set` · `account.test-mark.cleared` 한 줄(같은 트랜잭션, 이미 그 상태면 기록 없음). 저장은 새 표 `account_test_marks`(계정당 한 줄 — 누가 · 언제, PostgreSQL · MySQL 마이그레이션 `V20261116100000`, 새 표라 옛 버전이 그대로 돈다) — `Account` 모델 · 로그인 · 권한은 그대로다.
- 집계에서 빼는 공통 자리 `TestAccountFilter`(platform `common/account`): `notTestSql(accountColumn)` 이 질의에 `and` 로 붙이는 SQL 조건을 돌려주고 `account-jdbc` 가 표시 표를 읽는 구현을 낸다(없으면 `TestAccountFilter.NONE` — 아무도 안 뺀다). 건 곳: 대시보드 신규 가입 · 가입 묶음(퍼널) · 활성 이용자 · 순매출(결제 · 환불) · 결제 건수 · 쿠폰 사용 수 · 쿠폰 순위, 쿠폰 현황(상태별 수 · 할인 합계 `DiscountTotals`), 공지 대상 `all`. 건 규칙과 안 건 곳(역할을 직접 고른 `role` 대상 · 장부 · 계정 한 명 보기)은 `docs/modules/platform.md`. 새 집계는 같은 조건을 붙이면 된다. 이 레포에는 포인트의 전체 통계가 없어 걸 곳이 없다.
- 운영에서 시험 결제: 실키로 소액 결제 → 환불, 계정은 시험 계정으로 표시(결제사 쪽 거래는 남는다) — 결제 면제 · 테스트 키와의 차이는 `docs/modules/payment.md` 「운영에서 시험 결제」. 배포 후 점검 계정(`scripts/post-deploy-check.sh`)도 이 표시를 쓴다(`docs/deploy.md`).
- **호환 변경**: 집계 클래스(`SignedUpMetric` · `SignedUpCohort` · `ActiveUsersMetric` · `NetRevenueMetric` · `PaidCountMetric` · `CouponUsedMetric` · `CouponTopUsedRanking` · `JdbcDiscountTotals` · `JdbcAccountAudiences.all`)의 생성자 끝에 `TestAccountFilter` 인자가 기본값 `NONE` 으로 늘었다 — 직접 만드는 코드는 그대로 돈다. 표시를 한 계정이 없으면 숫자는 그대로다.

### alert - 웹 · 앱 기기에서 난 오류를 요청 ID 와 함께 받아 로그와 경보로 잇는다 (2026-11-16)

- 새 공개 경로 `POST /api/v1/client-errors`(`alert` 모듈 안, **기본 꺼짐** `skeleton.alert.client-errors.enabled=false` — 꺼져 있으면 경로 자체가 없다). 로그인 없이 받는다(로그인 화면의 오류도 알아야 한다). 남용 막기: 호출자(IP)마다 `per-client` 건 / `window`(기본 10건 / 1분, `RateLimitStore` 빈이 있으면 그것을 공유)를 **본문을 보기 전에** 센다(429 + `retryAfterSeconds`), 본문 `max-body-bytes`(16 KiB) 초과는 읽지 않고 413, 모양이 아니면 400, 필드마다 길이 상한(message 500 · stack 4,000 · route 200 …), 틀린 형의 값 · 모르는 필드는 버린다. 민감값 제거: route 의 쿼리 · 조각, 글 속 URL 의 쿼리, `Bearer` · JWT 모양 · `…token=` / `…secret=` / `…password=`(`LogMasker`), 이메일, 제어 문자(로그 줄 위조 방지). 답은 `204`.
- 받은 것은 로그 `skeleton.client-error`(WARN) 한 줄 — 필드는 key-value(`clientPlatform` · `clientRoute` · `clientRelease` · `clientTraceId` · `clientCount` · `clientStack` …)로 달려 구조화 로그에 그대로 실린다. `clientTraceId` 는 그 기기가 **마지막으로 보낸 API 요청**의 traceId 라 같은 값으로 그 요청의 서버 로그를 함께 찾는다. 표는 없다.
- 새 경보 종류 `CLIENT_ERROR_SURGE`(WARN): `surge.window`(5분) 안에 `surge.threshold`(10)건 이상 몰리면 경보 하나(건수 · platform · release · 최근 traceId 만 — 호출자가 쓴 message · route 는 로그에만)이고 `OwnerAlerts` 가 최소 간격(15분)으로 다시 접는다 — 보고마다 경보를 내지 않는다. 설정 `skeleton.alert.client-errors.*`(`docs/config/modules/alert.yml`), 설명 `docs/alert.md` 「Errors from the user's device」. 보내는 쪽: react-skeleton `@skeleton/api-client` 의 `createErrorReporter`, flutter-skeleton `skeleton_error_report`(둘 다 `ErrorReporter` 인터페이스 뒤라 나중에 Sentry 로 바꿔 끼울 수 있다).

### deploy - 배포 후 자동 점검 `scripts/post-deploy-check.sh` (2026-11-16)

- 배포된 주소(인자)에 `/health`(`--wait` 초 동안 재시도 — 콜드스타트) → 시험 계정 로그인(`SMOKE_EMAIL` · `SMOKE_PASSWORD`) → 받은 토큰으로 `GET /auth/me` 를 찔러 보고, 어긋나면 종료 1(사용법 오류는 2). 후보 리비전 태그 주소를 그대로 받고, 헤더로 고르는 앞단은 `-H '이름: 값'`(여러 번)이 모든 요청에 붙는다. 비밀번호 · 토큰은 출력하지도 어떤 프로세스의 인자로 넘기지도 않는다(0600 임시 파일). `-H` 값은 스크립트 인자라 `ps` 에 보이므로 비밀 헤더는 `SMOKE_HEADERS_FILE`(예: 비공개 Cloud Run 의 `X-Serverless-Authorization`)로 준다. `Authorization` 헤더는 로그인 토큰이 쓰므로 받지 않는다. `native-smoke.sh` 는 시험용 서버 전체 흐름이라 재활용하지 않았다. 쓰는 법: `docs/deploy.md` 「배포 후 자동 점검」, Cloud Run 후보 흐름: `docs/cloud-run-scale-to-zero.md`. 가짜 서버로 증명: `PostDeployCheckScriptTest`(`modules/platform`).

### migrations - 옛 버전을 깨는 새 마이그레이션을 CI 가 잡는다 (expand/contract) (2026-11-16)

- 새 `scripts/migration-risk.pl`(+ `MigrationRiskTest`, CI 한 줄): 후보 리비전 · 롤링 · 롤백 동안 옛 버전이 같은 DB 를 쓰므로, `migrations.lock` 의 `baseline` 보다 새 마이그레이션이 컬럼 · 표 삭제, 이름 변경, 기본값 없는 `NOT NULL` 컬럼 추가, `SET NOT NULL`, 타입 변경, 제약(UNIQUE · CHECK · FK · PK) 추가, `TRUNCATE` 를 하면 실패한다(PostgreSQL · MySQL). `drop default` · `drop view/type/sequence/function/schema` · enum `rename value` · `set schema` 도 잡는다. 문자열 · 주석 처리: MySQL `#` · 백슬래시 이스케이프 · PostgreSQL `E'…'` · `$tag$` 달러 인용(안은 읽지 않는다). 의도한 contract 단계는 파일 안 `-- allow-destructive: <이유>`(이유 필수). 같은 파일에서 만든 표 · 더한 NULL 허용 컬럼의 UNIQUE 는 통과. 찍은 프로젝트는 찍은 시점이 기준선이라 앱이 더하는 마이그레이션부터 검사한다(`test-new-project.sh` 가 확인). 절차: `docs/schema-management.md` 「Rolling deploys」. 기존 마이그레이션 · 잠금은 그대로다(검사를 통과한다).

### request-routing · platform · event-kafka - 내 요청만 후보 · 로컬 서버로 보내는 머리표 라우팅 (2026-11-16)

- 새 모듈 `request-routing`(**기본 꺼짐** `skeleton.routing.enabled=false`, 꺼지면 빈 · 필터 · 커스터마이저가 하나도 없다): 직원이 `baggage: route=<서비스>:<대상>` 을 실어 보내면 서비스들이 표시를 이어 넘기고 허용 목록(`skeleton.routing.services`)의 후보 · 로컬 주소로 그 요청만 보낸다. 표시엔 **이름만** 싣고 주소는 설정에서만 정한다(대상 `url` 은 http · https 원점만, 아니면 기동 실패). 권한 `routing.use` · `routing.window`(기본 역할 없음), 오류 코드 `ROUTING.*`.
- `platform`: 표시 모양 `RouteBaggage`(`baggage` 의 `route` 멤버 파싱 · MDC `route` 복원). `event-kafka`: 발행 때 MDC 에 `route` 가 있으면 메시지 머리 `baggage` 에 싣는다(다른 멤버는 그대로).
- 로컬 대상(`local: true`)은 관리 API 로 연 창 안에서만 닿는다 — 창 판정 포트 `LocalRouteWindowStore` · 캐시 판정 `LocalRouteWindow`(저장소가 없으면 늘 닫힘). 설계: `docs/superpowers/specs/2026-11-16-request-routing-design.md`, 모듈: `docs/modules/request-routing.md`.
- 입구 서비스가 대상일 때(`service` 를 적은 서블릿 앱): 표시가 이 서비스의 다른 인스턴스를 가리키면 요청을 통째로 넘기고(JDK `HttpClient`, 응답은 읽는 대로 흘려 SSE 도 한 줄씩) 이미 한 번 넘긴 요청이면 508 `ROUTING.LOOP`, 대상이 안 닿으면 502 `ROUTING.TARGET_UNREACHABLE`.
- 로컬 창 관리 API `GET` · `POST` · `DELETE /api/v1/admin/routing/local-window`(**기본 꺼짐** `skeleton.routing.admin.enabled=false` → 404, 권한 `routing.window`): 1~480분(`local.max-window` 가 더 짧으면 그쪽) · 사유 필수, 저장과 감사(`routing.local-window.opened` · `closed`, 사유는 싣지 않는다)는 한 트랜잭션. 창 표는 「그 서버가 쓰는 DB 의 표」일 뿐이라 서버들이 DB 하나를 같이 쓰면 한 번 열면 전부 적용된다.
- 새 모듈 `request-routing-jdbc`: 창 저장소의 DB 구현(표 `routing_local_windows`, PostgreSQL · MySQL 마이그레이션 `V20261116140000`, 새 표). `skeleton.routing.enabled=true` 일 때만 선다. 설명: `docs/modules/request-routing-jdbc.md`.
- `job-queue-jdbc` 차선: 새 열 `jobs.lane varchar(40) null`(마이그레이션 `V20261116160000`, 두 방언, 열 추가만이라 옛 줄 · 옛 코드와 함께 돈다)과 포트 `JobLanes`(기본 `NONE` - 빈을 안 두면 동작 그대로). 차선 일꾼은 자기 차선의 잡만 집고 정리 일(스테일 복구 · DEAD 유예 · 보관 정리)은 하지 않으며, 기본 일꾼은 차선 없는 잡과 `skeleton.job-queue.lane-grace`(기본 `1h`)보다 오래 기다린 차선 잡을 집는다. `schema.sql` 모드는 `jobs` 복사본에 `lane` 열을 더한다. 문서: `docs/job-queue-jdbc.md`.
- 비동기 잇기(`request-routing` 의 선택 통합, `job-queue-jdbc` · spring-kafka 는 `compileOnly`): `routingJobLanes`(`JobLanes`)가 믿은 표시의 이 서비스 대상을 잡의 차선으로 적고 후보 일꾼은 그 차선만 집는다. Kafka 는 `routeKafkaContainerCustomizer` 가 `RouteRecordInterceptor` 를 달아 원래 서버는 자기 서비스 몫 표시 레코드를 건너뛰고 후보는 자기 이름 표시만 받는다(소비 그룹 `<원래>-<instance>` · `auto.offset.reset=latest`, 앱이 `ContainerCustomizer` 를 따로 두면 이 빈은 서지 않으니 그 안에서 `RouteKafkaContainerCustomizer` 를 부른다). 둘 다 `skeleton.routing.enabled=true` 일 때만이다.
- 배포 가드 `requestRoutingDeployGuard`(환경과 상관없이): `instance` 를 적은 인스턴스가 원래 서버 몫을 가로채거나 운영 DB 를 건드리는 구성(`service` 없음 · 스케줄러 `mode` ≠ `external` · 차선 없는 큐 일꾼 · 라우팅 꾸미개 없는 Kafka 리스너 · Flyway 켜짐)과 `local.max-window` 8h 초과 · 저장소 없는 `admin.enabled` 는 기동 실패, 메시지엔 속성 이름만. 로컬 대상이 있는데 창 저장소가 없거나 큐 일꾼에 `route` 키가 없으면 경고.
- 쓰는 법 문서 `docs/request-routing.md`: 원래 서버 · 후보 · 로컬 고리(Cloudflare 고정 이름 터널 + Access 서비스 토큰, 운영 DB · 비밀을 쓰고 쓰기가 실제로 일어난다는 경고) · 창 열고 닫기(curl · 서비스 목록 도는 예) · 큐 · Kafka · 한계. 후보 배포 스크립트 · 되돌리기는 만들지 않았다.
- 넘기기 고침(리뷰 반영): HTTP/2 대상의 가짜 머리 `:status` 를 응답으로 옮기지 않고, 대상 응답 머리가 입구가 이미 붙인 CORS · 보안 머리를 덮어쓰며(중복 방지), 들어온 `Baggage` 대문자도 한 줄로 갈아 끼운다. 이 서비스가 `services` 에 없는데 자기를 가리키는 표시는 조용히 직접 처리하지 않고 `ROUTING.UNKNOWN_TARGET` 400, 경로 · 쿼리를 URI 로 못 만들면 500 대신 `ROUTING.MALFORMED` 400. 한계(form 본문 · `X-Forwarded-*` · SSE 스레드)는 `docs/modules/request-routing.md` 에.
- Kafka 거르기 고침(리뷰 반영): 시작 직전에 실제 리스너 컨테이너를 돌며 라우팅 거르기(와 후보 그룹)가 달렸는지 확인해 안 달렸으면(앱이 자기 `ConcurrentKafkaListenerContainerFactory` 를 둔 경우) 기동 실패, 후보의 배치 리스너도 기동 실패. 응답의 `Set-Cookie` 는 늘 덧붙인다. 배포 가드 시험의 가짜 `Flyway` · 스케줄러 클래스를 자기 패키지 이름으로 바꿨다(가드가 클래스 이름을 생성자로 받는다). 스펙 · 계획 문서를 함께 커밋.

### notification-broadcast - 앱 세그먼트로 보내기를 문서로 못박고, 대상을 비우면 전체 (2026-11-16)

- 대상 고르기는 이미 `AudienceSource`(앱이 빈 하나로 등록 · 계정 id 오름차순 키셋 `page` · `count` · 보낼 때마다 다시 읽음)로 있다 - 앱 코드 쓰는 법 · 없는 `kind` · 제공자 예외 · 예약 때 재계산 · 광고 동의 / 야간이 대상에도 그대로임을 `docs/modules/notification-broadcast.md` 에 적고 시험으로 고정했다(`BroadcastAudienceStepTest`).
- `BroadcastAudience.kind` 를 비우면(운영자 경로에서 `audience` 를 생략해도) `all` 로 본다. **호환 변경**: 예전엔 빈 `kind` 가 400 `UNKNOWN_AUDIENCE` 였다. `all` 을 내는 `AudienceSource`(`account`)가 없으면 같은 400 이다.

### notification · notification-legal · notification-mail · notification-jdbc - 광고 수신 동의(정보통신망법 §50) 빈칸 셋 (2026-11-16)

- 후속: 법정 통지 매체 경고는 푸시가 두 종류를 `push.types` 에 안 넣었거나 메일러는 있는데 `MailSender` · `ContactAddresses` 가 없는 경우도 「매체 없음」으로 본다. 요청 구동 모드의 `advertising-reconfirm` 깨우기는 `reconfirm-scan-interval` 을 지키고(마지막 스캔 시각은 인스턴스 메모리) 프로젝트 모드에서는 타이머처럼 프로젝트마다 돈다. 푸시 앱이 `notification-push-jdbc` 를 빼면 표가 `advertising_notices` 로 바뀌어 재확인 안내가 한 번 더 갈 수 있다.
- **수신 거부 방법 필수**: 광고 종류(`skeleton.notification.advertising.types`)를 정했는데 `body-suffix` 가 비면(공백뿐 포함) 기동이 실패한다(`AdvertisingGate.problems()`, `title-prefix` 와 같은 방식). 기본값은 그대로 `""` 이고 문구는 앱의 선택이다(예: `수신 거부: 설정 > 알림`). **호환 변경**: 광고 종류를 쓰던 앱은 `body-suffix` 를 정해야 기동한다.
- **푸시 없이도 통지 · 재확인**: 동의 변경 통지(`AdvertisingConsentNotifier`)와 2년 재확인 안내(`AdvertisingReconfirmScanner` + 스캔 일정)를 `notification-push-legal` 에서 `notification-legal` 로 옮겼다 - 알림 이벤트로 내보내므로 받은편지함 · SSE 는 늘 가고 푸시 · 메일 등은 앱이 켠 채널이 집는다. 푸시 동작은 그대로다. 「이미 안내했다」 표시 계약을 채널과 무관한 `AdvertisingNoticeStore`(`notification`)로 올렸고(`PushAdvertisingNoticeStore` 는 이를 확장해 이름을 지킨다), `notification-jdbc` 가 표 `advertising_notices`(`V20261116010000`, PostgreSQL · MySQL, 계정 삭제 시 같이 지움)로 구현한다 - 푸시 앱은 `notification-push-jdbc` 의 기존 표가 먼저 서서 이미 안내한 사람이 다시 안내받지 않는다. **호환 변경**: 두 클래스의 패키지가 `notification.push.legal` → `notification.legal`(빈 이름 그대로). 광고 종류를 정한 앱은 표시 저장소(`notification-jdbc` 또는 `notification-push-jdbc`)가 없으면 기동이 실패한다(재확인 안내가 조용히 안 나가는 일이 없게). `notification-push-legal` 은 `GET /api/v1/push/advertising` 만 남는다.
- **메일도 같은 게이트**: `notification` 과 `notification-mail` 이 같이 있고 광고 종류가 정해지면 모든 `MailSender` 빈이 `AdvertisingMailSender` 로 감싸진다. `MailMessage.notificationType`(광고 종류)이 달린 메일은 동의 없음 → 안 보냄, 보내는 것은 제목 `(광고)` · 본문(text · html) 끝에 전송자 명칭 · 수신 거부 문구(야간 규칙은 메일에 없다 - 정보통신망법 시행령 제61조 제2항: 전자우편은 야간에도 광고 동의만 보고 보낸다). 광고 메일은 `accountId` 필수 · 받는 사람 한 명(아니면 거절). `notification-mail` 은 `notification` 의 `compileOnly`(없으면 닿지 않음, `noMailTest`) - 연동은 `notification` 쪽(`AdvertisingMailSender`)에 있다. `MailMessage` 에 기본값 있는 필드(`notificationType` · `accountId`)만 늘었다.
- **법정 통지의 매체**: 받은편지함은 전송이 아니다. `notification-mail` 이 있으면 `notification-legal` 의 `AdvertisingNoticeMailer` 가 `advertising.consent.changed` · `.reconfirm` 을 그 사람의 연락 주소(`ContactAddresses`)로 메일로 보낸다. 푸시도 메일도 없으면 시작할 때 경고한다(막지 않는다). 재확인 스캔은 돌 길(`scheduler` 또는 `skeleton.job-queue.mode=on-request`)이 없으면 기동이 실패하고(`PeriodicRunCheck`), 요청 구동 모드는 `OnRequestTask` `advertising-reconfirm` 이 깨운다. **호환 변경**: 광고 종류를 정한 앱이 `scheduler` 도 요청 구동 모드도 없으면 기동이 실패한다. `notification-push-jdbc` 의 표시 저장소 조건은 `AdvertisingNoticeStore` 로 넓어졌다(다른 구현이 있으면 물러난다). 광고 메일 본문에 전송자 명칭을 함께 싣는다(전송자 연락처는 앱이 본문에 싣는다).

### point · point-jdbc - 잡아 두기 reserve → capture | release (2026-11-16)

- `PointWallet` 에 `reserve(accountId, amount, sourceType, sourceRef)` · `capture(sourceType, sourceRef, amount?)` · `release(sourceType, sourceRef)` · `expireReservations(now)` · `reservationOf` 를 더했다. 「만들고 나서 차감」하면 차감이 실패해도 결과가 이미 나가므로, 카드 승인 → 매입처럼 먼저 잡아 쓸 수 없게 하고 만든 뒤 확정하거나 실패하면 푼다. 쓸 수 있는 잔액 = 잔액 − 잡힌 합(동시 `reserve` 가 잔액을 넘게 잡지 못한다 - 같은 잔액 줄 잠금), `(sourceType, sourceRef)` 로 멱등(다른 요청은 `POINT.SOURCE_CONFLICT`), `capture` 는 같은 키의 `SPEND` 줄을 만들고(부분 확정이면 나머지는 원래 묶음으로 풀림, 확정된 차감은 `cancelSpend` 로 환불), `release` 는 멱등이며 확정된 건은 못 푼다(`POINT.RESERVATION_NOT_HELD`). 새 오류 코드 `POINT.RESERVATION_NOT_FOUND` · `_NOT_HELD` · `_EXCEEDED`.
- 새 설정 `skeleton.point.reservations`(**기본 꺼짐** `enabled=false`): 켜면 잡은 채 버려진 건이 `hold-timeout`(기본 30분 - 작업 큐 `stale-lock-timeout` 10분보다 길게) 뒤에 저절로 풀린다. 1분마다 `scheduler` 타이머(`point.reservation-sweep`) 또는 요청 구동 모드의 `OnRequestTask` `point-reservation-sweep` 이 훑고, 돌릴 길이 없으면 시작이 실패한다(`PeriodicRunCheck`). 확정 · 풀기 · 만료는 `HELD` 일 때만 조건부 갱신으로 한 번 이기므로 겹쳐도 두 번 빠지거나 공짜가 되지 않는다. 잡힌 몫은 묶음에서 이미 덜려 있어 소멸이 건드리지 못하고, 풀 때 이미 유효기간이 지난 묶음 몫은 되살리지 않고 `EXPIRE` 줄로 닫는다. 탈퇴 시 잡힌 건도 같이 지운다.
- 마이그레이션 `V20261116000000__point_reservations.sql`(PostgreSQL · MySQL, 표 `point_reservations`; 잠금 갱신). **호환 변경**: `PointWallet` · `PointStore` 에 메서드가 늘었다(직접 구현한 저장소 · 지갑은 더한다), `PointBalance` 에 `held`(기본 0)가 늘었다. HTTP 계약은 그대로다(`GET /api/v1/points` 의 `balance` 가 쓸 수 있는 값) - 프론트 짝 변경 없음.

### notification-scheduled · notification-scheduled-jdbc - 사람마다 따로 예약하는 푸시 (2026-11-15)

- 새 모듈 `notification-scheduled`(+ 저장소 `notification-scheduled-jdbc`, PostgreSQL · MySQL, 표 `scheduled_pushes`, 마이그레이션 `V20261115230000__scheduled_pushes.sql`). **기본 꺼짐** - `skeleton.notification.scheduled.enabled=true` + `type`. 앱이 계기마다 `ScheduledPushes.schedule(ScheduledPush(key, recipientId, runAt, title, body, link, advertising))` 로 한 사람에게 T 시각 푸시를 예약하고 `cancel(key)` 로 취소한다 - 계기는 앱이 정하고 모듈은 모른다. 같은 키로 다시 예약하면 아직 안 나간 예약을 바꾸고, 이미 나간 키는 그대로 둔다(같은 계기가 여러 번 일어나도 한 통).
- 광고성(`advertising = true`)은 기존 광고 게이트를 그대로 탄다: 동의가 없으면 건너뛰고, 야간 동의가 없는 야간이면 다음 08시로 미루고, 제목에 `(광고)`. 광고 종류는 `advertising-type`(`advertising.types` 안이어야 한다), 정보성은 `type`. 한 사람이 24시간에 받는 개수 상한 `daily-limit`(기본 없음, 닿으면 건너뜀).
- 여러 인스턴스에서 한 번만: 시각이 된 줄을 조건부 갱신으로 집고(임대 `lease` 5분, 집은 쪽이 죽으면 그 뒤 다시 나간다), 알림 이벤트 id 가 키에서 정해져 알림함이 중복을 합친다. 1분마다 `scheduler` 타이머가 훑고, 요청 구동 모드(인스턴스 0대 배포)는 `OnRequestTask` `notification-scheduled-sweep` 이 훑는다. 탈퇴 시 그 사람의 예약을 지운다(`AccountErasureListener`). 훑기를 돌릴 길(`scheduler` 모듈이거나 `skeleton.job-queue.mode=on-request`)이 없으면 켠 앱의 시작이 실패한다(`PeriodicRunCheck`). 집기의 임대 만료가 소유 증표라 옛 훑기의 닫기는 듣지 않는다. 끝난 키는 `dedupe-window`(30일) 동안 다시 예약해도 무시하고(`IGNORED`) 그 뒤 되살아난다 - 같은 사건을 또 보내려면 키에 회차 · 날짜를 넣는다. 끝난 줄은 `keep-finished`(30일)가 지나면 시간당 한 번 지운다(`daily-limit` 을 정하면 24시간 이상). 실패가 `max-attempts`(5)를 넘으면 건너뛴다. 아직 push 전이라 같은 마이그레이션 파일에 `(status, finished_at)` 색인을 더하고 `migrations-lock.pl --rewrite` 로 다시 잠갔다. 통계는 `ScheduledPushes.stats()`(예약 중 · 보낸 · 건너뛴 수).

### inquiry - 방어 셋 (2026-11-15)

- 본문 · 답장 이메일에 NUL 글자(U+0000)가 있으면 DB 에 닿기 전에 400 `INQUIRY.INVALID` (PostgreSQL `text` 가 거부해 500 이던 것).
- 접수 경보 키를 문의 번호가 아닌 고정 키 하나로 바꿨다(`INQUIRY_RECEIVED` 의 최소 간격 10분 - 도배에도 경보가 한 줄로 접힌다). 간격은 기존 `skeleton.alert.intervals.INQUIRY_RECEIVED` 로 덮어쓴다.
- 입력의 NUL 오류는 길이 오류가 아니라 `INVALID_CHARACTER` 로 알린다.
- 새 설정 `skeleton.inquiry.retention`(기본 비어 있음 = 지우지 않는다): 정하면 처리 완료 뒤 그만큼 지난 문의를 매일 지운다(미처리 문의는 남김, 지운 건수만 로그, 0 이하면 기동 실패, `scheduler` 도 요청 구동 모드도 없으면 기동 실패 — `PeriodicRunCheck`). `scheduler` 타이머 또는 요청 구동 모드의 `OnRequestTask` `inquiry-retention` 으로 돌고 멱등이다. **호환 변경**: `InquiryRepository` 에 `deleteHandledBefore(cutoff)` 가 늘었다(직접 구현한 저장소는 더한다). `inquiry` 는 `scheduler` 를 컴파일 전용으로 안다.

### storage - 멀티파트가 크기 상한을 우회하던 구멍 (2026-11-15)

- `POST /api/v1/storage/multipart/complete` 가 합친 객체의 실제 크기를 `skeleton.storage.validation.max-size-bytes` 와 대 보고, 넘으면 객체를 지우고 400 `STORAGE.FILE_REJECTED`(`SIZE_TOO_LARGE`)로 거절한다. 조각 크기를 클라이언트가 정해 상한을 우회할 수 있었다(객체 저장소 비용 사고). `/multipart/part` 는 `contentLength` 가 상한보다 크면 서명 전에 같은 400 이다.
- **호환 변경**: `/multipart/part` 는 `contentLength` 가 필수이고 조각 번호가 `ceil(max-size-bytes / 5MiB)` 이하여야 한다(아니면 400 `FILE_REJECTED`: `CONTENT_LENGTH_REQUIRED` · `PART_NUMBER_TOO_HIGH`). `/multipart/complete` 는 마치기 전에 올라간 조각의 합이 상한을 넘으면 마치지 않고 abort 한다.
- 새 설정 `skeleton.storage.web.multipart.enabled`(기본 `true` = 지금 동작). `false` 면 멀티파트 네 길이 모두 404 `STORAGE.MULTIPART_DISABLED` 이고 `/presign` 은 그대로다.

### scheduler - 밖의 스케줄러로 돌리기 (2026-11-13)

- `skeleton.scheduler.mode=external`(기본 `local` 그대로): 타이머를 하나도 걸지 않고 `POST /internal/scheduler/run/{taskId}`(`external.path`, 헤더 `X-Scheduler-Secret` = `external.secret`)로 Cloud Scheduler 같은 밖의 호출자가 작업 하나를 요청 안에서 끝까지 돌린다. 성공 200, 락을 못 잡으면 200 `ran:false`, 작업이 던지면 실패 핸들러 뒤 500(호출자 재시도), local 모드 · 비밀값 없음 · 없는 작업 404, 틀린 비밀값 401. 모드 · 비밀값은 실행 때 읽는다(네이티브 이미지도 환경변수로 전환). 보호 환경에서 비밀값이 없거나 약하면 기동 실패(배포 가드 `scheduler-external`).
- `@SkeletonScheduled` 에 호출자 설정 `budgetSeconds` · `retries` · `minBackoffSeconds`(기본 -1 = 주기 1시간 이하 60초 · 0 · 300초, 그보다 길면 900초 · 2 · 120초)를 더했다. `SkeletonExternalSchedules.from(registrar.discoveredTasks())` 가 작업 목록(unix cron 5자리 · 시간대 · 위 설정 · profiles)을 만든다 — 옮길 수 없는 스케줄(초 단위, 나눠떨어지지 않는 간격, `L` `W` `#`, 일과 요일 동시 지정)은 실패한다. 문서: `docs/modules/scheduler.md` "밖의 스케줄러로 돌리기".

### 다중 인스턴스 · 0대 운영 구멍 메우기 - idempotency-jdbc, 종료 신호, 0대 깨우기 (2026-11-11)

- 새 모듈 `idempotency-jdbc`: 멱등 키를 DB 에 둔다(PostgreSQL · MySQL, 표 `idempotency_keys` — 기본 키 = 범위가 붙은 키, MySQL 은 이진 정렬이라 대소문자를 구분한다). 인스턴스가 여럿이거나 다시 떠도 같은 `Idempotency-Key` 는 한 번만 실행되고 첫 응답(상태 · 헤더 · 본문 바이트)을 재생한다. 동시에 온 같은 키는 예약마다 넣는 난수로 하나만 시작한다. 응답을 저장하기 전에 프로세스가 죽어도 키가 TTL 내내 묶이지 않는다 - 새 설정 `skeleton.idempotency.in-progress-lease`(기본 5분) 가 지난 「진행 중」 예약은 다음 요청이 새로 시작한다(가장 오래 걸리는 명령보다 길게). 만료한 줄은 한 시간마다 청소한다(`scheduler` 가 있으면 `idempotency.purge`, 요청 구동 모드면 `OnRequestTask` `idempotency-purge`). 마이그레이션 `V20261111100000__idempotency_keys.sql`.
- **호환 변경(stage · prod)**: `idempotency` 에 배포 가드 `idempotency` 를 더했다 - `skeleton.env` 가 stage · prod 인데 저장소가 인메모리면 기동 실패한다(같은 키가 다른 인스턴스로 가면 다시 실행되기 때문). `idempotency-jdbc` 를 넣거나 `IdempotencyStore` 빈을 둔다. `apps/sample` · `apps/workbench` 는 `idempotency-jdbc` 를 포함하도록 바꿨다. `Idempotency-Key` 가 255자를 넘으면 저장소 오류가 아니라 `400` 이다(OpenAPI `maxLength` 와 같게).
- 0대 배포의 깨우기가 부르는 `OnRequestTask` 를 더했다: `point-expire`(포인트 소멸), `campaign-referral-release`(초대 보상 해제) - 타이머만 있던 두 작업이 인스턴스가 0대일 때도 돈다.
- 보호 환경(stage · prod)에서 속도 제한이 인스턴스별 메모리로 세면 기동 경고를 낸다(막지 않는다): `skeleton.web.rate-limit` 을 켠 앱(`rate-limit` 가드), 계정의 로그인 · 가입 · 재설정 한도(`account` 가드). `redis-rate-limit` 이나 `RateLimitStore` 빈으로 공유한다.
- `job-queue-jdbc` 종료 신호(SIGTERM): 일꾼이 `SmartLifecycle`(웹 서버의 정상 종료와 같은 단계)로 멈춰 두 대기가 더해지지 않고 겹친다. 신호 즉시 새 묶음을 집지 않고, 이미 집었지만 안 돈 잡은 시도를 쓰지 않고 바로 `PENDING` 으로 돌려주며, 도는 잡은 새 설정 `skeleton.job-queue.shutdown-grace`(기본 5초)까지 기다린 뒤 인터럽트하고 그 잡도 돌려준다(인터럽트에 반응하는 핸들러만 - 아니면 스테일 복구 10분). 앱은 `spring.lifecycle.timeout-per-shutdown-phase: 8s` 를 정한다(`apps/api` · `apps/sample` - 모듈 기본값은 그대로, 프레임워크 기본 30초는 Cloud Run 10초보다 길다).
- 문서: `scheduler` 락은 설계상 no-op 이며 레포의 주기 작업은 모두 겹쳐 돌아도 안전하다(`docs/modules/scheduler.md`, 틀린 「redis-lock 으로 바꾼다」 안내 정정), `@Async` 로 돈 · 지급 · 메일 · 외부 호출을 돌리지 않는다(`docs/async.md`), 긴 핸들러는 하트비트 대신 잡을 나눈다(`docs/cloud-run-scale-to-zero.md`).
### persistence-jooq - 네이티브 이미지 지원 (2026-11-11)

- `persistence-jooq` 가 GraalVM 네이티브에서 돈다: `JooqNativeHints`(`SQLDataType` 의 배열형 등록 — 없으면 `DSLContext` 가 서지 못한다)와 `JooqRecordAotProcessor`(앱 패키지의 jOOQ 레코드 클래스 생성자 등록 — 없으면 `Could not construct new record`)를 `aot.factories` 로 낸다. `fetchInto(클래스)` 의 값 클래스는 앱이 `@RegisterReflectionForBinding` 으로 표시한다. `tools/native-check` 와 `scripts/native-smoke.sh` 에 jOOQ 단계가 더해졌다. 문서: `docs/native-image.md` "jOOQ".

### ads-admob - AdMob 보상형 광고 SSV 수신 (2026-11-09)

- 새 모듈 `ads-admob`(기본 꺼짐 `skeleton.ads-admob.enabled`): `GET /api/v1/ads/admob/ssv`(공개) 가 AdMob 의 서버 측 확인 콜백을 받는다. 받은 쿼리를 고치지 않고 `&signature=` 앞까지를 ECDSA-SHA256 으로 `key_id` 의 구글 공개키에 확인하고(키 목록은 24시간 넘게 쥐지 않고, 모르는 `key_id` 면 한 번 다시 읽되 1분 안에는 되풀이하지 않는다), `ad-units` 에 있는 광고 단위만 받고(비면 모두 거절), `PointWallet.earn(user_id, reward_amount, 유효기간, "ADMOB_SSV", transaction_id)` 로 같은 거래 번호는 한 번만 쌓는다.
- 응답: 적립 · 이미 적립 `200` / 서명 불일치 · 허용 밖 단위 · `user_id` 없음 · 모르는 키 `400`(사유 코드만 로그) / 키 목록을 못 읽음 · DB 오류 `503`. 설정 `ad-units` · `expires-in-days` · `keys-url` · `key-cache-ttl` · `key-fetch-timeout`. 문서: `docs/modules/ads-admob.md`, `docs/config/modules/ads-admob.yml`.

### point - 작업 기록 `PointOperations` (2026-11-07)

- 새 선택 층 `PointOperations`(`spend` · `earn` · `cancelSpend` · `resolve` · `abandon`, 구현 `JdbcPointOperations`): 작업(= `(sourceType, sourceRef)` 키 하나)마다 접수 영수증 · 시도 · 결과 전이를 남긴다. 새 표 `point_operations` · `point_operation_attempts`(마이그레이션 `V20261107000000__point_operations`, 두 방언; 행위자 · 종류 · 금액 · 접수 · 시도 · 완료 시각 · 안전한 결과 코드 · 원 작업 연결뿐이고 토큰 · 결제 키 · 본문 · 사유 칸은 없다). 상태 `ACCEPTED/PROCESSING/SUCCEEDED/FAILED/UNKNOWN/ABANDONED`, 원 작업의 보상 상태 `NONE/REQUESTED/DONE/FAILED`.
- **경계**: `PointOperations` 는 활성 트랜잭션 안에서 부르면 `IllegalStateException` 으로 거절한다(합류하면 자기 교착 · 커넥션 둘 · 낡은 스냅샷 - 한 트랜잭션으로 묶어야 하면 `PointWallet`). 영수증 · 시도 · 실패 표시는 각자 짧은 트랜잭션이라 원장 트랜잭션이 실패해도 남고, 영수증을 못 쓰면 원장에 닿기 전에 던진다. 성공 표시(취소면 원 작업의 보상 완료까지)는 원장 쓰기와 같은 트랜잭션 — 롤백된 쓰기를 성공으로 적지 않는다. `setCompensation` 은 `DONE` 이 되면 바뀌지 않는다. `actor` 는 서비스 이름이다. 확정 실패는 던지지 않고 `FAILED` + `POINT.*` 코드로 돌려주며(호출자 트랜잭션을 롤백 전용으로 만들지 않는다), 같은 키에 다른 요청은 `409 POINT.SOURCE_CONFLICT`(기록 불변). 응답을 못 받은 예외는 `UNKNOWN`(확정 실패가 아니다) — 같은 키 재시도는 원 작업의 시도로 이어 붙고 두 번째 차감은 생기지 않는다.
- **불명 건 조회**: `job-queue-jdbc` 가 있으면 영수증과 같은 트랜잭션에서 `point.op.resolve` 작업이 예약돼 원장으로 가른다. 설정 `skeleton.point.operations.reconcile.first-delay`(기본 60s) · `max-attempts`(기본 12) — payment 의 `reconcile` 과 같은 이름. 시도를 다 쓰면 `ABANDONED`, **포기한 뒤 원장 줄이 나타나도 `resolve` 를 부르면 `SUCCEEDED` 로 바로잡는다**(같은 키 재시도 - 영수증을 이번에 만들지 않은 호출 - 가 시도를 열면 조회 작업을 다시 건다). `point-jdbc` 는 `job-queue-jdbc` 를 `compileOnly` 로 쓴다(없으면 조회는 앱이 `resolve` 를 부른다).
- **보상은 확인된 건에만**: `cancelSpend` 는 원 차감이 이 층의 작업이면 연결하고(`originOperationId`), 원 작업이 원장에 있다고 확인되기 전에는(불명 · 포기) `resolve` 로 먼저 본 뒤 그래도 없으면 `POINT.ORIGIN_UNRESOLVED` 의 `UNKNOWN` 으로 기다린다 - 원장에 쓰지 않는다. 원 작업이 확정 실패면 `FAILED`(`POINT.SPEND_NOT_FOUND`).
- 보관 기간 기본값은 없다(앱이 정한다). 계정 삭제 고리 `pointErasure` 가 작업 기록도 함께 지운다. 이 층을 거치도록 강제하지 않는다 - 지갑 직접 호출은 그대로다. 문서: `docs/modules/point.md`(「작업 기록」 · 「앱의 보상 흐름」을 `PointOperations` 기준으로 고쳤다), `docs/modules/point-jdbc.md`, `docs/config/modules/point.yml`.

### point - 사용 취소(환원) (2026-11-06)

- `PointWallet.cancelSpend(accountId, spendSourceType, spendSourceRef, amount?, sourceType, sourceRef)`(`PointStore.cancelSpend` 포함): 차감을 되돌린다 - `amount` 가 null 이면 아직 안 되돌린 전부, 부분 취소를 여러 번 해도 된다. 포인트는 그 차감이 뺀 **원래 묶음에 원래 유효기간으로** 돌아간다(유효기간이 늦은 묶음부터). 그 사이 유효기간이 지난 묶음 몫은 같은 시각의 `EXPIRE` 줄이 바로 닫는다(내역에 환원 줄 + 소멸 줄). 자기 `(sourceType, sourceRef)` 로 멱등이고 같은 키에 다른 요청은 `409 POINT.SOURCE_CONFLICT`. 새 오류: `404 POINT.SPEND_NOT_FOUND`(원 차감 없음 · 적립 키 · 옛 차감) · `409 POINT.CANCEL_EXCEEDED`(취소 합계가 원 차감 초과). 직렬로 들어온 요청만 트랜잭션 밖에서 던지고(호출자 트랜잭션이 롤백 전용이 되지 않는다), 동시 요청 · 옛 스냅샷 경로 · 다른 계정의 차감(`IllegalStateException`)은 예외로 롤백되니 다시 부르면 된다. `amount` 를 null 로 다시 부르는 것은 금액을 대조하지 않으니 취소 키마다 한 가지 뜻으로만 쓴다. 잠금은 `spend` 와 같다(잔액 줄 `for update`).
- 새 이력 종류 `PointEntryKind.RESTORE`(응답의 `kind` 에 그대로 나간다 - 사용자 이력 `GET /points/history` · 운영 화면). 새 표 `point_spend_allocations` · `point_restore_links`(마이그레이션 `V20261106040000__point_spend_allocations`, 두 방언) - 계정 삭제 고리가 같이 지운다. **이 변경 전의 차감은 할당 기록이 없어 되돌릴 수 없다**(`POINT.SPEND_NOT_FOUND`). `PointStore` · `PointWallet` 구현을 직접 둔 앱(시험 대역 포함)은 `cancelSpend` 를 더해야 한다.
- 문서: `docs/modules/point.md` 「앱의 보상 흐름」(차감 → 확정 / 최종 실패면 취소 키로 `cancelSpend` → 모르면 같은 키로 다시; 잡이 DEAD 가 되면 `JobDeadListener` 에서 직접 부르지 않고 환원 잡을 새로 넣는다), `docs/modules/point-jdbc.md`.

### point - 같은 키에 다른 요청은 거절한다 (2026-11-06)

- `PointWallet.earn` · `spend`(`PointStore` 포함)가 같은 `(sourceType, sourceRef)` 로 **종류나 금액이 다른** 요청을 받으면 `409 POINT.SOURCE_CONFLICT`(`PointSourceConflictException`)로 거절한다 - 아무것도 바뀌지 않고 트랜잭션 밖에서 던져 호출자 트랜잭션을 롤백 전용으로 만들지 않는다(`POINT.INSUFFICIENT` 와 같다). 전에는 `spend(4)` 뒤 같은 키의 `spend(40)` 이 첫 줄(4)을 조용히 돌려줘 호출자가 40 이 빠졌다고 믿을 수 있었고, 적립과 차감이 같은 키를 쓰면 반대 종류의 줄을 돌려줬다. 진짜 같은 재호출(같은 종류 · 같은 금액)은 그대로 첫 줄(`earn` 은 null)이고, 유효기간 차이는 보지 않는다. 다른 계정의 키는 전과 같이 `IllegalStateException`(롤백된다). 직렬로 들어온 요청만 트랜잭션 밖에서 409 · 첫 줄로 답한다 - 동시 요청이나 옛 스냅샷 경로(MySQL 반복 읽기의 바깥 트랜잭션)는 예외로 롤백되니 다시 부르면 409 · 첫 줄을 받는다. 오류 메시지에는 키를 싣지 않는다.

### 프로필 사진(아바타) - account · author-profile (2026-11-06)

- **account**: 계정에 사진 키 하나(`accounts.avatar_key`, nullable, 새 Flyway `V20261106030000__account_avatar_key.sql` 두 방언). `PATCH /api/v1/account/me` 에 `avatarKey`(문자열 = 설정, `null` = 지움, 필드 없음 = 그대로), 응답 `GET`/`PATCH /account/me` 에 `avatarKey`(본인) · `avatar { url?, image?, pending }`, 새 `GET /api/v1/account/me/avatar`(서명 주소 `{ url, expiresInSeconds }`). 남의 키 · 내 업로드가 아닌 키는 `400 COMMON.VALIDATION_FAILED`(다른 칸도 쓰지 않는다). **`storage` 가 없으면 이 기능 전체가 꺼진다**(응답에 칸이 없고 `avatarKey` 를 보내면 400) - platform 의 새 포트 `UploadKeyOwnership`(storage 의 `StorageKeyOwnership` 이 확장한다 - `GuestUploadKeys` 와 같은 방식)가 소유 확인을 맡아 account 는 `storage` 를 컴파일에 끌어오지 않는다(새 프로젝트의 모듈 닫힘에 storage 가 따라오지 않는다). 그 빈이 있을 때만 `AccountStorageAutoConfiguration` 이 켜진다. 공개 영역이 켜졌으면 읽을 때 공개 영역에 복사해(멱등) 공개 주소 · 변환본을 내고(board 의 `attachmentUrls` · `attachmentImages` 와 같은 규칙), 바뀌거나 지워지면 옛 키의 공개 복사를 지운다. 표지 `UploadKeyHolder("account")` + 짝 `UploadedKeyUsage`(`AccountRepository.avatarKeysInUse`)로 storage 의 버려진 업로드 정리가 사진을 지우지 않는다. 탈퇴는 키를 비우고 공개 복사를 지운다.
- **사진 공개 사본의 자리**: platform `PublicUploads.scoped(segment)`(기본은 자기 자신)가 새로 생겼고 storage 는 하위 접두사만 바꾼 구현을 돌려준다 - 사진 사본은 `<공개 접두사>/a/` 에 두어 board 전체 대조(`b/` 만 본다)가 지우지 않는다. 사진은 이미지 확장자만 받고, 같은 키를 계정·프로필·board 등 다른 곳이 쓰면 거절하며(`UploadedKeyUsage` 합집합), 복사는 쓴 직후에 하고(읽기는 변환 중일 때만 다시) 복사하는 사이 바뀐 사진은 사본을 거둔다. 탈퇴·삭제 고리는 공개 사본 삭제 실패를 던져 다시 시도하게 한다. 공개 영역이 꺼지면 서명 읽기도 꺼져 사진 기능은 키만 저장한다.
- **깨지는 변경(저장소 구현을 직접 둔 앱)**: `AccountRepository` 에 `avatarKeysInUse(keys)`, `AuthorProfileRepository` 에 `setAvatar` · `avatarKeysInUse` 가 더해졌다(기본 구현 없음 - 안 알리면 정리가 사진을 지울 수 있어서). `Account` · `AuthorProfile` 데이터 클래스 끝에 `avatarKey` 가 더해졌고 `AuthorProfileService` 생성자 끝에 `avatars` 가 더해졌다(기본값이 있어 위치 인자 호출은 그대로, 끝 람다 호출은 `adoptionListeners =` 이름 인자로).
- **author-profile**: 프로필마다 **따로인** 사진(`author_profiles.avatar_key`, `V20261106030100__author_profile_avatar_key.sql` 두 방언). `PATCH /author-profiles/{id}` 가 `{ name?, avatarKey? }`(사진만 바꿀 때 `name` 생략), 프로필 객체에 `avatarKey` · `avatar`(사진 기능이 켜졌을 때만 - 원래 네 칸은 그대로), 새 `GET /author-profiles/{id}/avatar`. 키에 계정 id 가 들어 있으면 400(board 첨부와 같은 규칙), 계정의 사진 · 다른 프로필의 사진과 같은 키여도 400(같은 키는 같은 공개 주소라 두 프로필이 이어진다). 이름과 사진을 함께 보내면 둘 다 되거나 둘 다 안 된다. board 응답에는 아직 사진 칸이 없다.
- 문서: `docs/modules/account.md` · `docs/modules/author-profile.md` · `docs/modules/storage.md` · `docs/account-http-contract.md`(H) · `docs/author-profile-http-contract.md`(§10, FINAL-2) · `capabilities.json`(account 의 선택 통합에 storage, 키워드).

### 앱 소셜 로그인 - 토큰 교환 (2026-11-04)

- **앱 전용 백엔드는 client secret 없이 켠다**: 구글 · 카카오 · 네이버의 `client-secret` 이 비어도 기동한다(전에는 `clientSecret must not be blank` 로 실패). 비면 앱 SDK 토큰 로그인만 열리고 인가 코드 흐름은 닫힌다 - 코드 로그인 · 코드 연결은 `404`(제공자 없음과 같은 응답), `GET /auth/methods` 의 그 항목은 `clientId` · `redirectUri` · `authorize` 가 null. `OAuthProvider.codeFlow`(기본 true) 가 더해졌다. 시크릿이 있으면 동작은 그대로다.
- **패키지 이동(깨지는 변경)**: `IdTokenVerifier` · `JwksCache` · `IdTokenRejected` 가 `auth-social-oidc` 의 `dev.sumin.skeleton.auth.social.oidc` 에서 `auth-social` 의 `dev.sumin.skeleton.auth.social.idtoken` 으로 옮겨 갔다(구글 · 애플 모듈이 oidc 모듈을 끌어오지 않게). 앱이 이 클래스를 직접 import 했다면 패키지만 바꾼다. 바뀐 점: `iss` 를 집합으로 받고(`issuer: () -> String?` → `issuers: () -> Set<String>?`), `nonce` 비교를 함수(`nonceMatches`, 기본은 같은 문자열)로 받는다. `auth-social-oidc` 의 동작은 그대로다. JWKS 를 받는 HTTP 클라이언트 이름도 `auth-social-oidc-jwks` 에서 `auth-social-jwks` 로 바뀌었다 - 앱 yml 의 `skeleton.http.clients.auth-social-oidc-jwks` 에 시간 제한 등을 적어 뒀다면 새 이름으로 옮긴다(옛 이름은 조용히 무시된다).
- **앱 SDK 토큰 로그인(코어)**: `POST /api/v1/auth/social/{provider}/token`(공개 경로, OpenAPI) - 제공자가 받는 토큰 하나(`idToken` | `accessToken`)와 `nonce` 원문 · `displayName` 으로 인가 코드 로그인과 같은 `AuthTokenResponse` 를 받는다. 필드 누락 · 엇갈림 `400 COMMON.VALIDATION_FAILED`, 입구 없는 제공자 `404`, ID 토큰 거절 `401 AUTH.SOCIAL_ID_TOKEN_INVALID`, 액세스 토큰 거절 · 다른 앱의 토큰 **`401 AUTH.SOCIAL_ACCESS_TOKEN_INVALID`(새 코드)**. `GET /auth/methods` 의 소셜 항목에 `nativeToken`(`id_token` | `access_token` | null). `OAuthProvider` 에 `nativeToken`(기본 null) · `verifyNativeToken`(기본 404) 가 더해지고, `OAuthCredential`(`Code` | `Native`) · `provider.resolveProfile(credential)` · `provider.nativeCredential(…)` 로 로그인의 "제공자 호출 → 예외 갈래"가 한 곳에 모인다. 제공자별 검증은 아래 항목이다.
- **account**: 소셜 연결(`POST /account/identities/social/{provider}`)과 모든 `socialReauth` 가 `authorizationCode` 대신 `idToken` 또는 `accessToken`(+`nonce`)을 받는다. 셋 중 정확히 하나(아니면 400). `SocialReauth`(Kotlin) 의 `authorizationCode` 는 nullable 이 되고 `idToken` · `accessToken` 이 끝에 더해진다. 거절된 토큰은 연결에서 401, `socialReauth` 에서 400 `REAUTH_FAILED`. 계약은 `docs/account-http-contract.md`.
- **auth-social-google**: 앱 SDK 의 구글 ID 토큰 검증(JWKS RS256, iss 두 표기, aud = 웹 client-id, nonce 는 요청에 있으면 비교). `GET /auth/methods` 의 google 항목이 `nativeToken: "id_token"`, `nonce: supported` 가 된다(코드 흐름의 nonce 는 아직 비교하지 않는다).
- **새 모듈 `auth-social-apple`**: 앱의 Sign in with Apple identityToken(JWKS RS256, iss/aud/exp, nonce 필수 = SHA-256 hex)과 authorizationCode(ES256 client_secret JWT 교환)를 검증하고, `POST /api/v1/auth/social/apple/revoke` 로 탈퇴 때 사용자 토큰을 철회한다. `skeleton.auth-social-apple.{client-id,team-id,key-id,private-key}`, client-id 가 비면 꺼짐. 웹 리다이렉트는 지원하지 않는다(1차는 iOS 앱만). 탈퇴 확인 메일이 릴레이 주소에 닿으려면 애플 콘솔의 「Sign in with Apple for Email Communication」에 보내는 도메인을 등록해야 한다(`docs/real-provider-setup.md` §4).
- **auth-social-kakao**: 새 설정 `skeleton.auth-social.providers.kakao.app-id`(콘솔의 「앱 ID」 숫자, 환경변수 `SKELETON_AUTH_SOCIAL_PROVIDERS_KAKAO_APP_ID`). **이 값이 있을 때만** 액세스 토큰 입구가 열린다(없으면 `nativeToken` null, 입구 404). 토큰은 `GET /v1/user/access_token_info` 로 확인해 `app_id` 가 다르면 401 `AUTH.SOCIAL_ACCESS_TOKEN_INVALID`(카카오가 401 을 줘도 같은 401, 장애는 502), 프로필은 코드 흐름과 같은 매핑을 쓴다.
- **auth-social-naver**: 앱 SDK 액세스 토큰을 프로필 API(`/v1/nid/me`)로 확인해 코드 흐름과 같은 프로필로 로그인한다(401 이면 401 `AUTH.SOCIAL_ACCESS_TOKEN_INVALID`, 장애 502). 추가 장치는 없다 - 다른 앱이 발급한 토큰인지는 가리지 못한다(앱별 id 여부는 확인 안 됨).
- 문서: `docs/real-provider-setup.md` 에 애플(App ID · `.p8` 키 · 릴레이 메일 도메인 등록) · 카카오 앱 ID · 구글 `serverClientId` = 웹 client id 를 적었고, §9 의 애플 「이번에는 제외」는 「1차는 iOS 앱만」으로 바뀌었다.
- 시험 대역: oidc 시험의 `FakeIdp`(JDK `HttpServer`)가 `auth-social` 의 `testFixtures`(`dev.sumin.skeleton.auth.social.testing`)로 옮겨 갔고, `stub(path)` 로 임의 경로의 가짜 응답을 세울 수 있다.

### 앱 인앱결제 - App Store · Google Play (2026-11-04)

- 새 모듈 넷 - `payment-iap`(앱용 HTTP `/api/v1/payments/iap`: `GET /config` = 지역 스위치 `IAP_ONLY`(기본)/`IAP_AND_WEB`/`WEB_ONLY` · 상품 지도 · 스토어 계정 토큰, `POST /{store}/purchases` = **앱이 보낸 영수증을 믿지 않고 스토어에 직접 물은 뒤에만** 지급, `POST /web-checkout-link` = 웹으로 넘어갈 때의 자동 로그인 주소), `payment-appstore`(App Store Server API · 서버 알림 V2 - 서명은 모듈에 넣어 둔 Apple Root CA - G3 까지 인증서 체인 · 애플 확장 OID · `bundleId` 로 확인, 애플 라이브러리는 쓰지 않는다), `payment-googleplay`(Play Developer API productsv2 · subscriptionsv2 · orders + acknowledge, 실시간 개발자 알림은 Pub/Sub push 의 구글 OIDC 토큰으로 확인하고 API 를 다시 읽는다), `auth-web-handoff`(앱 → 웹 한 번 쓰는 로그인 코드: 해시 저장 · 원자적 1회 · 수명 2분 · 계정당 하나 · 세션을 닫으면 같이 닫힘 · `#` 조각으로 전달). 넷 다 **기본 꺼짐**이고 앱 yml 이 켠다. 스토어 비밀이 하나라도 비면 그 스토어만 없고(`store: null`), 보호 환경에서 켰는데 비면 기동 실패.
- `payment`: 스토어 결제사 계약(`PaymentStoreGateway` · `StoreClaim` · `StorePurchase`)과 장부 기록 `PaymentStorePurchases`(단건 `PAID` + 지급 한 번, 구독 줄 + 지금 기간 주문, 주인 규칙 = 계정 토큰이 부른 계정과 같아야 하고 토큰이 없으면 처음 확인받은 계정이 주인, 좌석 충돌은 돈만 장부에 두고 「확인 필요」 `SUBSCRIPTION_SEAT_TAKEN`). 스토어가 과금하는 구독은 서버가 해지 · 중도 해지 · 플랜 변경을 하지 않는다(`409 PAYMENT.SUBSCRIPTION_MANAGED_BY_STORE`, 갱신 작업도 건너뜀). **만료 뒤 다시 구독하면 끝난 줄을 되살린다**(환불 · 탈퇴로 끝난 줄은 아니다). 알림의 모드가 `TEST`(샌드박스 · 라이선스 테스터)이면 운영 서버에서도 지급하되 테스트로 표시해 매출 집계에서 뺀다. 환불 알림이 되돌려지면(`REFUND_REVERSED`) 환불 줄만 `REVERSED`. `PaymentPushedEvents` 의 해석이 일시 실패하면 `DEAD` 로 버리지 않고 재시도한다. 앱에 영향: 구독 응답 `endReason` 에 `REPLACED`, 에러 코드 `PAYMENT.SUBSCRIPTION_MANAGED_BY_STORE`.
- `payment-jdbc`: 같은 결제 번호를 두 요청이 동시에 넣다 지면 날 `DuplicateKeyException` 이 아니라 장부 충돌(`PaymentLedgerConflictException`)로 바뀌어 재시도 루프가 받는다(PostgreSQL 에서 열여섯 스레드 시험이 가끔 빨갛던 것).
- `payment-googleplay`: 앱의 JWT 필터가 Pub/Sub push 의 `Authorization: Bearer <구글 OIDC 토큰>` 을 로그인 토큰으로 읽어 `401` 로 막던 것을, 이 모듈이 웹훅 경로를 `BearerIgnoredPaths` 로 내놓아 건너뛰게 했다(진위는 구글 공개키로 확인). `apps/sample` 통합 시험이 잡았다.
- `apps/sample`: 세 결제 모듈 + `auth-web-handoff` 를 조립하고 `skeleton.payment-iap` 을 켠다(채널 기본 `IAP_ONLY`, 미국 예시는 주석, 상품 지도 = 응원 `cheer-3000` + 월 구독 `standard`, 스토어 둘은 `enabled: ${…:false}` + 비밀은 환경변수). 시험 `IapJourneyIntegrationTest`(가짜 애플 서버로 확인 → 응원 기록 → `REFUND` 알림 → 회수, 가짜 구글로 같은 길)와 `IapWithoutStoreKeysIntegrationTest`. 변경 엔드포인트 전수(`WriteGateCensusTest`)와 아이디 새는 곳 훑기(`LoginIdLeakIntegrationTest`)가 새 경로를 안다. `apps/workbench` 는 모듈을 얹고 함께 뜨는 시험 `SkeletonIapCoexistenceIntegrationTest`.
- 시험 대역: `payment-appstore` · `payment-googleplay` 의 가짜 스토어 서버 · 시험용 인증서 체인 · OIDC 키는 `testFixtures`(제품 코드에 없다). 인증서 체인을 만드는 `bcpkix` 도 `testFixtures` 에만.
- 문서: `docs/modules/payment-iap.md` · `payment-appstore.md` · `payment-googleplay.md` · `auth-web-handoff.md`(각각 「변이 확인 기록」) · 설정 스니펫 넷, `docs/deploy.md` §7 비밀(`<P>_PAYMENT_APPSTORE_PRIVATE_KEY` · `<P>_PAYMENT_GOOGLEPLAY_SERVICE_ACCOUNT` …), `docs/real-provider-setup.md` §16 스토어 콘솔 절차(**적기만 했다 - 진짜 애플 · 구글 계정으로는 재 보지 않았다**, 못 잰 가정 표 포함), `docs/sample.md`, 카탈로그(`capabilities.json` · `llms.txt`). 탈퇴 전 안내(「스토어에서 구독을 해지하세요」)는 새 API 없이 `GET /subscriptions/me` 의 `provider` · `status` 로 앱이 정한다.
- 아직: 진짜 심사 통과 · 미국 애플 링크 수수료 · 애플 한국 외부 링크는 확인하지 않았다. 지역 스위치는 꺼짐이 기본이고 EU · 일본은 이 스위치만으로 켜지 않는다. 짝 프런트는 flutter `payment`(IAP 는 다음 단계)이고 react 는 없다.

### 영상 - 올리기 · 일꾼 · 재생 · Cloud Run (2026-11-04)

- 영상 포스터: `video` 와 `storage-image` 를 함께 켜면 일꾼이 올린 포스터(표지 그림 또는 한 장면)가 파일 묶음의 이미지 길(업로드 검사 · 메타데이터 제거 · 표시본)을 거친 사본으로 바뀌고, 올린 사람이 `PUT /api/v1/videos/{id}/poster {key}` 로 자기 이미지를 포스터로 바꿔 끼울 수 있다(남의 영상 · 남의 이미지 404, 검사가 거절한 이미지는 포스터가 되지 않는다). 이미지 모듈이 없으면 일꾼 포스터 그대로. 새 후속 사건 `POSTER`, `VideoStore.replacePoster`(`video-jdbc` 구현, 마이그레이션 없음).
- 움직이는 GIF · WebP → 영상 변환(ANIMATED 차선): `video` 와 `storage-image` 를 함께 켜면 움직이는 이미지의 표시본을 일꾼이 소리 없는 반복 MP4 로(투명 배경이 실제로 있으면 움직이는 WebP 로) 바꾼다. 투명은 파일 표시가 아니라 ffmpeg 가 합성한 화면의 알파로 판정한다. 변환이 끝나기 전 · 실패 · 변환본이 더 큼 · 일꾼 ffmpeg 가 움직이는 WebP 를 못 읽음(6.1.1 실측) 이면 메타데이터 없는 사본이 그대로 표시본이다. `storage-image`: 확장 지점 `AnimatedDisplayConverter` · `AnimatedDisplays`, `ImageStatusStore.replaceVariant`, 응답 변환본마다 `contentType`. `video-jdbc`: 마이그레이션 `V20261104130000__video_display_jobs.sql`(두 방언). 모듈 기본값은 그대로 꺼짐 - 견본은 compose · 선언의 일꾼 차선에 `ANIMATED` 만 더했다.
- 새 모듈 셋 - `video`(영상 올리기 · 재생 · 삭제: 브라우저가 저장소로 직접 멀티파트로 올리고 새로 고쳐도 빠진 조각만 이어 올린다 · 정책 `VideoAccessPolicy` · 용량 `VideoQuota` · 상태 기계 · 버려진 올리기 청소 · 변환 일꾼용 API `/api/internal/video`(집기 · 임대 · 진행률 · 결과 올릴 주소 · 마침 · 실패, 일꾼 토큰은 운영자가 발급하고 해시만 저장) · 결과 검증(허용 이름 · 폴더 해시 · 합계 크기) · 임대 만료와 재시도 3회 · 공개 영상은 공개 영역 주소, 비공개 영상은 경로에 출입증이 든 재생 목록(조각 주소를 남은 수명으로 서명) · 삭제는 되돌릴 수 없다 · 주인 경보 넷), `video-jdbc`(PostgreSQL · MySQL, 표 셋, 상태 전이는 한 문장 조건부 갱신, 후속은 `job-queue-jdbc`), `video-cloudrun`(일이 줄 서면 Cloud Run 작업을 깨운다 - 창 안 실행 상한 · 최소 간격 · 연속 실패 경보, 기본 꺼짐). 모두 기본 꺼짐 - 앱 yml 이 `skeleton.video.enabled=true` 로 켠다(재생 비밀 `<P>_VIDEO_PLAYBACK_SECRET` 32자 이상 필수).
- 새 앱 `apps/video-worker`(Kotlin + ffmpeg 이미지): 서버의 일꾼 API 에서 일을 집어 원본 단(**재인코딩 없는 HLS 조각 - 화질은 올린 그대로**) · 호환 단(H.264 720p) · 사다리(1080/720/480)와 포스터를 만든다. 저장소 키를 갖지 않고 서버가 서명한 주소만 쓴다. 상주(`poll`, 작은 `/health`) · `once`(Cloud Run 작업) 두 모양, 믿지 못하는 파일 격리(허용 코덱 · 프로토콜 목록 · 비루트 · 읽기 전용 루트). 올린 원래 파일은 원본 단을 검증한 뒤 1시간 뒤 지운다. `new-project.sh --with-video-worker` 로만 찍힌다.
- `storage`: `PresignedStorage.listParts`(이어 올리기 - 기본 구현은 미지원 예외, S3 구현이 전부 모은다).
- 새 마이그레이션 `V20261104100000__videos.sql`(두 방언). 문서 `docs/modules/video.md` · `video-jdbc.md` · `video-cloudrun.md`, 설정 스니펫 `docs/config/modules/video*.yml`. 프론트 짝은 react-skeleton `@skeleton/video`.
- `apps/sample`: 노트에 영상 한 편 - 늘 비공개, 주인만 올리고 · 보고 · 지운다(`NoteVideoPolicy`), 일꾼 토큰 발급은 ADMIN(`NoteVideoOperator`). 마이그레이션 `V20261104120000__notes_video.sql`(`notes.video_id`). 시험 `NoteVideoJourneyIntegrationTest` 가 가짜 일꾼으로 올리기부터 재생 · 다른 계정 404 까지 간다.
- 로컬: `docker-compose.yml` 의 `video-worker`(profile `video`) - 세 차선 상주, CPU 2 · 메모리 3GB · 낮은 우선순위, 비루트 · 읽기 전용 루트 · `cap_drop: ALL`, `/work` 볼륨. 비공개 재생 목록 안의 조각 주소(`localhost:S3_PORT`)가 컨테이너에서 열리도록 로컬 S3 와 네트워크를 나눠 쓴다. `scripts/dev.sh` 가 video 모듈을 쓰는 앱(`APP=sample`)이면 이미지를 만들어 함께 올린다.
- 배포: `deploy/video-worker.yaml`(도메인 없음 · DB 없음 · 비밀 `VIDEO_WORKER_TOKEN` · 앱까지 플랫폼 내부 망 주소), `docs/deploy.md` §7 「영상 변환 일꾼」(일꾼 토큰 발급 순서 · 메모리 표 · 버킷 CORS `PUT` `GET` `ExposeHeaders: ETag` · 미완료 멀티파트 수명 규칙 [확인 필요] · 일꾼이 죽었을 때 표). 움짤(GIF) 변환은 다음 조각이 더한다.

### 예약(좌석 지정 · 선착순) + 대기열 (2026-11-03)

- 새 모듈 넷 - `booking`(회차 = 풀의 배치도에서 자리를 직접 찍어 **잡고** · 다시 눌러 **놓고** · 보류 시간(기본 10분, 늘지 않는다)이 지나면 **자동 반환** · 무료 확정 · 본인 취소, 여러 자리는 전부 아니면 전무, 이중 판매 0 의 정본은 DB 자리 줄 조건부 갱신), `booking-jdbc`(PostgreSQL · MySQL, 표 여섯), `waiting-room`(로그인한 사람만 서는 대기열: 오픈 전 줄은 오픈 순간 한 번 섞고 그 뒤는 온 순서, 분당 입장 수, 서명한 순번표 · 입장권), `waiting-room-jdbc`. 모두 **꺼짐이 기본**이고 이 모듈들을 안 붙인 앱의 동작은 그대로다.
- 배치도는 스냅샷 + SSE 흐름(자리별 버전 `v`, 다시 붙으면 스냅샷)이다. `redis-core` 가 있으면 여러 대를 Redis pub/sub 로 잇는다 - Redis 가 없어도 앱은 뜨고 한 대 안의 반영은 멈추지 않으며, 구독이 끊겼다 다시 붙으면 그 인스턴스의 흐름 연결을 닫아 화면이 스냅샷으로 맞춘다.
- 결제(`payment` 가 있을 때): `BookingPayments` - 명시적 결제 시작(`POST /holds/{id}/checkout`)이 금액을 박고 자리를 고정하고(그 뒤 더하기 · 빼기는 `409 HOLD_LOCKED`, 「나가기」는 계속 된다), 주문 · 견적은 부수 효과 없이 박힌 금액만 읽으며, 결제되면 확정(금액이 다르면 안전망으로 환불), 보류 시간이 지난 뒤 늦게 온 결제는 자리를 다시 잡고 못 잡으면 자동 환불(`booking-refund` 작업, 주문당 하나), 같은 보류의 둘째 결제도 환불, 전액 환불이면 자리 반환. 대기열(`waiting-room`)이 있으면 대기실을 단 풀은 입장권을 본다. 운영자 경로(`skeleton.booking.admin.enabled` / `skeleton.waiting-room.admin.enabled`)는 기본 꺼짐(404).
- 새 마이그레이션 `V20261103100000__booking.sql` · `V20261103110000__waiting_room.sql` · `V20261103120000__booking_payment.sql`(두 방언). 서명 키 `skeleton.waiting-room.token.key`(`WAITING_ROOM_TOKEN_KEY`)는 보호 환경에서 없거나 약하면 기동 실패. 문서 `docs/modules/booking.md` · `waiting-room.md` · `docs/cloud-run-scale-to-zero.md`(미리 깨우기 · 열린 연결 수).
- `apps/sample`: 예약 조립 - `SampleCatalog` · `SampleOrderListener` 가 `itemType = "booking"` 을 `BookingPayments` 로 잇고, 로컬 씨앗이 풀 둘(「워크숍 20석」 무료 · 「소극장 공연 120석」 유료 R/S)과 대기실 둘(분당 30)을 만든다. 시험 `BookingHttpLoadIntegrationTest`(가상 스레드 1000 개가 HTTP 로 같은 10자리를 찍는다 - 200 열 번 · 나머지 `409 SEAT_TAKEN` · 5xx 0) · `modules/booking` 의 `noOptionalTest`. 프론트 짝 `@skeleton/waiting-room` · `@skeleton/booking`(react-skeleton, 진행 중).

### 콜드스타트로 로그인이 풀리는 문제 (2026-11-02)

- `auth-session`: 회전이 `markTokenUsed` 전에 후속 토큰을 먼저 넣는다 - 부분 실패(콜드 스타트의 DB 풀 타임아웃 등)가 나도 옛 토큰이 쓰이지 않은 채로 남아 같은 토큰의 재시도가 정상 회전이 된다. 보호 환경에서 `reuse-grace` 가 0 이면 기동 경고(`DeployGuard` 경고, 실패 아님). `apps/api` · `apps/sample` 은 `reuse-grace: 60s`(관행의 상한) - 실제 창은 grace 하나이고, 콜드 스타트로 응답을 잃은 클라이언트는 그 안에 같은 토큰으로 재시도해야 한다. 문서 `docs/cloud-run-scale-to-zero.md` §5.

### 공지 발송 - 견본 조립 (2026-11-03)

- `apps/sample`: `notification-broadcast-jdbc` 한 줄 + `broadcast.enabled` · `types: [notice.service, promo.notes-tips]` · `admin.enabled`, `push.types` 에 `notice.service`, `push.open-report.secret`(운영 값은 `SKELETON_NOTIFICATION_PUSH_OPEN_REPORT_SECRET`, 비면 클릭 통계만 꺼진다 - 로컬 · 시험은 고정 값). 통합 시험 `broadcast/BroadcastJourneyIntegrationTest`. `apps/workbench` 는 클래스패스에 두되 켜지 않는다(공존 증명). `scripts/test-new-project.sh` 의 샘플 기대값(모듈 목록 · `dbTestModules`)에 두 모듈을 더했다. 문서 `docs/sample.md` "공지 발송".

### 공지 발송 (2026-11-02)

- 새 모듈 둘 - `notification-broadcast`(서비스 운영자가 전체 · 역할 · 워크스페이스 · 앱 세그먼트(`AudienceSource`)에게 공지를 보낸다: 받는 사람 묶음마다 기존 `publish` 를 부르는 이어 달리기 단계 작업 · 즉시 / 예약(최대 90일) · 취소(큐 속 푸시 포함) · 중간 실패 뒤 이어 보내기 · 나에게 테스트 · 광고성 종류는 동의 없는 사람 제외 · 채널별 전달 / 클릭 통계 · 권한 `notification-broadcast.read` / `.send`(기본 역할 없음) · 운영자 경로 `/api/v1/admin/broadcasts`)와 `notification-broadcast-jdbc`(저장 + 큐 어댑터, 두 방언, 마이그레이션 `V20261102110000`). **꺼짐이 기본**(`skeleton.notification.broadcast.enabled`, 운영자 경로는 `admin.enabled` 도 있어야 열림) - 이 모듈들을 안 붙인 앱의 동작은 그대로다. 문서 `docs/modules/notification-broadcast*.md`.

### 알림 채널 표지 · 전달 고리 · 푸시 클릭 열람 (2026-11-02)

- `notification`: `NotificationEvent.channels`(null = 모든 채널, 집합 = 그 안의 채널만 - 좁히기만) · `NotificationChannelDeclaration` · 전달 고리 `NotificationDeliveryHook`(`halted` · `onQueued` · `onOutcome` · `onOpened`, 모두 기본 no-op) · `NotificationInboxRepository.eventStats`(기본 null). 안 쓰는 앱의 동작은 그대로다. `notification-jdbc`: 알림함 줄의 `recipient_ids_json` 이 **그 줄의 받는 사람 한 명만** 담는다(옛 줄은 그대로) · 새 색인 `idx_notification_inbox_event`(마이그레이션 `V20261102100200`, 줄이 많은 표는 한가한 때 배포) · `eventStats`.
- `notification-push`: `channels` 에 `push` 가 없으면 건너뜀 · 전달 고리 호출(`onQueued` · `onOutcome`, 멈춘 이벤트의 큐 푸시는 보내지 않음) · `notification-push-jdbc` 의 DEAD 고리가 FAILED 를 알린다.
- 푸시 클릭 열람(기본 꺼짐): `skeleton.notification.push.open-report.secret`(32자 이상)을 주면 웹 푸시 페이로드에 서명 토큰 `open` 이 실리고, 로그인 없는 `POST /api/v1/push/opened` 가 열리며(토큰이 인증), 같은 클릭은 한 번으로 센다(`push_opens`, 마이그레이션 `V20261102100100`). 위조 · 다른 이벤트 · 주인이 바뀐 기기의 토큰은 400 `PUSH.INVALID_OPEN_TOKEN`. FCM 전달기는 아직 `open` 을 싣지 않는다.

### 푸시 알림 (2026-10-31)

- 새 모듈 다섯 - `notification-push`(알림이 받는 사람의 **기기로도** 간다: 기기 등록 `PUT/DELETE /api/v1/push/devices/{installationId}` · 시험 알림 · 종류 × 채널 「푸시만 끄기」 `GET/PUT /api/v1/push/preferences` · 잠금 화면 `lock-screen: FULL|HIDDEN` · 세션이 끊기면 기기도 · 오래된 기기 정리), `notification-push-jdbc`(기기 · 끄기 저장 + 발송 작업을 `job-queue-jdbc` 에, 두 방언), `notification-webpush`(VAPID 웹 푸시, RFC 8291 암호화는 JDK · 끝점 허용 목록 · 키 쌍 기동 검사), `notification-fcm`(FCM HTTP v1, 서비스 계정 -> 접근 토큰), `notification-push-legal`(광고성 푸시의 동의 어댑터). 모두 **꺼짐이 기본**이고 `notification` 계약은 바뀌지 않는다 - 이 모듈들을 안 붙인 앱의 동작은 그대로다. 문서 `docs/modules/notification-push*.md` · `notification-webpush.md` · `notification-fcm.md` · HTTP 계약 `docs/push-http-contract.md` · 키 만들기 `docs/real-provider-setup.md` §15.
- 광고성 정보 규칙(`skeleton.notification.advertising.types` — 채널과 무관한 부품 `AdvertisingGate` 는 `notification`, 동의 정책 어댑터는 새 모듈 `notification-legal`, 지금 걸려 있는 곳은 푸시 채널뿐): 동의(`marketing`)가 없거나 철회 · 2년 만료 · 새 판 · 조회 실패면 작업이 안 생긴다 · 야간(21~08시, 받는 사람 시간대)은 야간 동의(`marketing-night`)가 없으면 다음 08시로 보류 · 제목 `(광고)` 표기는 채널이 붙인다 · 동의 변경 통지와 2년 재확인 안내 · `GET /api/v1/push/advertising`. 법률 자문이 아니다 - 문서 내용 · 전송자 정보는 앱 몫. 시작 검사(정책 빈 · `fallback-zone` · `sender-name` · `ttl` ≥ 12h)가 어긋나면 기동 실패.
- `legal` + `legal-jdbc`: `ConsentChangeListener`(동의 변경을 듣는 자리) · `ConsentStore.latestAgreementsBefore`(기본 구현이 던진다 - **`ConsentStore` 를 직접 구현한 앱은 이 한 메서드를 더해야 광고 재확인이 돈다**) · 동의 출처 `reconfirm`.
- 배포(`DeployGuard` `notification-webpush` · `notification-fcm`): 켰는데 VAPID 키가 비었거나 한 쌍이 아니거나 · 시험 키이거나 · 허용 목록에 `http://` 항목이 있거나, FCM 서비스 계정이 비었거나 못 읽으면 보호 환경(`stage|prod`)에서 **기동 실패**. 선언에서 바꿀 것은 [docs/deploy.md](docs/deploy.md) §7 · §11 의 표(운영자 비밀 `<P>_NOTIFICATION_WEBPUSH_VAPID_PRIVATE_KEY` · FCM `<P>_NOTIFICATION_FCM_CREDENTIALS`). **VAPID 키 쌍을 바꾸면 모든 웹 구독이 다음 방문까지 끊긴다.**
- `apps/sample`: 다섯 모듈 조립 - `push.enabled` · `lock-screen: FULL`(일부러 명시) · `types` 일곱 · 광고 종류 `promo.notes-tips` + `sender-name` · `fallback-zone: Asia/Seoul` · `stale-cleanup`(60일) · `webpush.enabled: true`(로컬 프로필은 시험용 VAPID 고정 쌍, `SKELETON_NOTIFICATION_WEBPUSH_VAPID_*` 로 덮는다) · `fcm.enabled: ${SKELETON_NOTIFICATION_FCM_ENABLED:false}` · 이메일 없는 계정도 하는 푸시 설정 경로 넷(`email.extra-exclude-paths`, `WriteGateCensusTest`) · 받는 사람 시간대 `push/SamplePushConfiguration`(계정 프로필의 `timeZone`) · 견본 `legal` 문서에 `marketing-night`(DRAFT · 견본임을 적음, ko/en)과 푸시를 말하는 `marketing`. 통합 시험 `push/PushJourneyIntegrationTest`. `apps/workbench` 는 클래스패스에 다섯을 모두 두되 켜지 않는다(공존 증명).
- 프론트 짝 `@skeleton/push`(react-skeleton). `ModuleDocumentationTest` 의 알려진 패키지에 더했다.

### 쓰는 곳 수정 (files review fix1)

- `review`: 사진이 이미지인지를 확장자가 아니라 이미지 모듈의 상태 줄로 정한다(`.heif` · 확장자 없는 키에서 원본이 남에게 가던 것). 줄이 없는 이미지 꼴 키는 남에게 404.
- `board`: 댓글 사진의 서명 열람 - 댓글을 관리하는 글 주인(다른 계정)에게는 이미지 모듈이 있을 때 원본 대신 변환본(`BoardUploads.signed(key, privileged)`). 이미지 모듈을 켜기 전에 공개 영역으로 복사된 사진(원본 사본)은 전체 대조가 맞추기 큐에 다시 넣어 변환본으로 덮어쓴다(`PublicImages.unregistered`). 켠 뒤 최대 하루 동안은 옛 사본이 남는다.

### 형식 협상 · 변환 대기 표시 (files K3b, 2026-11-02)

- `board`: `attachmentImages` 에 `alternates: { "image/webp": { thumb, display } }`(엔진이 WebP 도 만들 때만 채워진다, 아니면 `{}` - 공개 영역에 `.alt.webp` 사본을 따로 복사한다) · 새 `attachmentsPending: [키]`(변환 중인 이미지 - 이때 `attachmentUrls` 에서 주소를 뺀다. 원본을 대신 줄 수 없고 주소는 404 였다). 상태 줄이 없는 옛 첨부와 PDF 는 그대로. platform `PublicUploads.imagesOf` 가 `PublicImages(ready, pending, refused)` 를 돌려준다(K3 에서 더한 것의 모양 변경).
- **수정**: 전체 대조가 썸네일 사본을 고아로 지우던 것을 고쳤다(`publicKeysOf` 로 센다). `review` 사진 302 · `POST /storage/images` 는 `Accept` 로 WebP 를 고르고 `Vary: Accept` 를 단다.
- `storage`: 버려진 회원 업로드 정리가 지우기 직전에 사용처를 한 번 더 묻는다(훑는 사이 붙은 키).

### 이미지 변환본을 쓰는 곳 (files K3, 2026-11-02)

- `board`: 응답에 `attachmentImages: { <첨부 키>: { width, height, thumb, display } }` 를 **덧붙인다**(공개된 항목의 변환이 끝난 이미지만, 공개 주소 - 이미지 모듈이 없으면 키가 없다). `attachmentUrls` 는 그대로. 새 platform 계약 `PublicUploads.imagesOf`(기본 빈 맵) · `PublicUploadImage`. 변환 전에 승인된 글의 복사는 맞추기 큐가 `UploadVariantsPendingException` 으로 다시 한다.
- `review`: `GET /api/v1/reviews/{id}/photos/{index}?variant=thumb|display`(없으면 `display`) - 이미지 모듈이 있으면 변환본 서명 주소로 302, 변환 전에는 올린 사람 · 운영자만 원본 · 그 밖은 404(+ 지연 등록). 이미지가 아닌 첨부와 이미지 모듈이 없는 앱은 지금과 같다. 새 `ReviewReader.photoRef`.
- `apps/sample`: `storage-image` · `-jdbc` · `-imageio` + `storage.image.enabled: true`(크기는 모듈 기본) + 버려진 회원 업로드 정리(`storage.web.cleanup.enabled: true`, 노트 첨부 · 내보내기는 `NoteUploadKeys` 가 대답한다). imgproxy · PDF 썸네일은 쓰지 않는다. `apps/workbench`: 새 모듈 다섯을 꺼진 채 얹었고, 설정 스니펫 시험이 중첩된 접두사(`skeleton.storage` ⊃ `.image` ⊃ `.pdf`)를 가장 긴 것으로 센다.
- `docs/deploy.md`: 기본 엔진은 headless AWT(네이티브 이미지에서는 빼고 imgproxy 로).

### 버려진 회원 업로드 정리 (files K6, 2026-11-02)

- `storage`: **꺼진 채 시작하는** `skeleton.storage.web.cleanup.{enabled,min-age,batch-size}`(7일 · 500) - 업로드 접두사 아래에서 나이를 넘기고 어떤 `UploadedKeyUsage` 도 쓴다고 하지 않은 원본을 한 시간마다 지운다(`StorageMemberCleanup`, `scheduler` 필요). 비회원 영역 · 공개 영역 · 변환본 접두사는 건드리지 않고, 이미지 모듈이 있으면 변환본 · 상태 줄도 같이 지운다.
- `platform`: `UploadKeyHolder`(업로드 키를 저장하는 모듈의 표지 빈) · `UploadedKeyUsage.answers`(대답하는 모듈 이름, 기본 빈 집합 - 기존 구현은 그대로 컴파일된다) · `UploadedKeyUsages.unanswered`. 정리를 켰는데 대답 없는 표지가 있거나 `UploadedKeyUsage` 가 하나도 없으면 **기동 실패**(메시지에 모듈 이름).
- `board` · `review` 가 표지(`board` · `review`)를 낸다. `board-jdbc` 의 `UploadedKeyUsage` 가 `board` 를 대답하고, `review-jdbc` 에 새 `UploadedKeyUsage`(`review_photos` 의 저장 키)가 생겼다. 앱이 자기 표에 업로드 키를 저장하면 표지 + `answers` 가 있는 사용처를 짝으로 둔다.

### 문의 · 의견 받기 (2026-11-01)

- `inquiry` + `inquiry-jdbc` (새 모듈): 로그인 없이도 보내는 한 줄 폼. 공개 경로 `POST /api/v1/inquiries`(202 `no-store`, 종류 `QUESTION`·`FEATURE`·`BUG`·`OTHER`, 본문 10~2000자, 답장 이메일·`context` 선택, 어긴 칸을 한꺼번에 `INQUIRY.INVALID` `data.violations`) — 값 검사 → 한도(로그인하지 않으면 `ClientIps.limitKey` 별 5/h, 로그인하면 계정별 10/h, `RateLimitStore` 빈이 있으면 그것) → (로그인하지 않았으면) 사람 확인 → 저장 → 리스너. 로그인한 호출은 `Authentication.name` 이 계정으로 붙고 사람 확인을 건너뛴다. 본문 · 이메일은 `toString` 으로 안 찍힌다.
- 사람 확인 `InquiryHumanCheck`(기본 **통과** - 공개 서비스는 `captcha-turnstile` 을 붙이거나 직접 구현) · 접수 경보 `InquiryListener`(여럿 가능, 던져도 접수는 끝난다). `captcha-turnstile` 검증기 빈이 있으면 사람 확인을 자동으로 잇고(`InquiryTurnstileAutoConfiguration`), `alert` 의 `OwnerAlerts` 가 있으면 「문의 #번호 (종류)」를 알린다(`InquiryAlertAutoConfiguration` - 본문 · 이메일 없음). 둘 다 `compileOnly` 이고 `noOptionalTest` 가 없는 쪽을 증명한다.
- 운영자 경로(`skeleton.inquiry.admin.enabled=true`, 모듈 기본 꺼짐 → 404): `GET /api/v1/admin/inquiries?status&limit`(권한 `inquiry.read` - 계정 id 는 응답에 없고 로그인 여부만) · `PUT …/{id}/status {status}`(권한 `inquiry.handle`, 운영 기록 `inquiry.status.changed`). 두 권한은 기본 역할 없이 ADMIN 전권만. 탈퇴하면 `AccountErasureListener`(`inquiry`)가 계정 연결만 끊고 본문은 남는다.
- 표 `inquiries`(마이그레이션 `V20261101100000__inquiries`, PostgreSQL · MySQL, 계정 id 외래 키 없음). 문서 `docs/modules/inquiry.md` · `inquiry-jdbc.md`. 프론트 짝은 react-skeleton `@skeleton/inquiry`.
- `apps/sample`: `inquiry` · `inquiry-jdbc` 조립(운영 경로 켬), 시험 `inquiry/InquiryJourneyIntegrationTest`. `apps/workbench`: `inquiry-jdbc` 클래스패스 추가.

### 친구초대 보류 · 확인 · 취소 (2026-10-31)

- `campaign` + `campaign-jdbc`: 초대 이벤트 설정 `qualifyEvent`(신호 이름) · `holdDays`(0~90, 초대자 보상 보류) · `reviewSameNetwork`(같은 네트워크면 운영자 승인까지 보류) - 모두 비우면 예전 동작 그대로. 관계 상태 `REVIEW` · `HELD` · `CANCELED`, 표시 `SAME_NETWORK`(네트워크 값은 30일 뒤 지운다), 해제 주기 작업(`scheduler` 가 있으면 10분마다, 컴파일 전용), 마이그레이션 `V20261031090000__campaign_referral_review`(열 더하기만). `DeployGuard` 는 `reviewSameNetwork` 인데 `skeleton.web.client-ip.mode` 가 비었으면 경고한다.
- `campaign` HTTP: `GET /api/v1/referrals/me` 에 `canClaim` · `claimUntil` 을 더했다(더하기만) · 새 `GET /api/v1/referrals/me/invitees`(가린 이름, 사용자용 상태 `WAITING` · `PENDING` · `REWARDED` · `NOT_REWARDED`) · `me` 와 `claim` 이 호출자 네트워크(`ClientIps.limitKey`)를 넘긴다 · 운영자 `GET /api/v1/admin/referrals`(이름은 `account.read` 도 있을 때만) · `POST …/{inviteeId}/approve` · `POST …/{inviteeId}/cancel {reason}`(`skeleton.campaign.admin.enabled`, `campaign.manage` - 새 권한 없음) · 운영 기록 `campaign.referral.approved` · `campaign.referral.canceled`.
- **파괴 변경**: `Referrals` 가 `fun interface` 에서 빠졌다(메서드가 `qualify(inviteeId, event)` · `cancel` · `releaseDue` 로 늘었다 - 람다로 구현하던 코드는 `object :` 로; 부르는 쪽 `qualify(inviteeId)` 는 그대로). `CampaignStore.settleReferral` 은 `transitionReferral(from, to, …)` 로 바뀌었고 목록용 `listReferrals` 가 늘었다 - `CampaignStore` 를 직접 구현한 대역은 고쳐야 한다. `ReferralService.me(accountId, network)` · `claim(inviteeId, code, network)` 에 선택 인자가 늘었다.
- `apps/sample`: 씨앗의 「친구 초대」에 `qualifyEvent: first-payment` · `holdDays: 7` · `reviewSameNetwork: true`, `CheerOrderListener` 가 `qualify(id, "first-payment")` · 환불 때 `cancelPending(id, "refunded")` - 보류 · 확인 중인 보상을, 자격을 만든 그 첫 결제(`cheers.opened_referral`, 새 마이그레이션)가 전액 환불될 때만 거둔다. 다른 주문 · 일부 환불은 그대로 둔다. **이미 만들어진 로컬 DB 는 바뀌지 않는다**(씨앗은 이름으로 찾아 없을 때만 만든다) - 새 설정을 보려면 `docker compose down -v`. 시험은 보류 해제 · 환불 취소 · 상한(`RewardsFlowIntegrationTest`).
- `campaign` **파괴 변경**: `Referrals` 인터페이스에 `cancelPending(inviteeId, reason)` 이 늘었고(`HELD` · `REVIEW` 만 끊는다, `cancel` 은 `CLAIMED` 도 그대로 끊는다 - 직접 구현한 코드는 메서드를 더해야 한다) `qualify` 가 `Boolean` 을 돌려준다(이 호출이 관계를 움직였으면 `true`; 부르는 쪽은 그대로 컴파일된다). `scheduler` 가 없거나 꺼져 있으면(`skeleton.scheduler.enabled=false`) 보류를 안 써도 앱이 `releaseDue()` 를 주기적으로 불러야 네트워크 값이 30일 뒤 지워진다 - 문서에 적고 `ReferralDeployGuard` 가 경고한다.
- **동작 변경**: 초대 승인(`POST /api/v1/admin/referrals/{inviteeId}/approve`)은 초대자나 초대받은 사람이 운영자 자신이면 `403 CAMPAIGN.REFERRAL_SELF_APPROVAL` - 설정으로 풀 수 없다(취소는 그대로). 해제 작업(`releaseDue`)은 건마다 격리돼 한 건의 예외가 나머지 해제와 네트워크 정리를 멈추지 않는다(실패 건은 `HELD` 로 남아 다음 회차에 다시, 로그 WARN).
- 한계: 탈퇴 후 재가입은 막지 않는다. 회수는 보류 중 취소까지이고, 지급 뒤에는 각 모듈의 회수 도구를 쓴다([docs/modules/campaign.md](docs/modules/campaign.md)).

- `account`: `AccountRepository.findByIds`(기본은 하나씩, `JdbcAccountRepository` 는 `where id in (…)` 덩어리 질의, 메모리 구현도 재정의). `RepositoryAccountLabels` 가 이걸 한 번만 불러, 쿠폰 운영 목록 · 배지 수여 내역의 계정 이름 조회가 쪽마다 N+1 이던 것이 질의 한 번이 된다. 동작은 그대로.

### 2단계 인증 고리 (2026-10-31)

- `auth`: `SecondFactorGate`(`challenge(account): SecondFactorChallenge?`) - 모든 로그인(비밀번호 · 소셜 · 매직 링크 · 탈퇴 취소)이 지나는 `AuthTokenResponseFactory.issue` 한 곳에서, 막힌 계정을 거른 다음 켜진 계정에 세션 · 토큰 없이 `403 AUTH.MFA_REQUIRED` + `data{mfaToken, methods, expiresAt}` 를 낸다. 두 번째 단계를 마친 로그인은 `issueAfterSecondFactor`, 새로고침(`issueWith`)은 묻지 않는다. `PasswordLoginService` 는 이때도 1단계 통과로 보고 `LoginHooks.onSuccess` 를 부르고 해시를 올린다. 고리 빈이 없으면 응답은 이전과 바이트까지 같다(`AuthTokenResponseFactory` 생성자에 `secondFactorGates` 가 `operatorAccess` 와 `sessions` 사이에 들어갔다 - 이름으로 넘기지 않고 직접 만든 앱은 확인).
- `account`: 이벤트 `MFA_ENABLED` · `MFA_DISABLED` · `MFA_RESET_BY_ADMIN` · `MFA_RECOVERY_CODES_REGENERATED` · `MFA_RECOVERY_CODE_USED` · `MFA_VERIFIED` · `MFA_FAILED` · `MFA_THROTTLED`, 메일 `MailKind.MFA_NOTICE`(ko/en 골든, `vars["change"]`; `AccountMailTemplates` 를 바꿔 끼운 앱은 새 종류를 처리해야 한다), `ChallengePurposes.MFA_LOGIN`, `Reauth.check(accountId, …)` 오버로드. 탈퇴 취소 응답이 2단계 고리 때문에 403 이어도 첫 단계 로그인(`LOGIN_SUCCESS`)은 남는다.

### 2단계 인증 필수 문 · 운영자 해제 (2026-10-31)

- `auth-mfa`: **필수 문** - `skeleton.auth-mfa.required-for: OPERATORS | ALL`(모듈 기본 `NONE`)이면 필수인데 등록 전인 계정은 로그인은 되고, MVC 인터셉터가 허용 목록(`/api/v1/auth` 아래 · `<base-path>` 아래 · `GET /account/me` · `POST /account/reauth/confirmation` + `required.extra-exclude-paths`) 밖을 `403 MFA.ENROLLMENT_REQUIRED` 로 막는다. 계정 상태는 요청마다 기본키 한 번 + 30초 캐시(등록 · 끄기 · 운영 해제 · 탈퇴는 바로 지운다). `OPERATORS` = `OperatorAccess` 권한이 하나라도 있는 계정. 필수 문에 걸린 계정은 방금 로그인한 세션(`required.fresh-login-window`, 15분)이면 다시 인증 없이 등록한다. 설정이 `NONE` 이고 `MfaPolicy` 빈도 기본이면 문은 서지 않는다.
- `auth-mfa`: 등록 필수 문은 `http.enabled` 와 떼어 서고(경로를 닫아도 `required-for` 가 조용히 무시되지 않는다), break-glass 요청(`auth` 의 `BreakGlassAuthentication` - break-glass 필터만 단다)은 건너뛴다(비상문에 2단계를 걸지 않는다).
- `auth` · `account` · `auth-mfa`: 탈퇴 대기 + 2단계 켜짐 - 비밀번호만으로 취소 토큰을 받지 못한다. 로그인은 먼저 `403 AUTH.MFA_REQUIRED`, `/verify` 뒤에야 `403 AUTH.ACCOUNT_DELETION_PENDING` + `restoreToken`(payload 에 2단계 통과 표지)이 나오고, 취소는 표지가 있을 때만(표지 없이 2단계 켜진 계정 → 410 `ACCOUNT.TOKEN_INVALID`, 상태 변화 없음). `SecondFactorGate.enrolled(account)`(기본 false) · `AuthAccount.blockDataAfterSecondFactor` · `DeletionService.cancelWithMethod(…, secondFactorEnrolled)` 추가.
- `auth`: `NonInteractiveAuthentication` 표지 인터페이스 - 화면 앞의 사람이 아닌 자격(API 키 …)의 `Authentication` 이 구현하고, 사람에게만 거는 문(2단계 등록 필수)이 읽어 건너뛴다. `api-key` 의 `ApiKeyAuthentication` 이 구현한다 - 두 모듈은 서로를 모른다.
- `auth-mfa`: 운영자 해제(`skeleton.auth-mfa.admin.enabled=true`, 모듈 기본 꺼짐 → 404) - `GET /api/v1/admin/mfa/accounts/{id}`(권한 `account.read`) · `POST …/{id}/reset {reason}`(권한 `mfa.reset`, 기본 역할 없음): 자기 자신 409 `MFA.SELF_RESET` · 높은 권한 계정 403 `MFA.ESCALATION` · 꺼진 계정 409 `MFA.NOT_ENABLED` → 비밀 · 복구 코드 삭제, 대상의 모든 세션 종료, 메일(`MFA_NOTICE` `change=reset`), `MFA_RESET_BY_ADMIN`, `OperatorAuditLog` `mfa.credential.reset`(대상 id 만). 본인 확인 없이 쓰지 말 것(모듈 문서).
- `apps/sample`: `auth-mfa` · `auth-mfa-jdbc` 조립 - `totp.issuer: Notes` · `required-for: OPERATORS` · `admin.enabled: true`. **이 앱은 이제 암호화 키 `SKELETON_CRYPTO_KEYS_MAIN` 없이는 기동하지 않는다**(배포 선언 `secrets:` 에 이름 추가). 시험 설정은 `required-for: NONE` 이고 `MfaJourneyIntegrationTest` 만 OPERATORS 로 켠다.

### 2단계 인증 TOTP (2026-10-31)

- `auth-mfa` + `auth-mfa-jdbc` (새 모듈): 인증 앱(TOTP) 2단계 인증. `auth` 의 `SecondFactorGate` 구현이라 **모든 로그인 길**(비밀번호 · 소셜 · 매직 링크 · 탈퇴 취소)이 켜진 계정에 `403 AUTH.MFA_REQUIRED`(대기 5분 · 5번)를 내고, 공개 `POST /api/v1/auth/mfa/verify {mfaToken, code | recoveryCode}` 가 로그인과 같은 응답을 낸다.
- `auth-mfa` 경로: 등록 `POST /api/v1/auth/mfa/totp/enrollment`(**다시 인증**, 비밀 · `otpauth://` · 서버가 만든 QR 경로 `qr{size, path}`) → `…/enrollment/confirm {code}`(첫 등록이면 복구 코드 10개 한 번뿐 · 재등록은 옛 비밀을 새 것이 확인될 때까지 두고 코드를 유지 · 켤 때 이 세션 말고 모든 세션 종료) · `POST …/recovery-codes`(다시 인증) · `POST …/disable`(**다시 인증 + 지금 코드**) · `GET /api/v1/auth/mfa`(`{enabled, enabledAt, recoveryCodesRemaining, required}`).
- `auth-mfa` 규칙: TOTP 는 RFC 6238 고정값(SHA1 · 6자리 · 30초 · ±1 걸음 · 비밀 160비트 - 설정으로 열지 않는다). 같은 걸음의 코드는 두 번 받지 않는다(`last_used_step` 조건부 UPDATE, 동시에 몰려도 하나만). 한도: 대기 5번 → 410 `MFA.CHALLENGE_EXPIRED` · 계정 틀린 시도 15분 10번 · 하루 30번 → 429 `MFA.TOO_MANY_ATTEMPTS` + `Retry-After` + 창마다 메일 한 통(맞은 시도는 세지 않는다). 틀린 코드는 400 `MFA.CODE_INVALID`(`data.attemptsLeft`). 비밀은 `crypto` 의 `TextEncryptor` 봉투로만 저장하고(키가 없으면 이름을 적고 기동 실패), 복구 코드(16자 base32 × 10)는 SHA-256 해시만 저장한다.
- `auth-mfa` 연결: 이벤트 `MFA_*` · 알림 메일 `MFA_NOTICE` · 탈퇴 때 삭제 · `MfaPolicy`(`skeleton.auth-mfa.required-for`, 모듈 기본 `NONE` - 필수 계정은 끌 수 없다 409 `MFA.REQUIRED_BY_POLICY`; 등록 전 계정을 막는 문과 `OPERATORS` 판정 · 운영자 해제는 다음 조각). 마이그레이션 `V20261031110000__auth_mfa`(`mfa_totp` · `mfa_recovery_codes`). 문서 `docs/modules/auth-mfa.md`.
- `apps/workbench`: `auth-mfa-jdbc` 를 클래스패스에 추가(설정 스니펫 · 모듈 목록 시험), 자동설정은 `application.yml` 에서 꺼 둔다(account 위에 얹힌 모듈).

### API 키 (2026-10-31)

- `api-key` + `api-key-jdbc` (새 모듈): B2B 호출자용 API 키. 사용자 경로 `GET · POST /api/v1/api-keys`(발급은 **다시 인증**, 선언된 범위만, 만료 선택, 토큰은 발급 응답에만 `no-store`) · `DELETE …/{id}`(본인 회수, 남의 키 404) · `GET …/scopes`. 토큰은 `<접두사>_<base62 32자>`(모듈 기본 접두사 `apk`), 저장은 SHA-256 해시뿐. 키로 온 요청(`Authorization: Bearer`)은 주인 계정에 **역할을 비운** 주체로 움직이고, 처리기에 `@ApiKeyScope` 표시가 있고 키가 그 범위를 가질 때만 닿는다(**기본 거부** - 표시 없음 `API_KEY.NOT_ALLOWED` · 범위 없음 `API_KEY.SCOPE_MISSING`). 모르는 키 · 만료 · 회수는 401 `API_KEY.INVALID`/`EXPIRED`/`REVOKED`, 주인이 막히면 403 `API_KEY.OWNER_BLOCKED`. 모듈 기본: 활성 키 10개 상한 · 키별 한도 꺼짐 · 만료 상한 없음(`skeleton.api-key.rate-limit.capacity` · `max-lifetime` 은 앱이 켠다). `last_used_at` 은 1분 해상도 조건부 UPDATE, 탈퇴 때 그 계정의 키를 지운다. 소유자 종류의 확장점 `ApiKeyOwnerPolicy`(1차 `ACCOUNT` 본인만). 마이그레이션 `V20261031100000__api_keys`. 문서 `docs/modules/api-key.md`.
- `api-key`: 운영자 경로(`skeleton.api-key.admin.enabled=true`, 모듈 기본 꺼짐 → 404) - `GET /api/v1/admin/api-keys?ownerId&status&cursor`(권한 `api-key.read`, 새것부터 커서, 계정 이름은 `account.read` 도 있을 때만) · `POST …/{id}/revoke {reason}`(권한 `api-key.revoke`, 사유 필수, 운영자 id 로 회수 → 주인 목록엔 `revokedBy: OPERATOR`, `OperatorAuditLog` `api-key.key.revoked`). 권한 선언 `api-key.read` · `api-key.revoke`(기본 역할 없음). `ApiKeyStore.page` 추가(구현체를 직접 둔 앱은 이 한 메서드를 더해야 한다).
- `account`: 이벤트 `API_KEY_CREATED` · `API_KEY_REVOKED`(detail `keyId` · `by`, 토큰 · 사유 없음). 본인 발급 · 회수와 운영 회수가 낸다.
- `apps/sample`: `api-key` · `api-key-jdbc` 조립 - 범위 `notes.read` · `notes.write`(`NoteController` 의 읽기 셋 · 쓰기 셋에 표시, 내보내기는 키로 닿지 않는다), yml `token-prefix: notes` · `rate-limit.capacity: 60` · `max-lifetime: 365d` · `admin.enabled: true`. 통합 시험 `apikey/ApiKeyJourneyIntegrationTest`.
- `platform`: `@ApiKeyScope` · `ApiKeyScopeDeclaration` - 앱 · 모듈이 `api-key` 에 의존하지 않고 「키로 열 경로와 범위」를 선언한다(`PermissionDeclaration` 처럼). `api-key` 가 없으면 아무 일도 안 한다.
- `auth`: `BearerTokenAuthenticator` 고리 - `JwtAuthenticationFilter` 가 Bearer 를 JWT 로 읽기 전에 등록된 빈들에게 먼저 묻는다(거절은 `BearerTokenRejectedException` 의 에러 코드 · 상태로 응답). 빈이 없으면 필터의 동작은 이전과 같다.
- `apps/workbench`: `api-key-jdbc` 를 클래스패스에 추가(설정 스니펫 · 모듈 목록 시험), 자동설정은 `application.yml` 에서 꺼 둔다(account 위에 얹힌 모듈).

### 워크스페이스 (팀 · 조직) (2026-10-30)

- `platform` + `account`: `AccountFacts.verifiedEmail(accountId)`(기본 null — 기존 구현은 안 깨진다, `account` 가 확인된 이메일을 준다) · 계약 `AccountDeletionCheck`/`DeletionBlocker`(삭제를 막는 이유를 모듈이 `account` 를 모르고 내놓는 자리). 계정 삭제 요청은 이것을 모아 하나라도 있으면 `409 ACCOUNT.DELETION_BLOCKED`(`data.blockers: [{module, code, refs}]`, 재인증을 묻기 전에 답한다). 구현이 없으면 동작은 그대로다.
- `workspace` + `workspace-jdbc` (새 모듈): 워크스페이스 만들기 · 역할(소유자 > 관리자 > 멤버, 소유자는 정확히 하나 — DB 유니크 + 줄 잠금) · 이름 · 주소(slug, 바꾸면 옛 주소가 남아 다른 팀이 못 가져가고 `by-slug` 가 푼다) · 멤버 목록 · 역할 바꾸기 · 추방 · 탈퇴 · 소유권 이전 · 경계 `CurrentWorkspace`(헤더 `X-Workspace-Id`, 요청마다 DB 로 멤버십 확인 — 없는 · 남의 · 닫힌 팀은 같은 404) · 좌석 상한 계약 `WorkspaceSeatPolicy`(기본 무제한) · 계정 삭제 요청 막기와 삭제 안전망(가장 오래된 관리자 → 멤버에게 이전, 혼자면 닫음). 표 넷(`V20261030100000__workspaces`, 초대 표도 여기서 만든다). 문서 `docs/modules/workspace.md`. `apps/workbench` 에 `workspace-jdbc` 추가.
- `workspace` 초대(`skeleton.workspace.invitation.enabled=true`, 기본 꺼짐; `AccountFacts` 가 없으면 기동 실패): 한 번에 20개 주소 · 7일 만료 · 재발송(새 토큰, 옛 링크 즉시 무효, 60초 간격) · 취소 · 로그인 없는 미리보기 · 확인된 이메일이 같을 때만 수락(좌석 상한은 잠금 아래에서 — 동시 수락으로 못 넘는다). 토큰은 sha256 만 저장. 메일 틀 ko/en(`WorkspaceInvitationMail` 로 교체), `notification-mail` 이 없으면 로컬은 링크를 로그로 · stage/prod 는 `DeployGuard`, 링크 주소 `skeleton.workspace.mail.link-base-url`(프로젝트 모드는 프로젝트마다, `ProjectConfigKeys` 에 `workspace.mail.`). 이미 멤버인 확인된 주소는 `alreadyMember` 로 거절(`platform` `AccountFacts.accountIdByVerifiedEmail` 기본 null, `account` 구현). ADMIN 초대의 재발송 · 취소는 소유자만.
- `workspace` 운영자 읽기(`skeleton.workspace.admin.enabled=true`, 기본 꺼짐 → 404): `GET /api/v1/admin/workspaces?q&cursor` · `…/{id}`, 권한 `workspace.read`, 계정 이름은 `account.read` 도 있을 때만.
- 고침: `by-slug` 입력은 형식 검사 후 소문자로(PG · MySQL 답 동일) · slug 를 차지한 뒤 옛 slug 기록 재확인(PG 경쟁) · 계정 삭제가 소유자 줄을 지우지 않음 · 초대 토큰 요청 본문 `toString` 가림 · CORS 기본 허용 헤더에 `X-Workspace-Id`.

- `apps/sample`: `workspace` · `workspace-jdbc` 조립(운영자 읽기 · 초대 켜기, 로컬 링크 주소) · 노트 `workspace_id`(`V20261030140000__notes_workspace`) - 헤더 `X-Workspace-Id` 가 있으면 그 워크스페이스의 노트(멤버 읽기 · 쓰기, 지우기는 쓴 사람 · ADMIN 이상), 없으면 예전처럼 내 노트 · 견본 `SubscriptionSeatPolicy`(소유자의 구독 → 무료 3 · 유료 10, 결제 코드는 그대로) · 로컬 씨앗 「Example Team」(`example-team`). 문서 `docs/sample.md` 「워크스페이스」.
### 리뷰 · 평점 (2026-10-30)

- `review` + `review-jdbc` (새 모듈, 핵심): 아무 대상(`type` + `id`, 종류는 `skeleton.review.target-types` 에 적은 것만 — 기본 비어 있음)에 별점 1~5 · 본문 · 계정×대상 하나(고쳐 쓰고, 지운 뒤 다시 쓰면 같은 줄이 되살아난다) · 대상별 평균/분포(원자적 집계, `PUBLISHED` 만) · 정렬/거르기 · 도움돼요 · 구매 인증 배지 · `require-purchase`(구매자만, 기본 꺼짐) · 내 리뷰 · 일괄 요약. 응답 어디에도 계정 id 가 없다(작성자는 `AuthorDirectory` 이름 · 꼬리표). 마이그레이션 `V20261030150100__reviews`(신고 · 답글 · 사진 표까지 한 벌 — 운영 조각이 채운다). `/api/v1/reviews` 요약 · 일괄 요약 · 목록 읽기는 앱이 `skeleton.review.http.allow-anonymous-read=true` 로 열면 로그인 없이 읽는다(모듈 기본 `false`).
- 앱이 잇는 자리: `ReviewTargets`(대상 확인) · `ReviewPurchases.record/revoke`(구매 신호, 같은 `ref` 는 한 줄) · `ReviewEventListener`(공개/내림, **쓰기 트랜잭션 안** — 던지면 쓰기도 실패) · `ReviewPolicy` · `ReviewStats.of`(목록 응답에 평균 끼우기) · `Reviews.countWritten`. `review` 는 상품 · 결제 · 보상을 모른다. 문서 `docs/modules/review.md`.
- `review` 운영 조각: 신고(사유 코드, 계정당 한 번) · 운영 큐 · 숨김/되살리기/문제없음 · 자동 가림 `report.auto-hide-at`(기본 0 = 꺼짐) · 운영자 답글(리뷰당 하나) · 사진(저장 키만, `max-photos`, 볼 때 `PrivateUploadAccess` 서명 주소 `302` + `Cache-Control: private`, 키에 계정 id 가 있으면 거절) · 권한 `review.moderate`(`MODERATOR` 기본) · `review.reply`(전권만) · 운영 기록 `review.hidden/restored/reports_dismissed/replied` · `ReviewNotifier`(`notification` 이 있으면 받은편지함). 운영자 경로는 `skeleton.review.admin.enabled=true` 일 때만(기본 404). 마이그레이션 추가 없음(표는 `V20261030150100__reviews` 에 이미 있다). `ReviewPolicy.canModerate` 의 기본은 true(권한을 주는 자리가 아니라 거절하는 자리). **사진 붙이기는 기본 거절**(`ReviewPolicy.canAttach` 기본 false) - `storage` 가 클래스패스에 있고 정책 빈이 없으면 `StorageKeyOwnership` 으로 좁힌 정책이 자동으로 선다(`ReviewStorageAutoConfiguration`), 직접 정책을 두면 `canAttach` 를 덮어 소유를 확인한다. 작성자가 지운 리뷰는 운영자가 되살려도 다시 공개되지 않는다(숨김 잠금만 풀리고 `DELETED` 유지, 운영 `hidden` 큐에는 `status=DELETED` · 본문 빈 문자열).
- 시험 묶음 `ModuleDocumentationTest` 의 알려진 프론트 패키지에 `@skeleton/reviews` · `@skeleton/search` 추가.

- 견본 앱(`apps/sample`): `review-jdbc` 조립 - 상품 리뷰를 산 사람만 쓴다(`require-purchase`), 비로그인 읽기, 사진 5장, 운영 켬. `ReviewTargets` = 카탈로그 상품 코드 · `PaymentOrderListener` 를 `orders/SampleOrderListener` 하나로 정리해 응원 기록과 리뷰 구매 신호(구독 · 단건 주문의 가격 코드 → 상품, 전액 환불이면 취소)를 부른다 · `ReviewRewards`(`reviews.written` → 업적) · 씨앗 `ReviewsSeed`(`acc_user` 의 `product:basic` 구매 · 배지 「첫 리뷰」 · 1 → 100포인트) · 사진 키 소유 정책. 문서 `docs/sample.md` 「리뷰 · 평점」.
- `platform`: `skeleton.web.rate-limit.path-patterns`(경로 패턴 **목록**, 기본 비어 있음) 추가 - 있으면 `path-pattern` 을 대신하고, 비어 있으면 지금까지처럼 단일 `path-pattern` 그대로다(하위 호환). 목록의 경로는 한 클라이언트(IP)가 한 카운터를 나눠 쓴다. 견본 앱은 배지 프로필 경로와 리뷰 공개 읽기 셋을 함께 건다.

### 검색 연동: 상품 · 견본 노트 (2026-10-30)

- `catalog`: 상품을 만들 때 · 고칠 때(이름 · 설명 · 판매 여부) platform 의 `SearchIndexer` 로 `product` 문서를 밀어 넣는다 - 호출자 쓰기 트랜잭션 안, 제목 = `skeleton.catalog.default-locale` 의 이름(없으면 첫 언어), 본문 = 모든 언어의 이름 · 설명, `scope` = 상품 종류, 문서 id = 상품 코드, 주인 없음, 판매 중지면 `delete`. `SearchSource("product")` 빈(`CatalogSearchSource`)이 판매 중인 상품만 낸다. `catalog` 는 `search` 에 의존하지 않고 `ObjectProvider` 로 부르므로 **검색을 안 붙인 앱은 동작이 그대로다**. `CatalogAdmin` 생성자에 끝 인자 둘(`searchIndexer`, `defaultLocale`)이 기본값과 함께 붙었다.
- 견본 앱(`apps/sample`): `search-jdbc` 조립 - `NoteService` 가 만들기 · 고치기 · 지우기에서 `note` 문서(주인 = 작성자)를 같은 트랜잭션에서 넣고 빼며 `SearchSource("note")` 를 낸다. 검색은 로그인만(공개 읽기는 켜지 않았다), 운영 경로 `skeleton.search.admin.enabled: true`. **이미 쓰던 견본 DB** 는 `POST /api/v1/admin/search/rebuild` 로 `note` · `product` 를 한 번씩 돌려 채운다. 문서 `docs/sample.md` 「검색」, `docs/modules/catalog.md` 「검색 연동」.

### 배지 · 업적 (2026-10-29)

- `badge`: 이미 가진 배지를 보상 지급기로 다시 주면 「받았어요」 알림이 한 번 더 나가던 것을 고쳤다 - `platform` 의 `IssuedReward` 에 `notify`(기본 `true`)를 더했고 `reward` 일꾼이 `false` 면 알림을 건너뛴다. 배지 지급기는 새로 준 때만 `true`.
- `badge`: 운영자 수동 수여가 `AccountFacts` 로 계정 존재를 확인한다 - 없는 계정은 수여하지 않고 응답 `unknownAccountIds` 에 담는다(`AccountFacts` 구현이 없으면 이전처럼 확인 없이 수여).
- `campaign`: 업적 보상의 지급 건 키를 `<이벤트>:<계정>:achv:<기준값>:<보상 순서>` 에서 `...:<보상 해시>`(종류 · params 의 SHA-256 앞 16자)로 바꿨다 - 진행 중인 이벤트의 단계에 보상을 끼우거나 순서를 바꿔도 이미 준 보상을 다시 주지 않는다. 한 단계에 같은 보상이 둘이면 둘 다 한 번씩 지급된다(키 `<해시>#<순번>`, 숫자 표기 `100`/`100.0` 은 같은 보상). 이미 준 보상의 params 를 고치면 새 보상으로 쳐서 다시 나가므로 고쳐야 하면 새 이벤트를 만든다. 키 형식이 바뀌므로 공개 릴리스 전 이벤트는 이미 기록된 업적 지급 건이 있다면 한 번 더 지급될 수 있다.

- `badge` + `badge-jdbc` (새 모듈): 배지 정의(코드 · 이름 · 설명 · 그림 주소 · 숨김 · 순서) · 계정당 한 번의 수여/회수(회수는 사유 필수, 내역은 덧붙이기만) · 내 배지 · 프로필 배지 · 보상 지급기 `badge` · 앱이 부르는 `Badges`(`award` · `revoke` · `holdingsOf`) · 운영자 경로(`skeleton.badge.admin.enabled`, `badge.manage`). `GET /api/v1/badges/accounts/{accountId}` 는 앱이 `skeleton.badge.http.allow-anonymous-read=true` 로 열면 **로그인 없이 읽는다**(모듈 기본은 `false` = 로그인 필요, `board` 의 같은 이름 설정과 같다) - 응답은 `code · name · description · imageUrl` 넷뿐이고 숨긴 배지 · 받지 않은 숨은 배지는 나가지 않는다. 마이그레이션 `V20261029100000__badges`. `reward` · `coupon` · `point` · `campaign` 에 의존하지 않는다. 문서 `docs/modules/badge.md`.
- `campaign` + `campaign-jdbc`: 이벤트 종류 `achievement`(앱이 `CampaignSignals.report(accountId, metric, value)` 로 현재 값을 보고하면 값 이하의 모든 단계 보상을 기록, 같은 단계는 한 번) · 수치 표 `campaign_progress`(마이그레이션 `V20261029110000__campaign_progress`, 쓰기는 `max(기존, 새 값)`). 기존 이벤트 종류 · 응답 모양은 그대로.
- `apps/sample`: `badge-jdbc` 조립(프로필 배지 비로그인 읽기를 켜고 그 경로에만 속도 제한) · 씨앗(`BadgesSeed`) · `NoteService.create` 가 노트 개수를 보고. `apps/workbench` 에 `badge-jdbc` 추가. 문서 `docs/sample.md` 「배지 · 업적」.

### 쿠폰 발급 내역의 계정 이름 (2026-10-29)

- `platform` + `account` + `coupon`: 계약 `common/account` `AccountLabels`(계정 id → 이메일, 없으면 아이디) - `account` 가 기본 빈으로 낸다. `GET /api/v1/admin/coupon-definitions/{id}/coupons` 의 각 줄에 `accountLabel`(더하기만, 이름을 낼 수 없으면 null). 빈이 없는 조립은 그대로 동작한다.

### Paddle 구독의 플랜 올리기 (2026-10-29)

- `payment`: 결제사 능력 `PaymentHostedPlanChangeGateway`(미리보기 · 적용) - 결제사가 갱신하는 구독의 **올리기**(등급↑ · 월 → 연)가 열린다. 결제사가 금액을 계산하고(구매자 통화) 결제까지 끝낸 뒤 플랜이 바뀐다(202 · 예약 없음). 내리기(예약으로 판정되는 변경)는 `409 PLAN_CHANGE_DOWNGRADE_UNSUPPORTED`. 변경 결제 웹훅은 `SUBSCRIPTION_CHANGE` 주문 한 줄이고 구독 금액을 덮지 않으며, 크레딧으로 낸 몫은 주문의 `discount_amount` 로 남는다(주문 금액 = 실제로 낸 돈). `subscription.updated` 의 품목이 플랜 코드를 맞춘다(`PaymentPushGateway.itemRefOf`). 토스 경로는 그대로.
- `payment-paddle`: `PATCH /subscriptions/{id}`(미리보기 `…/preview`) `prorated_immediately`, 최소 금액 미만은 `do_not_bill` 로 한 번 더. API 키에 `subscription.write` 권한이 필요하다.

### 갈아타기 넓히기 (2026-10-29)

- `payment` + `payment-jdbc`: 갈아타기 판정 한 곳 `PlanChangeRules.classify` — 같은 주기의 윗등급(바로, 기존 과금 방식) · **더 긴 주기로(월 → 연)**(바로, 새 가격 − 이번 기간에 실제로 낸 돈의 남은 몫, 오늘부터 새 주기, 설정의 과금 방식과 상관없다) · **등급 내리기 · 주기 줄이기(등급↑ + 주기↓ 포함)는 다음 갱신으로 예약**(결제 없음). 새 V 파일 `payment_subscriptions_plan_schedule`(`pending_period` · `scheduled_plan_code` · `scheduled_amount` · `scheduled_period`). 갱신 작업이 예약을 과금 주문을 넣는 같은 트랜잭션에서 적용한다(예약한 때의 금액, 실패한 갱신의 재시도도 새 금액, 주기가 바뀌면 기준 시각 = 옛 기간 끝). 예약 중 올리기 · 해지 예약은 예약을 지운다.
- `payment` HTTP(더하기만): `GET …/change-preview` 에 `timing`(`NOW` · `NEXT_RENEWAL`) · `effectiveAt`, 예약이면 `POST …/change` 가 결제 없이 200 + 구독의 `scheduledChange`, `DELETE /subscriptions/{id}/scheduled-change`, 구독 응답에 `scheduledChange`. **동작 변경**: 전에는 거절(`409 PLAN_CHANGE_NOT_ALLOWED`)이던 아래 등급 · 다른 주기 플랜이 이제 받아들여진다(같은 플랜 · 다른 통화 · 등급도 주기도 같은 플랜은 그대로 거절).
- `payment`: 더 긴 주기로 갈 때 공제액을 변경 주문에 박는다(공제가 새 가격을 덮으면 결제사 없이 끝나는 0원 변경 주문) - 중도 해지가 새 가격 전체를 이번 기간의 돈으로 세어 환불이 변경 결제분 + 옛 월 주문의 부분 환불로 나가고, 그 변경 주문의 전액 환불은 구독을 끝낸다. 미리보기에 `credit`. 갱신은 변경 결제가 오가는 중이면 예약을 적용하지 않는다.
- `payment`: 중도 해지의 「이번 기간에 낸 돈」을 `CurrentPeriodPayments` 로 꺼내 해지와 주기를 늘리는 갈아타기가 같이 쓴다.

### 상품 · 가격 카탈로그 (2026-10-29)

- 새 모듈 `catalog` + `catalog-jdbc`: 운영자가 화면에서 상품 · 가격(월 · 연 · 단건 · 행사가 · 통화별)을 만들고 결제가 그 표를 읽는다. **가격은 만든 뒤 고치지 않는다**(새 줄 + 판매 중지, 고칠 수 있는 것은 행사 끝 시각과 결제사 링크뿐). 열쇠(상품, 주기, 통화)마다 「지금 살 수 있는 가격」이 하나(행사 우선, 끝은 열린 구간), 상시는 하나 · 행사는 겹치지 않게(상품 줄 잠금). 결제 계약 구현 `SubscriptionPlans` · `PaymentCatalog`(`CatalogPaymentCatalog` 공개 클래스) · `ProviderPriceRefs`는 앱이 같은 타입의 빈을 두면 앱 것이 이긴다. 공개 읽기 `GET /api/v1/catalog/products`(`skeleton.catalog.http.enabled`, 기본 꺼짐 · 개인 캐시 60초 + `Vary: CF-IPCountry`) · 운영 `/api/v1/admin/catalog/**`(`skeleton.catalog.admin.enabled`, 기본 꺼짐, 권한 `catalog.manage` 는 기본 역할 없음). 새 V 파일 `catalog`(네 표), 오류 `CATALOG.CODE_TAKEN` · `LEVEL_TAKEN` · `PRICE_OVERLAP` · `PRICE_INVALID` · `NOT_FOUND`.
- `payment`: `SubscriptionPlan.names`(언어 태그 → 이름, 기본 빈 맵) - 카탈로그가 상품의 모든 언어 이름을 싣고, 플랜 목록 · 내 구독 · 즉시 해지 · 변경 미리보기 응답의 플랜 이름이 요청 언어(`Accept-Language`)를 따른다(태그는 BCP-47 꼴로 맞춰 비교, 없으면 기본 이름 - 코드 플랜은 그대로). 갱신 알림 같은 서버가 만드는 이름은 기본 언어 그대로. 구독 응답에 `productCode` · `level` 이 더해진다.
- `payment` + `payment-jdbc`: 구독을 시작할 때 「같은 등급 월 정가」를 줄에 박는다(새 V 파일 `payment_subscriptions_regular_monthly`, 월보다 긴 주기만) - 해지 환불이 나중의 가격표 변경(월 가격 중지 · 교체)에 흔들리지 않는다. 옛 줄 · 코드 플랜 · 플랜을 올리면 새 플랜 값으로 다시 박는다.
- `payment`: `SubscriptionPlan` 에 `productCode`(기본 = 코드) · `purchasable`(기본 true) · `regularAmount`(정가, 기본 없음) — 기본값이 있어 코드 플랜 앱은 그대로. 지금 살 수 없는 플랜으로 시작 · 갈아타기는 `422 ITEM_NOT_PURCHASABLE`(기존 구독자의 갱신 · 이름 · 해지는 그대로). 연간 해지의 쓴 몫은 같은 등급 월 플랜의 정가로 센다. `PurchaseQuote.productCode`, 새 계약 `ProviderPriceRefs`(기본 `NONE`).
- `payment`: 이 요청의 통화 — `routing.provider-currencies`(결제사 → 통화, 키의 대소문자는 가리지 않고 결제사가 받는 통화 목록에 없는 통화를 적으면 기동 실패) · `routing.default-currency`, `PaymentCountryRouting.currencyOf`. `GET /config` 에 `currency`, `GET /subscriptions/plans` 는 그 통화의 플랜만(그 통화 플랜이 없거나 통화를 모르면 상품마다 사전순 첫 통화 - 공개 카탈로그와 같은 규칙) + 각 줄 `productCode` · `regularAmount`. **동작 변경**: 나라가 정한 결제사도 받는 통화를 적어 둔 결제사라면 가격 통화를 받아야 한다(아니면 `400 ROUTING_FAILED`) - 이전에는 구매자가 고른 결제사만 검사했다. 받는 통화를 적지 않은 결제사(Paddle)는 그대로.
- `payment-paddle`: 가격 id 는 `ProviderPriceRefs`(카탈로그 링크) → 설정 `prices` 지도 순, 둘 다 없으면 `503 UNAVAILABLE` - 주문 · 구독 줄을 넣기 전에 먼저 물어 거절해, 거래를 만들 수 없는 PENDING 줄이 남지 않는다. `pricePreview().prices` 는 둘을 합친다. 결제사가 확정한 금액은 그대로 기록하고, 같은 통화인데 세전 금액이 우리 가격과 다르면 `WARN payment.price-drift`(단건 · 구독 첫 결제, 지급은 그대로).
- `platform` + `coupon`: `DiscountTarget.productCode`(마지막 칸, 기본 없음) — 쿠폰 범위 `itemRefs` · `planCodes` 가 가격 코드 또는 상품 코드에 맞는다.
- 견본 앱: 코드 플랜 빈(`samplePlans`)을 빼고 `catalog-jdbc` 를 붙였다. 씨앗(`CatalogSeed`, 모든 프로필, 없는 코드만): basic · standard · pro 의 KRW 월 `basic` … · 연 `basic-yearly` … 과 USD `basic-usd` · `basic-yearly-usd` …, `PaymentCatalog` 는 `SampleCatalog` 가 `itemType` 으로 응원하기와 표를 잇는다. **환경변수 변경**: Paddle 가격 id 지도 키가 USD 가격 코드로 옮겼다(`PADDLE_PRICE_BASIC` → `basic-usd` …) + 연 가격용 `PADDLE_PRICE_{BASIC,STANDARD,PRO}_YEARLY` 셋 추가 - 운영 화면의 링크가 있으면 그쪽이 이긴다. **과도기**: 배포 전에 시작해 첫 결제 전인 Paddle 구독(코드 `basic` 등)은 첫 결제 웹훅의 품목 대조가 새 지도와 맞지 않아 「확인 필요」로 간다 - 배포 전에 마치거나 옛 키를 지도에 임시로 같이 둔다. `skeleton.sample.subscription.yearly-period`(기본 `P1Y`, 로컬 `PT36M`). 이름은 `skeleton.catalog.default-locale: ko`.

### 알림센터 보강 (2026-10-28)

- `notification`: `NotificationEvent` 에 `link`(앱 안 경로 — `/` 로 시작, `//` · 역슬래시 · 제어 문자 · 1000자 초과 거절)와 `collapseKey`(같은 열쇠 안 읽은 알림 묶기). 받은편지함 줄에 `collapsedCount`, `GET /api/v1/notifications/unread-count`(`{ value: { count } }`), 줄 응답의 `link` · `collapsedCount`. 둘 다 기본 null 이라 발행 코드는 그대로 돈다.
- `notification`: 보관 정리 `NotificationInboxRetention`(`skeleton.notification.retention`, 기본 꺼짐 · 켜면 `max-age` 90일 · `interval` 1시간 — `skeletonTaskScheduler` 가 있어야 돈다, 프로젝트 모드는 프로젝트마다).
- `notification`: 구독자 전달(SSE · WebSocket · Slack)이 트랜잭션 안의 발행이면 **커밋 뒤**로 미뤄진다(롤백된 알림이 새지 않는다 · 그때 `deliveredSubscribers` 는 0). 저장은 호출자 트랜잭션 안 그대로. 다른 `afterCommit` 안에서 발행해도 `afterCompletion` 에서 전달된다.
- `notification-jdbc`: 새 V 파일 `notification_inbox_link_collapse`(칼럼 `link` · `collapse_key` · `unread_collapse_key` · `collapsed_count`, 유니크 `(recipient_id, unread_collapse_key)`, 색인 `event_created_at` · `topic`). 같은 열쇠 동시 발행도 한 줄에 수 2 로 끝난다(PostgreSQL · MySQL 시험으로 확인). 줄의 처음 · 마지막으로 접힌 이벤트 id 의 재발행은 수도 줄도 바꾸지 않는다(`last_event_id`); 같은 이벤트의 동시 저장이 겹쳐 반영을 못 찾으면 경고만 남기고 건너뛴다(업무 트랜잭션을 깨지 않는다). 큰 표의 색인 만들기는 오래 걸릴 수 있어 한가한 시간에 배포한다.
- `persistence-jdbc` · `db-postgresql` · `db-mysql`: `SqlDialect.insertIgnore` 가 충돌 칼럼 목록을 비우면 「어느 유니크 충돌이든 무시」로 받는다. **Breaking**: `SqlDialect` 를 직접 구현한 방언은 빈 목록을 받아야 한다(PostgreSQL 은 대상 없는 `on conflict do nothing`).
- `notification` + `notification-jdbc`: 종류별 수신 끄기 - `GET /api/v1/notifications/preferences` · `PUT …/preferences/{type}`(`{ muted }`), 끌 수 있는 종류는 `skeleton.notification.preferences.types`(기본 빈 목록 = 끌 수 있는 것 없음). 브로커가 끈 사람을 받는 사람에서 빼고, 받는 사람을 모두 끈 알림은 저장도 전달도 하지 않는다(전체 공지로 새지 않는다). 저장소 계약 `NotificationMuteRepository`(기본 인메모리), 새 V 파일 `notification_mutes`, 계정 지우기가 그 줄도 지운다.
- `notification-sse`: 선택 심장박동 `skeleton.notification.sse.heartbeat`(기본 비움 = 꺼짐) - 켜면 열린 연결마다 SSE 주석(`:`)을 보내 유휴 끊김을 막는다. 보내기에 실패한 연결만 닫히고 `stop` 이 스레드도 멈춘다.
- `reward`: 받았어요 알림이 `label.link` 를 `NotificationEvent.link` 칸에도 싣는다(앱 안 경로일 때만 - 아니면 payload 에만 남는다). 견본 앱(`apps/sample`): 노트 알림에 `link = /notes/{id}`(삭제 제외)·수정 알림 `collapseKey`, 보관 정리 90일 · 끌 수 있는 종류 넷 · SSE 심장박동 15초를 켠다.
- **Breaking**: `NotificationInboxRepository` 를 직접 구현한 앱은 `deleteOlderThan` · `deleteByTopic` · `deleteByRecipientAndTopic` 을 구현해야 한다(`countUnread` 는 기본 구현이 있다). `NotificationEvent` · `NotificationInboxRecord` 를 위치 인자로 만들던 코드는 뒤에 칸이 붙었을 뿐이라 그대로다.

### 이벤트 · 보상(쿠폰 · 포인트) · 결제 할인 · 0원 · 결제 면제 · 역할 위계 (2026-10-28)

- 새 모듈 여덟 — **허리는 `platform` 의 계약 타입**(`common/reward` `RewardIssuer`, `common/discount` `DiscountSource` · `DiscountMath`, `common/account` `AccountFacts`)이라 서로 `compileOnly` 로 걸지 않고 각자 단독으로 돈다:
  - `campaign` + `campaign-jdbc`: 이벤트 틀(기간 · 켜고 끄기 · 보상 목록) + 출석(매일 · 누적/연속 달성 · 서버 시간대의 날짜) + 친구초대(양쪽 보상, 초대자 보상 시점 `CLAIM`/`SIGNAL` — `Referrals.qualify`). 조건을 판정해 **지급 건을 기록하는 데서 트랜잭션이 끝난다**. 운영 `/api/v1/admin/campaigns`(`campaign.manage`).
  - `reward` + `reward-jdbc`: 지급 건 장부 + 일꾼(`job-queue-jdbc` 위, 지급기 호출 · 재시도 · 멱등 · DEAD → `FAILED` → 「다시 지급」) + 받았어요 알림(`notification` 이 있으면). 운영 `/api/v1/admin/reward-grants`(`reward.operate`).
  - `coupon` + `coupon-jdbc`: 마케팅이 행 하나로 만드는 조합형 정의(혜택 단계 목록 `[{FREE|PERCENT|FIXED, value, maxDiscount?, periods}]`), 쿠폰함, 공용 코드, 보상 지급기 `coupon`, 결제 할인 수단 `coupon`(예약 · 확정 · 해제 · 복원 — 조건부 갱신). 운영 `/api/v1/admin/coupon-definitions` · `/coupons`(`coupon.manage`).
  - `point` + `point-jdbc`: 적립 · 차감(먼저 소멸할 것부터) · 소멸 작업 · 지급기 `point`. 포인트 사용은 서버 API `PointWallet.spend` 뿐(HTTP 없음). 운영 `/api/v1/admin/points`(`point.manage`).
- `payment` + `payment-jdbc`: 단건 주문에 `discounts`(쿠폰) — 견적 `POST /api/v1/payments/quote`, 주문의 `originalAmount` · `discountAmount` · `discounts[]` · `settlement`. 최종가 0 은 결제사 없이 `provider = "free"`, `payment.exempt` 권한이 있는 계정의 주문은 `provider = "exempt"`(매출 · 건수 · 퍼널 · 환불 · 「첫 결제」 판정에서 빠진다). 새 오류 `PAYMENT.DISCOUNT_*` · `PAYMENT.NOTHING_TO_REFUND`, 새 권한 `payment.exempt`. 할인 수단 빈이 없으면 `discounts` 는 `DISCOUNT_NOT_APPLICABLE` — **이 모듈들을 안 붙인 앱의 결제 · 권한 동작은 그대로다**. 마이그레이션: `payment_orders` 두 칸 + `payment_order_discounts`(새 V 파일).
- `authz` + `authz-jdbc` + `platform`: 역할 위계(`includes`) — `RolePermissionSource.permissionsOf` 가 물려받은 것까지 펼친 값이라 모든 판정이 고치지 않고 따른다. 순환 · 모르는 포함 · 포함된 역할 삭제 · 에스컬레이션 거절(`AUTHZ.ROLE_CYCLE` 외). 새 V 파일.
- 견본 앱(`apps/sample`): 위 네 쌍을 조립하고 운영 경로를 켠다(`application.yml`), 로컬 프로필 씨앗 `RewardsSeed`(쿠폰 정의 셋 · 공용 코드 `WELCOME` · 출석 이벤트 · 친구초대 이벤트), `CheerOrderListener.onPaid` 끝의 `referrals.qualify`(돈이 오간 첫 결제만). 시험 `RewardsFlowIntegrationTest`. 조합 시험 `12-coupon` · `13-point` · `14-campaign`(`scripts/test-new-project.sh --full`).
- 프런트 짝: react-skeleton 의 `@skeleton/rewards`(`/admin` 서브경로 포함) · `@skeleton/payment` 의 할인 표시 · `@skeleton/auth` 의 역할 위계 화면.
- **Breaking 없음**: 모든 변경은 새 모듈이거나 기존 응답에 칸을 더하는 것이다. 결제 응답의 새 칸은 선택으로 읽는 클라이언트에 안전하다.
- 쿠폰 운영 보강(`coupon` + `coupon-jdbc`): 정의에 발행 기간 `issueStartsAt`/`issueEndsAt`(밖이면 운영자 발급 · 코드 등록 · 보상 지급 409 `COUPON.ISSUE_CLOSED`)과 사용 시작 `validFrom`(그 전에는 결제 할인 견적 · 예약 `UNAVAILABLE`, 쿠폰 응답에 `usableFrom`), 운영 `GET …/coupon-definitions/{id}/stats`(상태별 수 + 통화별 할인 합계 - 금액은 결제 장부에만 있어 `platform` 의 읽기 전용 조회 포트 `DiscountTotals` 로 묻는다 - `payment-jdbc` 가 낸다, 없으면 빈 목록) · `GET …/coupon-definitions/{id}/coupons`(발급 내역 커서 목록), 대시보드 기여(쿠폰 사용 수 · 많이 쓰인 쿠폰 순위, `skeleton.coupon.dashboard.enabled` 기본 꺼짐, 견본 앱이 켠다). 새 V 파일(`coupon_definitions` 세 칸 + 인덱스 둘, 두 방언). 탈퇴 계정의 쿠폰은 지우지 않고 `account_id` 만 비식별값으로 바꾼다(현황 · 합계 · 대시보드가 줄지 않는다). 구독 쿠폰의 할인 합계는 갱신 주문의 할인액까지 센다.
- 구독 쿠폰: `POST /api/v1/payments/subscriptions` 의 `discounts`(단계 복사, 첫 결제에서 쥔다 · n달 무료 · 매 갱신 할인 회차). 구독 응답의 `discount`.

### 흔들리는 시험 정리 (2026-10-28)

- ReDoS 시험: 입력을 2배·4배로 늘려 벽시계 **비율**을 재던 방식(부하에서 거짓 실패)을 없애고, `platform` 의 test fixture `RegexBlowupGuard`(입력 1,000,000자가 30초 안에 끝나는지만 본다)로 바꿨다. `platform` 에 `java-test-fixtures` 플러그인이 붙었고, `LogMaskerTest` · payment `WebhookLogMaskingTest` 가 쓴다.
- `persistence-jooq` 시험이 코드 생성 방언(`-Pskeleton.jooq.dialect`)의 DB 에 읽고 쓴다(MySQL 이면 MySQL 컨테이너). 이전에는 늘 PostgreSQL 에 붙어 mysql 방언에서 실패했다.
- `nightly.yml` 에 `jooq-mysql` 잡 추가: `:modules:persistence-jooq:test -Pskeleton.jooq.dialect=mysql`.

### 대시보드 「활성 이용자」를 정확하게 — 계정별 일별 활동 기록 (2026-10-27)

- `auth-session` + `auth-session-jdbc`: 하루에 한 줄 `(account_id, day)` 인 표 `auth_account_activity`(새 V 파일 두 방언, `migrations.lock`). 로그인 · 토큰 새로고침 때 남기고(같은 계정이 같은 날 이미 기록됐으면 저장소를 부르지 않는다), **쓰기가 실패해도 로그인은 막지 않는다**. 계정 삭제 때 같이 지우고, 주기 청소(`SessionPurge`)가 보존 기간 `skeleton.auth-session.activity.retention`(기본 400일) 밖을 지운다. 날짜를 세는 시간대 `skeleton.auth-session.activity.zone`(프로젝트별 가능, `ProjectConfigKeys.SUPPORTED` 에 `auth-session.activity.zone`). 새 포트 `AccountActivityStore`(기본은 아무것도 안 함).
- 대시보드 활성 이용자 타일 · 「돌아옴」 단계가 이 표를 읽는다 — 이제 정확하고 `comparable = true`(직전 기간과 비교). 시간별 그래프는 날 단위 기록이라 그날의 합계 한 점이다. 세션 마지막 사용 시각 인덱스(`idx_auth_sessions_last_used`)는 더는 쓰지 않는다 — 마이그레이션은 서로 기대지 않아 자동으로 지우지 않으니 쓰기 비용이 걸리면 앱이 자기 V 파일로 지운다.
- **업그레이드**: 활동 기록은 이 마이그레이션을 적용한 날부터 쌓이므로 직전 기간이 비어 있으면 활성 이용자의 증감이 크게 보인다(`docs/modules/auth-session-jdbc.md` 에 세션 기반 근사 백필 SQL 을 적었다). **`schema.sql` 로 스키마를 관리하는 앱(Mode B)은 새 표 `auth_account_activity` 를 복사해 넣어야 한다** — 없으면 기록이 실패하고(로그인은 된다) 활성 이용자 타일은 오류가 된다.
- 개인정보: 계정별 「이용한 날짜」가 새로 저장된다(계정 id 뿐). 처리방침의 보유 항목에 적는다 — `docs/modules/auth-session-jdbc.md`.

### 관리자 대시보드 — 방문 · 흐름 · 장사 · 앱 통계 한 화면 (2026-10-27)

- 새 모듈 넷: `dashboard`(조립기 + 관리 API `/api/v1/admin/dashboard` · `/rankings/{key}` · `/layout`, 기본 꺼짐 `skeleton.dashboard.admin.enabled`, 권한 `dashboard.read`), `dashboard-jdbc`(일별 집계 표 `dashboard_daily` · 계정별 화면 설정 `dashboard_layouts` + 새벽 적재 작업, 계정 삭제 때 설정 삭제), `dashboard-cloudflare`(Cloudflare Web Analytics: 방문 · 페이지뷰 · 유입 · 경로 · 국가 · 기기), `dashboard-ga`(GA4: 채널 · 캠페인 · 첫 페이지 · 페이지 이동 · 새/재방문 + 현재 방문자 `GET …/realtime`). 키가 없으면 기동하고 그 카드만 `NOT_CONNECTED`. 화면 요청은 외부 API 를 직접 부르지 않는다(어제까지는 일별 표, 오늘은 서버 캐시 — 프로젝트마다 한 번).
- 기여 계약은 `platform` 의 `common/dashboard`(타입만): `DashboardMetric` · `DashboardRanking` · `DashboardCohortSource` · `DashboardFunnelStep` · `DashboardFunnel` · `DashboardBuckets`. 기여 셋: `account-jdbc`(신규 가입 · 퍼널 묶음), `auth-session-jdbc`(활성 이용자 · 「돌아옴」 단계 — 아래 일별 활동 기록으로 정확하게), `payment-jdbc`(순매출 = 기간 안 결제 − 기간 안 성공 환불, **통화별로 따로**, 지금 끼운 결제사 키의 모드와 같은 모드의 주문만 · 결제 건수 · 「결제」 단계). 기여 모듈은 `dashboard` 를 컴파일에 끌어오지 않는다(클래스 이름 조건) — 안 붙인 앱은 아무것도 달라지지 않는다. 카드 더하는 법: `docs/modules/dashboard.md`.
- **인덱스 마이그레이션 셋(예외)**: `accounts(created_at)` · `auth_sessions(last_used_at)`(활동 기록으로 바꾸면서 **더는 읽지 않는다** — 인덱스는 남는다) · `payment_orders(paid_at)` + `payment_refunds(completed_at)` — `dashboard` 를 안 붙인 앱에도 들어간다(범위 질의가 표 전체를 훑지 않게). 두 방언 새 V 파일, `migrations.lock` 갱신.
- 프로젝트 모드(`skeleton.projects`): 대시보드 시간대 · 통화(`dashboard.{zone, currency}`)와 Cloudflare(`account-id` · `site-tag` · `api-token`) · GA(`property-id` · `credentials`)는 프로젝트마다. Cloudflare · GA 키는 **공통 값을 물려받지 않는다**(프로젝트 `config` 에 직접 적지 않으면 그 프로젝트의 카드만 연결 안 됨). `ProjectConfigKeys.SUPPORTED` 에 `dashboard.zone` · `dashboard.currency` · `dashboard-cloudflare.` · `dashboard-ga.`.
- 견본 앱(`apps/sample`): `dashboard` 계열 조립 + 앱 통계 카드 예시(게시판별 글 수 · 반응 종류별 수). 조합 시험 `11-dashboard`, `--quick` 단정 둘, `deploy/app.yaml` 비밀(`SKELETON_DASHBOARD_CLOUDFLARE_API_TOKEN` · `SKELETON_DASHBOARD_GA_CREDENTIALS`), 레시피 SaaS 예에 `dashboard,dashboard-jdbc`.
- 프런트 짝: react-skeleton 의 `@skeleton/dashboard`(HTTP 계약 `docs/dashboard-http-contract.md`) · `@skeleton/marketing` 의 분석 스크립트 켜기.
- **확인 못 한 것**: Cloudflare GraphQL 필드 · 무료 계정의 데이터셋, GA 차원 · 지표 이름(`keyEvents:<이벤트>` 등)은 추측이다 — 실제 토큰 · 속성으로 재서 맞춘다.

### CI 줄이기 · 테스트 덜어내기 (2026-10-26)

- `ci.yml`: push · PR 은 `./gradlew build -x newProjectChecks -x mysqlTest` 로 빠른 검사만(PR 은 새로 올라오면 이전 실행을 멈춘다). MySQL 묶음과 새 프로젝트 빠른 검사(`new-project.yml` 이 `--quick` 을 따로 돈다)는 새 `nightly.yml`(하루 한 번 + 수동)이 전체 `./gradlew build` 와 `test-new-project.sh --full` 로 돈다. `new-project.yml` 은 `--quick` 만, 레시피 `content-ssr`(옵션 없음)의 빌드는 `1-defaults` 와 같아 건너뛴다. `deploy-contract.yml` 은 테스트 소스만 바뀌면 건너뛴다.
- **찍은 프로젝트**: `new-project.sh` 가 `nightly.yml` 을 지우고 `ci.yml` 의 build 를 `./gradlew build` 로 되돌려 쓴다(찍은 프로젝트에는 `newProjectChecks` 가 없어 `-x` 가 실패한다). 이미 찍은 프로젝트는 영향 없음; 스켈레톤의 ci.yml 을 손으로 가져갈 때는 `-x …` 를 빼고 가져간다.
- 테스트: `GateRequestsTest` 신설(두 게이트 인터셉터가 공유하는 요청 규칙 5건을 한 벌로 — 인터셉터 테스트의 같은 단정 10개 삭제), `WorkbenchApplicationTests.contextLoads` · `apps/sample` 의 `ClientIpPlatformEnvTest` 복사본 삭제, `JdbcQueryCountDbTest` 는 `src/postgresTest`(Postgres 한 벌).

### 역할 변경의 동시성 — 메모리 저장소 (2026-10-27)

- `authz`: `RoleService` 가 역할 만들기 · 고치기 · 지우기를 프로세스 안에서 한 줄로 세운다. 행 잠금이 없는 저장소(`AuthzRoleStore` 를 메모리로 구현한 앱)에서도 두 운영자가 동시에 서로의 `authz.roles` 를 주는 역할을 지워 아무도 못 남기는 일이 없다. DB 저장소는 그대로(`for update`). `payment` 설명의 옛 문구(토큰의 ADMIN 역할)를 권한 이름으로 고쳤다.

### 403 거절 로그 (2026-10-26)

- 권한 때문에 거절된 요청(403)은 WARN 한 줄 `Forbidden: <메서드> <경로> principal=<Authentication.name | anonymous> code=<에러 코드> message=<메시지>` 로 남는다. 쿼리 문자열·토큰·이메일은 없고(기본 auth 에서 `Authentication.name` 은 계정 id — 체인을 바꾸는 앱은 name 이 계정 id 를 돌려주게 할 것), 경로는 요청 로그와 같은 마스킹을 거치고, traceId 는 MDC 로 붙는다. `ApplicationException` 403 은 기존 `Application exception:` 줄을 대신하고, 보안 체인 accessDeniedHandler 403 도 같은 줄이다(break-glass 거절은 자기 WARN 줄을 쓴다). DB 기록은 없다.

### 운영자 권한 — 공용 판정 · 역할 → 권한 · 옛 역할 키 4개 삭제 (2026-10-24)

- **Breaking — 옛 역할 키 네 개를 지웠다. 값이 하나라도 있으면 기동이 실패하고 메시지가 새 자리를 알려 준다.**

  | 옛 키 | 새 자리 |
  |---|---|
  | `skeleton.account.admin.role` | `skeleton.authz.super-role` |
  | `skeleton.payment.admin.role` | `skeleton.authz.roles.<역할>: [payment.read, payment.refund, payment.operate]` |
  | `skeleton.legal.admin-role` | `skeleton.authz.roles.<역할>: [legal.read]` |
  | `skeleton.board.moderator-role` | `skeleton.authz.roles.<역할>: [board.moderate, board.manage]` |

- `platform`: 운영자 판정 계약(`common/authz`) — `OperatorAccess`(`permissionsOf` · `has` · `require`: 익명 401, 권한 없음 403 `COMMON.FORBIDDEN`(기존 코드 그대로)), `OperatorRef`, `PermissionDeclaration`(모듈이 자기 권한 선언), `RolePermissionSource`(기본 yml `skeleton.authz.roles`), `RoleHolders`, `OperatorAuditLog`(기본 아무것도 하지 않음 — 공용 운영 기록 표는 만들지 않았다). 새 설정 `skeleton.authz.roles` · `super-role`(기본 `ADMIN`) · `cache-ttl`(기본 30s). 기본 판정 `TokenOperatorAccess` 는 토큰 역할을 매핑에 통과시킨다.
- `auth`: `GET /api/v1/auth/me` 와 로그인 · 소셜 · 매직링크 · 토큰 갱신 응답의 `principal` 에 `permissions: string[]` 추가(늘 있다, 사전순, 전권이면 `["*"]`) — 기존 필드는 그대로. react-skeleton 의 `RequirePermission` · 메뉴 숨김이 이것을 읽는다.
- `payment` · `board` · `legal`: 운영 판정을 `OperatorAccess` 로 옮기고 권한을 선언했다 — 결제 `payment.read`(조회) · `payment.refund`(직접 환불 · 승인 · 거절) · `payment.operate`(맞추기 · 닫기 · 웹훅 다시 처리, 핸들러마다 `@OperatorPermission` 하나 — 인터셉터와 컨트롤러가 같은 표로 두 번 확인하고 표에 없는 핸들러는 403), 게시판 `board.moderate` · `board.manage`(기본 매핑은 `MODERATOR`), 약관 `legal.read`. **컴파일이 깨지는 변경**: `PaymentAdminController` 생성자에 `PaymentCallers` 가 늘었고(상속한 앱), `PaymentCallers.operator(authentication)` → `operator(authentication, handler)`, `RolePaymentOperatorPolicy` 는 `OperatorAccessPaymentOperatorPolicy` 로 바뀌었으며(옛 `PaymentOperatorPolicy` 람다는 `permits` 기본 구현으로 그대로 통한다), `BoardCaller` 에 `manager`, `BoardCallers` · `LegalCallers` 는 `OperatorAccess` 를 받는다. 샘플의 `CheerPaymentConfiguration` 은 지웠다(`account` 판정이 대신한다).
- `account` · `author-profile`: 계정 모듈이 있으면 운영 판정은 매 요청 저장된 계정의 상태 · 역할로 한다(`AccountOperatorAccess` — 토큰 역할은 보지 않는다, 회수 · 정지가 다음 요청부터 먹는다). 관리 API 는 `account.read`(검색 · 상세 · 차단 목록) · `account.manage`(정지 · 해제 · 복구 · 지우기 · 차단 해제) · `account.roles`(역할 부여 · 회수)로 나뉜다. 새 `GET /api/v1/admin/accounts/assignable-roles`(줄 수 있는 역할과 권한, `authz` 모듈 없이도 있다). 정의 안 된 역할 부여는 400 `ACCOUNT.ROLE_UNKNOWN`, 자기 권한 밖의 역할을 주거나 회수하거나 그런 계정을 정지 · 해제 · 복구 · 지우면 403 `ACCOUNT.ROLE_ESCALATION`. 작성자 연결 조회는 `author-profile.read`. **컴파일이 깨지는 변경**: `AccountCallers.requireAdmin` → `requirePermission(auth, key)`, `AdminService` 의 부여 · 회수 · 정지 · 해제 · 복구와 `AccountPurgeService.eraseSuspended` 가 마지막 인자로 호출자 권한을 받는다.
- 새 `authz` + `authz-jdbc`: 운영자 역할 관리 API(`/api/v1/admin/roles` · `/permissions`, `skeleton.authz.admin.enabled` 기본 꺼짐)와 역할 → 권한 표(`authz_roles` · `authz_role_permissions`, 두 방언 새 V 파일). 첫 기동에 yml 매핑을 한 번만 표로 옮긴다. 전권 역할 고정 · 권한 상승 막기 403 · 자기 잠금 막기 · 쓰는 계정이 있는 역할 삭제 막기, 변경은 `OperatorAuditLog.record` 로 알린다. 계약: `docs/authz-http-contract.md`.
  - 역할 고치기 · 지우기는 역할 줄을 잠그고(`for update`) 읽는다 — 자기에게 없는 권한을 넣거나 **빼거나**, 그런 권한을 가진 역할을 **지우는** 것도 403 `AUTHZ.ESCALATION`. 자기 잠금은 저장된 역할로 판정한다(`OperatorAccess.rolesOf` — 기본 메서드, 기본 = 토큰 역할).
  - **역할을 지우면 모든 계정(정지 · 대기 · 삭제 유예 포함)의 그 역할 배정도 같은 트랜잭션에서 거둔다**(계정마다 `ROLE_REVOKED`, by = 지운 운영자). 쓰는 활성 계정이 있으면 지우기는 409 그대로. **컴파일이 깨지는 변경**: `AccountRepository.revokeRoleFromAll` 이 새 추상 메서드다(저장소를 직접 구현한 앱). `RoleHolders.revokeFromAll` 은 기본 메서드.
  - `skeleton.authz.super-role` 이름을 첫 기동 뒤에 바꾸면(표의 보호 역할 이름과 다르면) 기동이 멈추고 되돌리는 법을 안내한다.
  - 역할 API 요청은 Bean Validation(`@Valid`) — 응답 모양(400 `COMMON.VALIDATION_FAILED`)은 같다.
- **행동 변화**: `ADMIN`(전권)이 게시판 숨기기 · 고정 · 게시판 만들기도 한다(전에는 `MODERATOR` 만).

### 닫힌 환불의 결제사 증거 전이 · 카카오 구독 창 재사용 (2026-10-24)

- `payment`: 우리가 `FAILED` 로 닫은 환불 줄에 같은 번호 · 같은 금액의 환불을 결제사가 이뤄졌다고 알려 오면(웹훅 승인 · 맞추기 · 늦은 응답) 줄이 `SUCCEEDED` 가 되어 주문에 한 번 반영된다(`FAILED→SUCCEEDED` 증거 전이, 이력 `LATE_RESULT_APPLIED`). **배포 뒤 첫 맞추기에서 번호 있는 `FAILED` 줄 중 결제사가 이뤄졌다고 하는 것이 자동으로 되살아나 주문의 환불 금액 · 상태가 바뀔 수 있다.**
- `payment-kakaopay` · `payment-jdbc`: 구독 시작을 같은 키로 다시 보내면 유효시간(`registration-window-lifetime`, 기본 10분, 0 초과 15분 미만) 안에서는 첫 결제창을 그대로 돌려준다. 새 V 파일 `V20261024120000__payment_subscriptions_registration_window`(두 방언, 열 둘 null 허용). 다른 결제사는 그대로.

### Paddle 환불 · 구독 결제 환불의 「구독도 해지」 선택 (2026-10-20)

- `payment-paddle`: 서버가 Paddle 에 환불(`POST /adjustments`)을 시키고 거래를 조회한다(`PaymentRefundGateway` · `PaymentLookupGateway` 추가, `GET /transactions/{id}?include=adjustments`). 전액은 `type: full`, 부분은 거래 품목 하나 + 세금 포함 금액. 환불은 대개 Paddle 이 검토한 뒤(`pending_approval`) `adjustment.created` · `adjustment.updated` 웹훅(서명 확인은 기존과 같다)으로 승인 · 거절을 알리고 장부가 그 사건으로 줄을 끝낸다. 확정 거절은 허용 목록(`PaddleErrorMapper`)뿐, 모름이면 다시 보내지 않는다. 새 설정 `lookup-timeout`(5s) · `refund-timeout`(10s). **API 키 권한에 `adjustment.write` · `adjustment.read` · `transaction.read` 를, 알림 대상에 `adjustment.created` · `adjustment.updated` 를 더한다**(샌드박스 확인: `docs/real-provider-setup.md` §14). 진짜 Paddle 로는 아직 재지 않았다.
- `payment`: `PaymentSnapshot.pendingRefunds`(결제사가 검토 중으로 쥔 환불 - 정산이 닫지 않는다) · `PaymentLookupGateway.answersByOrderId`(기본 true) · `PushedRefund`(서명된 웹훅 사건) · 환불 줄 거래 키를 접수 때 박는다. Paddle 은 주문 번호만 든 조회를 결제사에 보내지 않는다(만료 작업은 조회 능력이 없던 때와 같은 길). 운영자 환불의 두 입구가 선택 본문 `endSubscription`(생략 = `true` = 지금 동작)을 받는다 - `false` 면 구독 결제를 전액 환불해도 구독을 끝내지 않는다(줄의 `keepSubscription`). 결제사가 갱신하는 구독이 환불로 끝나면 결제사에도 즉시 해지 작업을 넣는다. 운영자 응답에 `refundBlock`(`UNSUPPORTED` · `PROVIDER_OFF` · `MODE_MISMATCH` | null) · 환불 줄에 `keepSubscription` · `orderKind` 칸. 환불 · 조회 능력이 없는 결제사의 환불 · 승인은 결제사를 부르기 전에 `409 PAYMENT.REFUND_UNSUPPORTED`(전에는 `503 UNAVAILABLE`).
- `payment` · `payment-paddle`: **Paddle 차지백**. `adjustment.created/updated` 의 `chargeback` · `chargeback_warning`(승인됨)은 사유 `CHARGEBACK` 의 `PROVIDER` 환불 줄 `SUCCEEDED` 로 들어간다(회수 작업 · 전액이면 구독 끝 + Paddle 해지는 환불과 같다, 경고와 같은 금액의 차지백은 한 줄). 분쟁에서 이겨 원래 adjustment 가 `reversed` 로 바뀌거나 `chargeback_reverse` 가 만들어지면 그 줄이 새 상태 `REVERSED` 가 되고 주문의 환불된 금액에서 빠져 `PARTIALLY_REFUNDED`/`PAID` 로 돌아간다 - 주문 전이표에는 없는 **결제사 증거로만** 가는 길이다(`PaymentOrderTransitions.isAllowedByProviderEvidence`). 지급 · 구독은 되살리지 않는다. 이력 `CHARGEBACK_REVERSED`, 주인 알림 `PAYMENT_CHARGEBACK` · `PAYMENT_CHARGEBACK_REVERSED`(주문 id 만 · `PaymentChargebackAlert`). 기존 앱에 영향: 환불 줄 `status` 에 `REVERSED`, `reasonCode` 에 `CHARGEBACK` 이 올 수 있다(모르는 코드는 중립으로 그린다).
- `payment-jdbc`: 새 V 파일 `V20261020120000__payment_refunds_keep_subscription`(두 방언, `payment_refunds.keep_subscription boolean not null default false` - 옛 줄은 지금 동작 그대로). 잠긴 파일은 고치지 않았다.

### 결제 돌아오기 · 표시 수정 (2026-10-19)

- `payment` · `payment-kakaopay` · `payment-naverpay`: 주문 만들기 본문에 선택 칸 `returnOrigin`(결제를 시작한 화면의 origin). 새 설정 `skeleton.payment-kakaopay.allowed-return-origins` · `skeleton.payment-naverpay.allowed-return-origins`(기본 빈 목록 = 기존 동작 그대로)에 든 origin 이면 돌아올 주소의 scheme · host 가 그 origin 으로 바뀐다 - 목록 밖은 `return-url`(열린 리다이렉트 없음). `CheckoutOrder`/`CreateOrderCommand` 에 기본값 있는 칸 `returnOrigin` 추가, 공용 `ReturnOrigins`.
- `payment`: 결제사 거절 이유 로그 - `PaymentProviderError.reason`(가린 글, 로그 한 줄 `describe` 에만). 카카오페이 공통 오류(-400 · -401 · -403)의 `error_message` 와 네이버페이 확정 거절의 `message` 를 `PaymentFailures.safeReason` 으로 가려 `ready`/`reserve` 실패 로그에 싣는다. 예외 · 응답에는 여전히 코드뿐.
- `payment` · `payment-jdbc`: 간편결제 브랜드. 새 V 파일 `V20261019120000__payment_orders_easy_pay_brand`(두 방언, `payment_orders.easy_pay_brand` null 허용 - 옛 줄은 비어 있다). 토스 경유는 확인 응답의 `easyPay.provider` 를 코드(`NAVERPAY` · `KAKAOPAY` · `TOSSPAY` …)로 옮겨 PAID 가 될 때 한 번 채우고, 카카오페이 · 네이버페이 직접은 결제사 자신이다. 주문 응답(사용자 · 운영자)과 견본 `GET /cheers/me` 에 중립 칸 `easyPayBrand`(경로는 `provider` 가 따로 말한다). `PaymentOrder` · `PaymentSnapshot` 에 기본값 있는 칸 추가 - 자기 저장소를 둔 앱은 열 하나를 더해야 한다.

### 게시판 확장 — 비회원 작성 · 승인 대기 · 고친 판 · 댓글 첨부 · 이벤트 자리 (2026-10-17)

- `board`: 꺼진 채 시작하는 새 기능들. **비회원 작성**(`skeleton.board.guest.*`, 게시판 `guestWrite`) — 닉네임 + 비밀값(헤더 `X-Board-Guest-Secret`, bcrypt / 토큰 SHA-256), 비밀 대입 한도(틀린 시도만 센다) · 쓰기 한도 · 선택 캡차(`guest.captcha=REQUIRED`, `BoardCaptcha` ← `captcha-turnstile`). **승인 대기** `PENDING`(`postApproval` · `commentApproval` · `ownerModeratesComments`, `BoardPolicy.needsApproval`) · 글 주인의 댓글 승인 · 가리기 · `PATCH /{code}`. **고친 판** — 승인된 글 · 댓글을 승인 대상이 고치면 공개본은 그대로 두고 고친 내용만 대기(`PUT …/revision`). **댓글 첨부**(`comment-max-attachments`, 기본 0). **커밋 뒤 이벤트** `BoardEventListener`. 응답에 덧붙는 키만 있다 — [docs/board-http-contract.md](docs/board-http-contract.md), [docs/modules/board.md](docs/modules/board.md).
- `board-jdbc`: 새 V 파일 다섯 개(두 방언): `…100000__board_guest_authors` · `…100100__board_moderation` · `…100200__board_revisions` · `…100300__board_comment_attachments` · `…100400__board_comment_published_at`. 잠긴 파일은 고치지 않았다. 새 포트 메서드는 모두 본문 있는 기본 구현이라 자기 저장소를 둔 앱은 다시 컴파일만 하면 되고, 새 기능이 꺼져 있으면 동작이 같다.
- 견본 앱(`apps/sample`): 기존 `general` 게시판이 새 기능을 켠 채 돈다(비회원 쓰기 ALL · 비회원 글/댓글 승인 · 글 주인의 댓글 관리 · 댓글 사진 4장 · 비회원 읽기). 기존 DB 는 견본 마이그레이션 `V20261017110000__sample_board_general_settings` 가 켠다. 캡차는 끈 채(스팸 경고는 `application.yml` 주석과 `docs/modules/board.md`). 누출 시험은 `guest:` 공개 id 를 허용하고 비회원 비밀이 어떤 응답에도 없음을 본다.
- `platform`: CORS 기본 허용 헤더에 `X-Board-Guest-Secret` 추가, `RateLimitStore.release`(센 시도 하나 되돌리기 — 기본 아무 일도 안 함, 인메모리 · Redis 구현) 추가. 기존 구현체는 그대로 컴파일된다.
- 응답 키 골든 시험(`BoardWebTest` · `NoOptionalGoldenKeysTest`)의 기대 집합에 새 키를 더했다.

- (수정) 비회원 업로드 회수가 쪽마다 붙었는지 묻고 고아가 모일 때까지 넘긴다(붙은 키가 목록 앞을 막아도 뒤쪽 고아가 지워진다). `UploadedKeyUsage` 는 여러 빈의 합집합. board 첨부 세 표에 `storage_key` 색인(새 V 파일 `…18100100`).

- (수정) 사진 공개 영역: 복사 뒤 공개 조건을 다시 읽어 그 사이 가려졌으면 거두고, 시간 초과로 끊긴 복사의 줄을 지우지 않으며, 드문 전체 대조(기본 하루, 한 인스턴스만)가 줄이 가리키지 않는 객체를 지운다. 매분 조정은 실패해 표(`board_public_attachment_queue`)에 적힌 항목만 본다. 서명 열람은 `?index=`(+`from=edit`, `as=owner|author`)로 바뀌고 비회원 쓰기 한도를 먹지 않으며, 가린 · 지운 항목의 사진은 운영자만 받는다. 비회원 글 주인이 비밀로 대기 댓글의 사진을 본다. 공개 전 원본 Content-Type 확인(허용 형식만). 새 V 파일 `…18100200`.

- (수정) 사진 공개 영역이 아웃박스 꼴이 됐다: 공개 여부에 영향을 주는 쓰기가 같은 트랜잭션에서 `board_public_attachment_queue` 에 적고(공개 영역이 꺼져 있으면 적지 않는다) 커밋 뒤 리스너가 맞추고 지운다 - 프로세스가 죽어도 매분 조정이 맞춘다. 공개할 수 없는 형식(확장자)의 첨부에는 `attachmentUrls` 를 싣지 않는다. 자기 저장소를 둔 앱이 `BoardPublicAttachmentRepository` 를 구현하지 않으면 공개 주소를 싣지 않는다.

- (수정) 맞는 비밀로도 bcrypt 를 무제한 돌릴 수 있던 길을 닫았다: 비밀 확인 한도(IP 별 60 / 1분, 되돌리지 않음, `guest.secret-verifications`)와 맞은 비밀의 짧은 기억(`guest.verified-cache-ttl` 5분, HMAC 만). 숨겼다 다시 공개한 글의 댓글 사진을 곧바로 다시 복사한다. 공개 큐 줄은 적은 시각을 갱신하고 맞추기 시작한 시각 이전 것만 지운다. 공개 키는 `<prefix>/b/…` 아래에 두고 전체 대조는 그 안만 본다.

- 이 묶음 전 개발 DB · 로컬 저장소의 `public/` 직속 객체(옛 키 꼴 `public/<hmac>.<ext>`)는 지워도 된다 - 공개 키는 이제 `public/b/…` 아래에 있고 옛 객체는 아무 것도 가리키지 않는다. 공개 영역 조정 큐 줄에는 번호(version) 칸이 더해졌다(새 V 파일 `…18100300`) - 쓰기마다 +1, 맞춘 쪽은 시작할 때 읽은 번호와 같을 때만 줄을 지운다.

- `storage`: **Cloudflare CDN 캐시 비우기** `skeleton.storage.web.public.purge.cloudflare.{enabled, zone-id, api-token, public-origin}`(기본 꺼짐, 토큰은 비밀 `<P>_STORAGE_WEB_PUBLIC_PURGE_CLOUDFLARE_API_TOKEN`): 공개 객체를 지운 **뒤** `purge_cache` 를 30개씩 부르고, 실패하면 조정자가 큐로 다시 시도한다. **`public.base-url` 에 같은 출처의 상대 경로(`/files`)를 허용**한다(응답 주소가 `/files/public/b/…` - 터널로 열어도 사진이 깨지지 않는다; 상대 경로 + purge 면 `public-origin` 필요, 없으면 기동 실패). 프로젝트 `config` 가 `storage.web.guest.*` · `storage.web.public.*` 를 받는다. 견본의 로컬 base-url 은 `/files`(프런트 dev 서버가 로컬 S3 로 넘긴다).

- (수정) 공개 영역: 켜짐을 **부를 때마다 지금 프로젝트의 설정**으로 묻는다(프로젝트에서만 켜도 동작, 앱 단에서 켜고 프로젝트가 꺼도 복사 · 주소 없음). Cloudflare `zone-id` · `api-token` 은 프로젝트가 자기 config 에 적어야 한다(물려받으면 기동 실패). 영구 실패에 상한: 큐 줄의 시도 횟수 · 지수 간격(최대 1시간) · `alert-after-attempts` 에서 주인에게 알림(`alert` 모듈이 있으면). CDN purge 는 요청 스레드 밖(큐 `board_public_purge_queue` + 비동기). 새 V 파일 `…18100400`. 개발 서버의 프록시는 `/files/public` 만 넘긴다.

### 게시판 사진 공개 영역 (2026-10-18)

- `storage`: **꺼진 채 시작하는** `skeleton.storage.web.public.*` - 공개된 글 · 댓글의 첨부만 공개 영역(`<prefix>/<hmac32>.<ext>`, 비공개 키에서 HMAC 으로 계산)에 `Cache-Control` 을 붙여 복사하고 `base-url`(CDN) 주소로 낸다. 비밀 `<P>_STORAGE_WEB_PUBLIC_SECRET`(32자 이상, 프로젝트마다 달라야 한다). `CopyObjectRequest.cacheControl` 추가(S3 어댑터는 메타데이터를 새로 쓴다). `StoragePublicUploads` · `StoragePrivateUploadAccess`.
- `platform`: 포트 `PublicUploads` · `PrivateUploadAccess` · `PublicUploadPurger`(CDN 제거 자리 - 구현 없음).
- `board` / `board-jdbc`: 응답에 `attachmentUrls`(공개된 항목만, 켰을 때만), `GET …/attachments?key=` 두 개(승인 전 · 판 사진의 5분 서명 주소 - 운영자 · 관리하는 글 주인 · 작성자), 공개 영역 조정자(커밋 뒤 이벤트 + 1분 조정, 지우는 쪽 먼저)와 새 V 파일 `…18100000__board_public_attachments`(두 방언).
- 견본: 켠다(`SKELETON_STORAGE_WEB_PUBLIC_SECRET` · `_BASE_URL` 필요 - docs/deploy.md §7). 로컬 SeaweedFS 는 `public/` 접두사만 익명 읽기. 비회원 쓰기 한도는 로컬에서 200/1분(e2e).

### 비회원 사진 업로드 (2026-10-18)

- `storage`: **꺼진 채 시작하는** 익명 이미지 업로드 `skeleton.storage.web.guest.*` - `POST /api/v1/storage/guest/presign` 하나만 로그인 없이 열린다(켰을 때만). 키 `<prefix>/g/<uuid>.<mac>/file.<ext>`(MAC 비밀 `<P>_STORAGE_WEB_GUEST_SECRET`, 32자 이상 · 프로젝트마다 달라야 한다), jpeg · png · webp · gif 만(SVG 는 설정으로도 못 연다), 10 MB, IP 별 20 / 1시간, 선택 캡차, 붙지 않은 키 회수 주기 작업(`cleanup.enabled`, `scheduler` 모듈의 `skeletonTaskScheduler` 필요). `StorageKeyScheme.isGuestKey`, `StorageGuestUploads` · `StorageGuestCleanup`. 매직 바이트 검사는 직접 업로드라 할 수 없다. 회원 경로의 호출자 판정이 익명 인증 토큰(`AnonymousAuthenticationToken`)을 계정으로 보지 않도록 고쳤다.
- `platform`: 새 포트 `GuestUploadKeys`(비회원 업로드 키 확인) · `UploadedKeyUsage`(저장 키가 붙어 있는가).
- `board`: 기본 `canGuestAttach` 가 `GuestUploadKeys` 가 있으면 비회원 업로드로 발급한 키만 허용한다(없으면 지금처럼 모두). `board-jdbc`: `UploadedKeyUsage` 구현(글 · 댓글 · 고친 판의 첨부 표).
- 견본: 비회원 업로드와 회수를 켠다. 배포 선언에 `SKELETON_STORAGE_WEB_GUEST_SECRET` 이 **필요하다**(없으면 기동 실패 - docs/deploy.md §7).

### 네이버페이 직접 연동 `payment-naverpay` — 단건 결제 · 취소 · 환불 (2026-10-17)

- 새 모듈 `payment-naverpay`(기본 꺼짐, 토스를 거치지 않는 별도 결제사 - 토스 계약 없이 네이버페이 계약만 있는 사업자용): 서버가 결제를 **예약**하고(`v2/reserve`) 구매자가 예약 번호가 든 결제창(`/payments/{예약 번호}`)에서 결제 → 돌아온 주소의 `paymentId` 로 서버 승인 `apply/payment`(멱등 키 헤더) → 장부 `PAID`. 취소 · 부분 환불은 `cancel`, 결과 맞추기는 결제 번호로 묻는 결제 내역 조회. **정기 결제(자동결제) · 웹훅은 없다**(문서에서 결제 이벤트 웹훅을 찾지 못했다). 설정 `skeleton.payment-naverpay.{enabled, mode, client-id, client-secret, chain-id, return-url, base-url, …}` - [docs/modules/payment-naverpay.md](docs/modules/payment-naverpay.md).
- **인증값이 가맹 심사 뒤에야 나와 진짜 서버로는 재 보지 못했다** - 문서를 따라 만들고 엄격한 가짜 서버로 끝까지 시험했다. 「진짜 키로 확인할 것」은 [docs/real-provider-setup.md](docs/real-provider-setup.md) §13.
- 승인 API 가 금액을 받지 않아 SDK 로 브라우저가 결제창을 열면 구매자가 금액을 낮출 수 있다 - 그래서 문서의 「SDK 미사용」 길(서버 예약, 금액 · 주문 번호는 장부의 값)을 쓴다. 그래도 다른 주문의 결제 번호로 승인이 일어날 수 있어, 승인 응답의 주문 번호 · 총액이 이 주문과 다르면 모듈이 곧바로 전액 취소하고(확정 실패 · 지급 안 함 · 주인 알림 — 취소를 모르면 조회로 맞춘다) 장부는 건드리지 않는다. `payment` 계약에 선택 훅 `PaymentProviderMismatchAlert`(취소함 · 아직 처리 중 · 못 함 세 결과)와 `PaymentProviderError.moneyReturned`(확정 거절로 주문을 닫을 때 그 사이 찍힌 `ORDER_MISMATCH`/`AMOUNT_MISMATCH` 표시를 비운다)를 더했다(additive).
- `CancelNotComplete` 는 `PENDING`(처리 중)으로 읽는다. HTTP 200 안의 업무 오류 중 결제가 일어나지 않은 게 분명한 코드(잔액 부족 · 본인인증 실패 · 가맹점 오류 · 승인 시간 초과 …)는 확정 거절로 잇는다. `base-url` · `window-base-url` 에 반대 모드의 네이버 호스트를 적으면 기동 실패.
- 개발 모드(`mode: development`)로 stage · prod 에 서면 기동 실패, 운영 모드로 로컬에 서면 기동 실패(`allow-development-mode-in-protected-env=true` 로 일부러 허락). 클라이언트 시크릿은 로그 · `toString` 에 찍지 않는다. 프로젝트 모드: `client-secret` · `client-id` · `chain-id` · `return-url` 모두 프로젝트마다 자기 것(물려받으면 기동 실패), `ProjectConfigKeys.SUPPORTED` 에 `payment-naverpay.`. `payment` 계약은 바뀌지 않았다(토스처럼 결제 번호를 브라우저가 들고 온다).
- 샘플 앱: 네이버페이 응답 제한 60초(`skeleton.http.clients.payment-naverpay.response-timeout`)에 맞춰 `skeleton.payment.reconcile.first-delay` 를 90초로 늘렸다(모듈 기본 60초; 토스 조회도 30초 늦게 돈다).

### 카카오페이 직접 연동 `payment-kakaopay` — 단건 결제 · 취소 · 환불 (2026-10-16)

- 새 모듈 `payment-kakaopay`(기본 꺼짐, 토스를 거치지 않는 별도 결제사 - 토스 계약 없이 카카오페이 계약만 있는 사업자용): 결제 준비 `ready`(서버가 `partner_order_id` = 우리 주문 id 로 부른다) → 구매자가 카카오톡에서 인증 → 돌아온 주소의 `pg_token` 으로 서버 승인 `approve`(총액은 장부의 주문 금액 - 다르면 카카오페이가 거절) → 장부 `PAID`. 취소 · 부분 환불은 `cancel`, 결과 맞추기는 거래 번호(`tid`)로 묻는 주문 조회. **정기 결제(SID) · 웹훅은 없다**(카카오페이 문서에서 결제 이벤트 웹훅을 찾지 못했다). 설정 `skeleton.payment-kakaopay.{enabled, secret-key, cid, cid-secret, return-url, base-url, …}` - [docs/modules/payment-kakaopay.md](docs/modules/payment-kakaopay.md).
- 테스트 가맹점 코드(`TC0ONETIME` 등)로 stage · prod 에 서면 기동 실패, 실결제 코드로 로컬에 서면 기동 실패(`allow-test-keys-in-protected-env=true` 로 일부러 허락). 비밀 키 · 승인 토큰은 로그 · `toString` 에 찍지 않는다. 프로젝트 모드: 시크릿 키 · `cid-secret` · `cid` · `return-url` 모두 프로젝트마다 자기 것(물려받으면 기동 실패), `ProjectConfigKeys.SUPPORTED` 에 `payment-kakaopay.`.
- **`payment` 계약이 넓어졌다(모두 더하기만, 기본값 있음)**: `CheckoutInstruction.providerPaymentId`(결제창을 열 때 결제사가 먼저 정한 거래 번호 - 장부가 주문의 결제 키 자리에 박고, 같은 `PENDING` 주문을 다시 열면 새 번호가 이긴다) · 승인 때 주문에 박힌 번호와 다른 결제 키를 보내면 결제사를 부르기 전에 `409 ORDER_NOT_PAYABLE`(토스는 승인 전에 번호가 없어 그대로) · `PaymentConfirmRequest.approvalToken`(= 카카오페이 `pg_token`)·`accountId` · `POST /orders/{id}/confirm` 본문의 선택 칸 `approvalToken`(1~200자) · 주문에 박힌 거래 번호가 있으면 `providerPaymentId` 생략 가능(사용자 응답에는 결제사 결제 번호가 나오지 않는다) · `POST /orders` 본문 `provider` 는 `GET /config` 의 새 칸 `choices`(같은 나라에서 열린 결제사)에 있을 때만 받는다 - [docs/payment-http-contract.md](docs/payment-http-contract.md). 시험 대역 `PaymentLedgerKit(extraGateways)` · `ScriptedGateway.checkoutPaymentId`.

### 토스 결제창 안 간편결제 단추 — 네이버페이 · 카카오페이 · 토스페이 (2026-10-16)

- `payment-toss` 에 `skeleton.payment-toss.easy-pays`(목록, 기본 **빈 목록 = 지금과 같다**): 적은 간편결제 코드(`NAVERPAY` · `KAKAOPAY` · `TOSSPAY` … 토스 코드표)가 `TOSS_PAYMENT_WINDOW` checkout 응답의 `attributes.easyPays`(쉼표로 이은 문자열)로 나가고, 프런트 `@skeleton/payment` 가 카드 단추 옆에 단추를 그려 `card.flowMode=DIRECT` + `easyPay` 로 그 앱을 바로 연다. 모르는 코드는 기동 실패(오타 방지). 프로젝트 모드에서는 프로젝트마다 자기 목록을 적는다(`ProjectConfigKeys.SUPPORTED` 의 `payment-toss.` 아래라 새 줄 없음; 공통 `easy-pays` 를 물려받으면 `client-key` 처럼 기동 실패 - 계약이 프로젝트마다 다르다. `ProjectRegistry.sharedValue` 는 `a[0]` 꼴 목록도 본다). 단건 결제만 — 토스 자동결제 카드 등록 창에는 간편결제가 없다. 견본 앱(`apps/sample`)은 `[NAVERPAY, KAKAOPAY, TOSSPAY]` 로 켠다. 간편결제로 결제해도 장부에는 `method=EASY_PAY` 까지만 남는다(간편결제사 칸 없음). 화면이 주문을 만들기 **전에** 단추를 그려야 해서 같은 목록이 `GET /payments/config` 의 `easyPays`(결제사 id → 코드 목록, 빈 결제사는 키 없음)로도 나간다 - 새 선택 포트 `PaymentEasyPayGateway`(payment).

### 한 서버에 프로젝트 N개 — 3조각: 암호화 · 결제 (2026-10-16)

- **`crypto` 가 프로젝트를 안다**: `skeleton.projects.<id>.config.crypto.{primary-key-id, keys.<id>}` 로 프로젝트마다 키를 두고, `TextEncryptor` 빈이 지금 프로젝트의 키로 넘어간다(`ProjectRoutedTextEncryptor` — Spring Data 변환기 · `OpaqueUrlTokenCodec` 이 이 빈을 지난다). 프로젝트끼리 **같은 키 바이트면 기동 실패**, 키 없는 프로젝트는 쓰는 순간 그 프로젝트 이름의 오류. 이로써 `storage-s3` 의 프로젝트 모드 **OPAQUE 공개 URL** 이 풀렸다(예전 기동 실패 메시지는 키 없는 프로젝트의 메시지로 바뀜). `crypto` 가 `platform` 에 의존한다(프로젝트 문맥).
- **결제(`payment*`)가 프로젝트를 안다**: 결제사 키(`payment-toss.*` · `payment-paddle.*` · `payment-stripe.*`)와 결제 라우팅(`payment.{default-provider, providers.*, routing.country-providers}`)·웹훅 비밀 조각(`payment.webhook.path-token`)이 프로젝트마다. 한 프로젝트에서 켠 결제사는 다른 프로젝트의 결제 화면 · 설정 응답 · 웹훅 경로에 없다. 웹훅은 Host(도메인)로 프로젝트가 정해지고 그 프로젝트의 비밀값으로 확인한다(A 의 비밀값으로 서명한 웹훅은 B 도메인에서 `401`). 수신함 · 작업 · 인라인 반영은 그 프로젝트 스키마에서. 보호 환경 가드(약한 웹훅 비밀 조각 · 토스 키)는 프로젝트마다. 빌링 능력이 있는 결제사를 켠 프로젝트에 암호화 키가 없으면 기동 실패. 닫는 순서: `docs/multi-project.md` "프로젝트 종료 절차". `ProjectUnawareFeatures` 에서 `payment` · `crypto` 를 뺐다(남은 것: `event-kafka`). 목록이 비면 지금과 같다.
- 새 공개 타입: `PaymentGatewaySource` · `PaymentProviderSettings` · `PaymentRoutes`(payment — 결제사 모듈이 프로젝트 모드를 따르는 **한 가지 모양**, 새 결제사 모듈은 소스 빈 하나), `PaymentProviderRouter.forProjects` · `.properties()` · `.allRoutes()` · `.anyGateway()`, `ProjectRoutedTextEncryptor`(crypto), `ProjectRegistry.hasConfig`(platform). `PaymentCountryRouting` 은 설정을 함수로도 받는다(기존 생성자 그대로). 프로젝트 `config` 에 쓸 수 있는 키가 늘었다(`ProjectConfigKeys.SUPPORTED`): `crypto.*`, `payment-toss.` · `payment-paddle.` · `payment-stripe.`, `payment.{default-provider, providers., routing.country-providers, webhook.path-token}` — 그 밖의 `payment.*`(시각 · 한도 · 구독 정책)는 공통이라 프로젝트 `config` 에 쓰면 기동 실패.
- 판단: 플랜 · 금액 · 지급 훅(`SubscriptionPlans` · `PaymentCatalog` · `PaymentOrderListener` …)은 앱 코드가 `ProjectContext.current()` 로 가른다(모듈 쪽 라우팅 없음). 결제사 HTTP 풀은 서버 공통, 키는 프로젝트의 게이트웨이가 요청마다 싣는다.

### 한 서버에 프로젝트 N개 — 4조각: 소셜 · 메일 · 파일 · 약관 · 캡차 · Redis · 웹소켓 (2026-10-16)

- **프로젝트를 아는 모듈**: `auth-social*`(Google · Kakao · Naver · X · OIDC — 제공자가 프로젝트마다 만들어지고 A 에서 켠 제공자는 B 의 `/auth/methods` · 로그인 · 연결에 없다, OIDC discovery · JWKS 보관은 제공자 인스턴스 안), `notification-mail`(발신자 `from` 프로젝트마다 필수), `storage` · `storage-s3`(프로젝트마다 버킷 · 자격 증명 · 공개 URL(RAW), 같은 버킷 접두사 `key-prefix`, 업로드 키 규칙 · OPAQUE `key-secret`), `legal`(문서 위치 · 필수 종류 · 사실 · 템플릿 허용), `captcha-turnstile`(비밀 키 · 기대 hostname), `redis-*`(키에 `project:<id>` 가 들어간다), `notification-websocket`(세션의 프로젝트 = 핸드셰이크 Host, 사용자 이름 `<프로젝트>|<계정 id>`, 공개 토픽은 브로커 선택자). `ProjectUnawareFeatures` 표에서 이 모듈들을 뺐다(그때 남은 것: `payment`, `crypto`, `event-kafka` — 이후 3조각에서 `payment` · `crypto` 도 뺐다). 목록이 비면 지금과 같다.
- 새 공개 타입: `OAuthProviderSource`(auth-social), `ProjectRoutedStorage` · `KeyPrefixedPresignedStorage` · `StorageKeySchemes`(storage), `ProjectsNotConfigured`(platform), `ProjectLegalCatalog` · `ProjectLegalRules`(legal), `ProjectUserPrincipal` · `ProjectHandshakeInterceptor`(notification-websocket). 새 설정 키: `storage-s3.key-prefix`. `ProjectConfigKeys.SUPPORTED` 에 위 모듈의 키가 늘었다.
- **모듈 의존이 늘었다**: `notification-mail` · `storage-s3` · `redis-core` 가 `platform` 에 의존한다(프로젝트 문맥을 읽는다). `LegalCatalog` · `LegalRules` 는 `open`, `RedisKeyPrefixer` 는 프로젝트 안에서 `<key-prefix>:project:<id>:…`.
- 판단: `crypto` 는 프로젝트별 키가 필요하다(구현은 결제 조각에서) — `docs/multi-project.md`. 찍은 프로젝트에서 켜는 순서도 같은 문서에.

### 작업 일꾼: 넣자마자 깨우기 · 이어 집기 · 동시 처리 (2026-10-16)

- `job-queue-jdbc`: 잡을 넣은 트랜잭션이 **커밋되면** 같은 프로세스의 일꾼을 바로 깨운다(트랜잭션 밖이면 즉시). 폴링(`poll-interval`)은 안전망으로 남는다 — 다른 인스턴스가 넣은 잡 · 나중 `runAt` 의 잡은 예전처럼 폴링이 찾는다. 묶음(`batch-size`)이 가득 찼으면 쉬지 않고 바로 다시 집는다. 옵션 없이 항상 켜진다(처리 순서 · 임대 규칙은 그대로). 다만 가득 찬 묶음을 바로 이어 집으므로 밀린 일감은 `batch-size`/`poll-interval` 로 제한되지 않고 연달아 나간다(밀린 메일이 한꺼번에) - 속도 제한이 필요한 처리기는 스스로 건다. 정리 일(스테일 복구 · DEAD 유예 · 보관 정리)은 일꾼 고리에서 프로젝트마다 `poll-interval` 에 한 번만 돈다. `batch-size` < 1 · `poll-interval` <= 0 은 기동 실패. `payment.webhook.inline` 은 `job-queue.mode=on-request` 에서 무시된다(기동 경고).
- `payment` 웹훅 **즉시 반영**(`skeleton.payment.webhook.inline.{enabled, time-budget}`, 기본 **꺼짐** - 요청 스레드 · 결제사 조회를 쓰는 선택이라 앱이 켠다. 견본 앱은 켠다): 수신 트랜잭션이 커밋된 뒤 같은 요청 안에서 그 웹훅의 처리 작업을 큐에서 **임대해** 한 번 돌린다(새 포트 `PaymentTasksNow`, 구현 `JdbcPaymentTasksNow` -> `JobQueueWorker.runNow`). 일꾼과 같은 웹훅을 두 번 반영하지 않고, `time-budget`(기본 3초)을 넘으면 기다리지 않고 바로 200, 실패하면 작업이 지금처럼 일꾼에게 남는다. `JdbcJobRepository.claimOne` 신설.
- 새 설정 `skeleton.job-queue.concurrency`(기본 `1` = 지금과 같다): 일꾼 스레드 수. 같은 잡을 둘이 집지 않는 것은 `SKIP LOCKED` 가 지킨다. 견본 앱(`apps/sample`)은 `4` 로 켠다. 문서: `docs/job-queue-jdbc.md`.

### 네이티브 이미지(선택 빌드) + 0대 운영 — 요청 구동 작업 큐 (2026-10-15)

- **네이티브는 선택 빌드**: `./gradlew :apps:<앱>:nativeCompile -Pnative -PjavaToolchain=25`(보통 `scripts/native-build.sh` — GraalVM 25 공식 Docker 이미지 안에서). `-Pnative` 가 없으면 기본 JVM 빌드는 그대로다(루트에 플러그인 선언과 `-PjavaToolchain` 읽는 한 줄만 늘었다). 배포 이미지는 `Dockerfile.native`(기존 `Dockerfile` 은 JVM 그대로). 설명 · 규칙: `docs/native-image.md`.
- **힌트(`META-INF/spring/aot.factories` 의 `RuntimeHintsRegistrar`)**: `platform`(kotlin-reflect 용), `migration-flyway`, `legal`, `time`, `auth`(검증기), `payment-toss` · `payment-stripe` · `auth-social-google/kakao/naver` · `crypto`(외부 응답 · 본문 DTO). JVM 실행에는 아무 일도 하지 않는다. 새 공유 도우미 `BindingHints`(platform).
- **`payment-jdbc` 작업 처리기 등록 방식 변경**: `PaymentJobHandlerRegistrar` 가 빈 정의에 람다 공급자 대신 생성자 빈 참조(`HandlerBackedJobHandler`)를 쓰고, 이미 있는 정의는 건너뛴다 — Spring AOT 가 공급자 달린 정의를 못 굽는다. 동작(종류마다 `JobHandler` 하나)은 같다.
- **작업 큐 "요청 구동" 모드**: `skeleton.job-queue.mode`(`polling` 기본 | `on-request`)와 `skeleton.job-queue.wake.{path, secret, time-budget}`. `on-request` 면 폴링 스레드가 없고 **새 공개 경로 `POST /internal/jobs/drain`**(보안 체인에서 로그인 없이 열림, 인증은 헤더 `X-Wake-Secret` 상수 시간 비교)이 주기 작업(`OnRequestTask`)을 깨우고 밀린 일감을 `time-budget`(기본 25s) 안에서 처리한다. 폴링 모드에서는 서블릿 앱에 이 경로가 있어도 404 이고, 비밀값이 비면 404 · 틀리면 401. 보호 환경(stage · prod)에서 요청 구동인데 비밀값이 없거나 24자 미만이면 기동 실패(`job-queue-wake` 가드). 프로젝트 N개 모드에서는 이 경로가 프로젝트 없는 경로(`ProjectUnscopedPaths`, platform 의 새 고리)로 열리고 순회는 워커가 한다. `JobQueueWorker.drain(budget)`·`JobDrainer`·`DrainResult` 신설. 문서: `docs/cloud-run-scale-to-zero.md` · `docs/job-queue-jdbc.md`.
- **깨우기 경로의 Bearer**: 요청 구동 모드에서 `wake.path` 는 JWT 필터가 `Authorization: Bearer` 를 읽지 않는다(새 고리 `BearerIgnoredPaths`, platform) — Scheduler OIDC 의 Google ID 토큰과 앱 비밀값을 겹쳐 쓸 수 있다. 프로젝트 모드에서 프로젝트 없는 경로의 Bearer 는 500 이 아니라 401(`JwtAuthenticationFilter` 가 `NoProjectContextException` 을 인증 실패로 처리).
- **네이티브 `--full` 시험으로 찾아 고친 것**(`scripts/native-test.sh --full`, 가짜 상대: `scripts/native-fakes.py` · mailpit · 로컬 S3): `auth-social-oidc` 의 제공자 빈 정의가 람다 공급자 대신 팩터리 메서드 + 코드(문자열)로 바뀌었다(`OidcProviderBuilder`, 동작 같음) · 새 힌트 `AuthSocialNativeHints`(함수형 라우트의 요청 본문) · `NotificationSseNativeHints`(SSE 이벤트 본문) · platform 의 AOT 처리기 둘: `@ConfigurationProperties` 클래스(중첩 타입 포함)와 `@ApiResponseEnvelope(value=…)` 응답 타입을 자동 등록한다(JVM 실행에는 아무 일도 하지 않는다). `tools/native-check` 는 이제 실제 SMTP(mailpit)로 메일을 보낸다(기록용 메일러 제거). `scripts/native-build.sh` 는 플랫폼이 바뀌면 이전 출력을 지운다.
- **`OnRequestTask`**(platform `common.wake`): 스스로 도는 주기 작업을 밖의 호출로도 깨우는 고리. `account`(`account-purge`)와 `auth-session`(`auth-session-purge`)이 빈을 낸다 — 주기를 0 으로 꺼 둔 앱은 깨우기도 돌리지 않는다.
- 새 설정 키: `skeleton.job-queue.mode` · `wake.path` · `wake.secret` · `wake.time-budget`(`docs/config/modules/job-queue-jdbc.yml`). 새 도구: `scripts/native-build.sh` · `native-test.sh`(`--app` · `--smoke`), `tools/native-check`(시험용 조립 — 새 프로젝트에는 복사되지 않는다), `.github/workflows/native.yml`(릴리스 태그 · 의존성 파일 PR · 수동에서만).

### 한 프로세스에 프로젝트 여럿 — 부품은 한 벌, 설정과 데이터만 프로젝트마다 (2026-10-14)

- `skeleton.projects.<id>.{hosts, schema, status, datasource, config}`(platform): 요청의 Host 로 프로젝트를 정해 스레드 문맥(`ProjectContext`)에 둔다. 모르는 Host → `421 COMMON.UNKNOWN_HOST`, `status: closed` → `503 COMMON.PROJECT_CLOSED`(풀 · 마이그레이션 · 개수에서 빠진다), `/health` · `/info` 는 예외. **목록이 비면 아무것도 달라지지 않는다.** 설명: `docs/multi-project.md`.
- DB: 프로젝트마다 연결 풀(`ProjectRoutingDataSource`, 최대 `pool-max` 기본 3, 연결 0 에서 시작), 기동 때 스키마마다 Flyway(`ProjectsMigrationStrategy`). 프로젝트 문맥 없이 연결을 꺼내면 예외, 트랜잭션 도중 프로젝트가 바뀌면 예외. `SqlDialect.schemaIsDatabase`(기본 false, MySQL true).
- 로그인 설정을 프로젝트별로: JWT 키 · 발급자(토큰에 `prj` 클레임, 받을 때 대조), 리프레시 쿠키, CORS 출처, 계정 메일 링크 · 브랜드, 시드 계정. `JwtTokenService.perProject(…)`, `RefreshTokenDelivery`/`AccountLinks` 는 설정을 함수로도 받는다(기존 생성자 그대로).
- `@ProjectApi("<이름>")`(메타 어노테이션 가능): 그 프로젝트 도메인에서만 열리는 컨트롤러. 프로젝트를 모르는 기능이 빌드에 있고 활성 프로젝트가 둘 이상이면 기동 실패(`ProjectUnawareFeatures`).
- 견본: `apps/api` `multi` 프로필(`a.localhost` · `b.localhost`).

### 접속 나라로 결제사 · 해지·환불 규칙을 서버가 정한다 (2026-10-13)

- `ClientAddress.country`(platform `ClientIps`): Cloudflare 의 `CF-IPCountry` — **클라이언트 IP 모드가 `cloudflare` 이고 믿는 프록시에서 온 것만** 읽는다(다른 모드에서는 헤더를 믿지 않는다). `XX`(모름) · `T1`(Tor) · 두 글자가 아닌 값은 나라가 아니다.
- `payment`: 나라 → 결제사는 서버가 정한다(`skeleton.payment.routing.country-providers`, 지도에 없으면 `default-provider`, 열린 결제사가 하나뿐이면 그것). `GET /config` 가 `country` · `provider` · `cancelPolicy {key, penaltyPercent?, withdrawalDays?}` 를 준다. `POST /orders` · `POST /subscriptions` 는 **본문의 `provider` · `country` 를 읽지 않는다**(서버가 넣는다); 나라 지도가 정한 결제사가 못 열리면 다른 결제사로 넘기지 않고 `503 UNAVAILABLE`, 같은 키의 재전송은 만든 때의 줄 그대로. 구매자 주소 KR 표시는 첫 결제에서만. 나라를 못 정하면 `subscription.cancel.default-country`.
- 새 열 `payment_orders.country`(`V20261013180000`, 두 방언 + lock) — 서버가 정한 나라. 구독 과금 주문은 구독의 나라를 따른다.
- **로컬 스위치** `skeleton.payment.routing.dev-country`(환경변수 `<P>_PAYMENT_ROUTING_DEV_COUNTRY`): 모든 요청을 한 나라로 고정. 요청 값으로는 못 덮어쓰고, 보호 환경(stage · prod)에서 정해져 있으면 기동 실패(`PaymentCountryDeployGuard`).
- **요청별 개발용 나라**: `skeleton.payment.routing.dev-country-switch=true`(견본은 `application-local.yml` 만)일 때만 요청의 `X-Dev-Country` 가 그 요청의 나라를 정한다(재기동 없이 토스 ↔ Paddle). 꺼져 있으면 헤더는 무시, 보호 환경에서 켜져 있으면 기동 실패(`PaymentCountryDeployGuard`), `GET /config` 가 `devCountrySwitch` 로 알린다.
- Paddle 결제의 구매자 주소 나라(결제 본문에는 `address_id` 뿐 → `GET /customers/{id}/addresses/{id}` 의 `country_code`, 락 밖에서 묻고 실패해도 결제는 반영)가 `KR` 이면 주문에 운영자 「확인 필요」 `BUYER_COUNTRY_KR`. 막지 않는다.

### 행 id 를 시간순으로 (2026-10-12) — 전체 적용

- **공통 도우미 `SortableIds`**(`modules/platform` `common/id`): `접두사 + ULID`(26자, 소문자 Crockford base32 — 앞 48비트 = 만든 시각 ms, 뒤 80비트 = `SecureRandom`). 같은 ms 안에서도 늘어나고(난수부 +1) 시계가 뒤로 가도 작아지지 않는다. 문자열 정렬 = 만든 순서. `newUuid()` 는 같은 규칙의 UUIDv7(열 타입이 `uuid` 인 표용). `Clock` · `RandomGenerator` 를 받는다(시험용), 기본은 `SortableIds.system`.
- **모두 이 도우미로**: `payment_orders` `ord_` · `payment_refunds` `rfd_` · `payment_subscriptions` `sub_` · `accounts` `acc_` · `account_identities` `idn_` · `auth_sessions` `ses_` · `author_profiles` `prf_` · 알림 `NotificationEvent.id` · `KafkaEvent.id`(둘 다 `evt_`) · 샘플 `notes.id`(앱이 UUIDv7 을 만든다, 열은 `uuid` 그대로). 비밀 값(토큰 · 챌린지 핸들 · 해시)과 `cus_`(결제사에 묶이는 고객 키)는 그대로다.
- **구독의 「같은 요청 = 같은 줄」은 id 가 아니라 `dedupe_key` 유니크 열이 맡는다**(주문과 같은 방식). 새 열 `payment_subscriptions.dedupe_key`(`V20261012153000`, 두 방언) · `PaymentLedgerStore.findSubscriptionByDedupeKey`. `PaymentSubscription` 에 마지막 선택 칸 `dedupeKey`.
- **컴파일**: `PaymentOrderIds.newOrderId` · `subscriptionId` 가 없어졌다(`ORDER_PREFIX` · `SUBSCRIPTION_PREFIX` 상수와 `dedupeKey` 만 남는다). `PaymentOrders` · `PaymentRefunds` · `SubscriptionPlanChanges` 등의 `random: Random` 인자는 `ids: SortableIds`, `SubscriptionLifecycle.chargeOrder` 의 `random` 도 `ids`. `sample` 의 `Note.id` 는 `UUID`(null 아님) + `fresh`.
- **주의 — 공개 id 가 만든 시각을 드러낸다**: 특히 `prf_`(작성자 프로필)는 한 계정이 짧은 간격으로 만든 프로필들의 id 앞부분이 비슷해 「같은 사람」 추측의 단서가 된다. 80비트 난수라 id 자체를 추측할 수는 없다.
- **기존 데이터**: `scripts/convert-ids-to-sortable.sh`(PostgreSQL, 한 번 · 백업 포함) — 사용법은 스크립트 머리말.

### 새 기능 (꺼진 채 시작) — 구독 중도 해지 · 환불 (2026-10-12)

- **나라마다 갈아 끼우는 해지·환불 정책**(`SubscriptionCancelPolicy`): 구독 하나(나라 · 이번 기간의 결제 내역)를 받아 중도 해지를 여는지, 지금 해지하면 얼마를 돌려주는지(내역 포함)를 답한다. 내장 둘 - `period-end-only`(**모듈 기본**: 중도 해지 닫힘, 환불 0) · `korea`(낸 돈 - 쓴 몫 - 위약금, 7일 철회 전액). 나라 → 정책은 `skeleton.payment.subscription.cancel.policies`(`KR: korea`), 지도에 없는 나라는 기본. 앱이 `SubscriptionCancelPolicy` 빈을 더해 정책을 늘리거나 같은 이름으로 바꿀 수 있다. `SubscriptionUsageCheck`(앱 계약, 기본 = 안 썼다)가 7일 철회의 「썼는가」를 답한다.
- **구독에 구매자 나라**: `POST /subscriptions` 가 선택 `country`(ISO-3166 두 글자)를 받아 구독 줄에 박는다(없으면 `cancel.default-country`). 새 열 `payment_subscriptions.country`(`V20261012140000`, 두 방언).
- **`GET /subscriptions/{id}/cancel-preview` · `POST /subscriptions/{id}/cancel-now`**: 구독을 즉시 `ENDED`(`USER_CANCELED_NOW`)로 끝내고 이번 기간에 낸 주문마다 기존 환불 장부로 환불한다(환불 줄 origin `USER`, 사유 `SUBSCRIPTION_CANCEL`) + 빌링키 삭제. 두 번 눌러도 환불은 한 번(환불 줄 멱등 키 = 구독 + 주문), 갱신 · 변경 과금이 오가는 중이면 409 `SUBSCRIPTION_CHARGE_IN_PROGRESS`, 정책이 닫혀 있으면 409 `SUBSCRIPTION_CANCEL_NOT_ALLOWED`. 못 보낸 환불은 작업 `payment-subscription-cancel-refund` 가 다시 보낸다.
- **컴파일**: `PaymentSubscription` 에 마지막 선택 칸 `country`, `PaymentSubscriptions.start` 에 마지막 선택 인자 `country`, `PaymentSubscriptionController` 생성자에 `SubscriptionCancellations`.
- **환불이 못 나가면 운영자에게**: 영구 실패(금액 초과 · 모드 불일치 · 환불 불가 상태)와 결제사의 거절은 바로, 환불 재시도 작업이 시도를 다 써도 못 보낸 것은 작업이 죽을 때 주문에 새 검토 이유 `SUBSCRIPTION_CANCEL_REFUND_UNRESOLVED` 를 찍는다(확인 필요 목록). 쓴 몫은 낸 돈마다 자기가 덮는 구간으로 센다(기간 중에 올린 차액은 올린 날부터), 7일 철회는 앱 시간대의 날짜로 가른다(시작 날짜 + 7일의 밤까지).
- **`apps/sample`**: `KR` → `korea`(위약금 10%, 7일), 기본 나라 `KR`.

### 운영자의 막힌 구독 결제 닫기 (2026-10-12)

- `POST /admin/payments/orders/{id}/close` — 결제사가 끝내 답하지 않아 `CONFIRMING` 으로 남은 구독 결제 주문을 「결제 안 됨」으로 닫아 구독의 자리를 푼다. 닫기 전에 결제사에 한 번 더 물어 결제됐으면 닫지 않고 `PAID` 로 맞춘다. 새 오류 `PAYMENT.ORDER_NOT_CLOSABLE`(409). 새 V 파일 없음.

### 환불 요청을 금액 고쳐 승인 (2026-10-12)

- `POST /admin/payments/refunds/{id}/approve` 가 선택 본문 `{amount}` 를 받는다(없으면 지금처럼 요청 금액). 요청 금액 · 환불 가능액을 넘으면 결제사를 부르지 않고 `400 REFUND_AMOUNT_EXCEEDED`. 줄의 `amount` 는 승인 금액이 되고 처음 요청한 금액은 새 열 `payment_refunds.requested_amount`(`V20261012100000`, 두 방언, NULL = 고치지 않음)와 응답의 `requestedAmount` 로 남는다.

### 새 기능 (꺼진 채 시작) — 구독 플랜 변경 (2026-10-12)

- **`skeleton.payment.subscription.plan-change.enabled`(기본 false)**: 위 등급으로 바로 바꾸기 — `GET /subscriptions/{id}/change-preview` · `POST /subscriptions/{id}/change`. 켜는 앱이 `charge` 를 명시한다(`FULL_RESTART` 전액 결제 + 새 주기 · `PRORATED_DIFFERENCE` 남은 기간 차액만, 모듈 기본값 없음), `min-charge` 미만의 차액은 과금 없이 바꾼다. 결제(`SUBSCRIPTION_CHANGE` 주문)가 `PAID` 가 된 뒤에만 플랜이 바뀌고, 그 주문이 구독의 과금 주문 자리를 차지하므로 변경과 갱신이 겹쳐도 이중 과금이 없다. 새 V 파일 없음(1차의 `pending_plan_code` · `pending_amount` 사용).
- **구독 주문의 `dedupe_key` 가 기준 시각(`anchorAt`)을 담는다**(`sub:<id>:<anchor>:<기간>:<시도>`) — `FULL_RESTART` 가 기간 번호를 1부터 다시 세어도 옛 주기의 주문과 겹치지 않게. 1차를 이미 배포했다면 갱신이 나가 있는 그 순간의 주문 한 건만 옛 모양의 키를 가진다.

### 새 기능 (꺼진 채 시작) — 구독 · 자동결제 (2026-10-09)

- **`skeleton.payment.subscription.enabled`(기본 false = 지금과 같다)**: 결제 장부 위의 구독 — 카드 등록(토스 빌링키) + 첫 결제 → 「내 구독」 → 해지 예약(기간 끝에 종료) → 기간 끝 갱신 작업(거절되면 재시도, 다 쓰면 종료). 결제사의 스케줄러는 쓰지 않는다(토스는 스케줄링을 하지 않는다). 설계: `docs/superpowers/specs/2026-10-09-subscription-design.md`.
- **켜는 앱이 내는 것**: `SubscriptionPlans` 빈(플랜 · 금액 · 주기 · 등급 — 구독 금액의 유일한 출처) · 빌링 능력을 가진 결제사(`PaymentBillingGateway` — `payment-toss`) · 빌링키를 암호화할 `crypto` 키. 하나라도 없으면 **기동 실패**. 선택: `SubscriptionRenewalGuard`(기본 = 항상 허용) — 정지 · 삭제 유예 계정의 갱신 과금을 막는다.
- **돈이 새지 않게**: 갱신 과금은 주문 `dedupe_key` + 구독 줄 락 + 선점 → 호출 → 확정으로 한 번만 나가고, **모름이면 다시 보내지 않으며**(조회 작업이 끝낸다), 기간은 지급 고리(주문 줄 락 안)에서만 넘어간다. 해지 · 탈퇴 뒤 깨어난 갱신은 결제사를 부르지 않는다. 빌링키는 `crypto` 로 암호화해 저장하고 응답 · 로그 · `toString` 에 없다(끝난 구독은 결제사에서 지운 뒤 줄에서도 비운다).
- **`payment-toss`**: `PaymentBillingGateway` 구현(발급 · 승인 · 삭제) — 확정 거절 목록에 `NOT_FOUND_BILLING` · `INVALID_BILL_KEY_REQUEST` 가 더해졌다(24 → 26). 진짜 토스 테스트 키로 잰 것은 `docs/real-provider-setup.md` §11.7.
- **스키마**: `V20261009134223__payment_subscriptions.sql`(두 방언, 표 `payment_subscriptions` — 계정당 살아 있는 구독 하나 `active_key` 유니크, `migrations.lock` 갱신). 새 `PaymentOrderKind` 값은 없다(`SUBSCRIPTION_INITIAL` · `SUBSCRIPTION_RENEWAL` 은 원래 있었다). 새 검토 이유 `SUBSCRIPTION_STALE_CHARGE`(구독이 기다리는 과금이 아닌 구독 주문이 늦게 결제됨 — 운영자가 환불).
- **컴파일**: `payment` 가 `crypto` 에 의존한다(`autoIncludes`). `PaymentLedgerStore`/`PaymentLedgerTx` 에 구독 메서드가 더해졌다(자기 구현이 있는 앱은 따라 구현). `PaymentFulfillment` · `PaymentRefundApplier` · `PaymentAccountErasure` 의 생성자에 선택 인자 하나씩.
- **`apps/sample` 이 켠다**: 플랜 셋(Basic 3,900 · Standard 6,900 · Pro 9,900원, 주기 `skeleton.sample.subscription.period` — 기본 `P1M`, 로컬 `PT3M`), 환경변수 `SKELETON_PAYMENT_SUBSCRIPTION_ENABLED=true` + `SKELETON_CRYPTO_KEYS_MAIN`(base64 32바이트). 로컬 프로필은 토스를 켰을 때 함께 켠다. 갱신 가드는 `ACTIVE` 계정만 허용한다. **`CheerOrderListener` 는 이제 `itemType == cheer` 인 주문만 응원 기록으로 남긴다**(그 전에는 모든 주문에 남겼다).

### 변경

- **쓰기 때 이메일 방식: 주소 없는 계정이 소셜 수단을 연결 · 해제할 수 있다**: `required-when=WRITE` 의 고정 허용 목록에 `POST /account/identities/social/{provider}` · `DELETE /account/identities/{id}` 를 더했다. 다시 인증 · 마지막 수단 보호 · 정지 계정 거절 · 제공자당 하나는 그대로이고 비밀번호 만들기는 계속 막힌다. 로그인 직후 방식은 그대로다.

### 수정

- **외부 HTTP 완료 로그가 호출마다 한 줄**: 성공한 호출이 `External HTTP …` 줄을 두 번 쓰던 것을 고쳤다(호출은 원래 한 번이었다).
- **첫 이메일 등록의 "등록 시도" 안내**: 오래된 세션이 제공자 재확인을 거쳐 남이 쓰는 주소를 적었을 때도 그 주소의 주인에게 안내 메일이 간다(전에는 방금 로그인한 세션일 때만 갔다).

### 보안 수정

- **notification-websocket 인바운드 인가**: 클라이언트가 브로커 목적지로 보낸 `SEND` 와 알림 토픽·사용자 목적지 밖 `SUBSCRIBE` 를 이제 거절한다(기본값으로 막힘, 기존 설정 키 불변; `/app` 아래 `@MessageMapping` 은 그대로 — 인가는 앱 몫). 구독 접두사를 더하는 새 선택 키 `broker.extra-subscribe-destination-prefixes`. 프런트(`@skeleton/realtime`)는 `SEND` 를 쓰지 않아 영향 없음. 문서: [docs/notification-websocket.md](docs/notification-websocket.md).

### 새 기능 (꺼진 채 시작) — 로그인 아이디 (2026-10-09)

- **`skeleton.account.login-id.enabled`(기본 false = 지금과 같다)**: 이메일이 바뀌어도 안 바뀌는 **비공개** 로그인 아이디. 켜면 전원이 갖는다 — 이메일 가입은 가입 양식(`sign-up`·`verify-email` 의 `loginId`)에서, 소셜 · 매직 링크 · 켜기 전부터 있던 계정은 로그인 직후 게이트(`403 ACCOUNT.LOGIN_ID_REQUIRED`, `LoginIdRequiredInterceptor` 순서 `-110` → 이메일 → 약관)에서 `POST /account/login-id` 로 정한다(이메일이 없어도 된다). 로그인은 **아이디 또는 이메일**(`username` 에 `@` 가 없으면 아이디 — `auth` 모듈 · 토큰은 그대로), 못 바꾼다, 탈퇴해도 **다시 쓸 수 없다**. 규칙: 영문 · 숫자 · `.` `-` `_`, 4~20자(설정), 소문자로 저장(ASCII 만 접는다), 기호는 맨 앞 · 맨 뒤 · 연달아 불가, 영문 하나 이상, 30자(열 길이)를 넘으면 모양과 무관하게 `Size`. 새 경로 셋(꺼지면 등록되지 않는다): `POST /account/login-id/availability`(공개 · 늘 200 · `no-store` · IP 한도, `reason`·`code` 는 해당 없으면 키 자체가 없다) · `POST /account/login-id` · `POST /account/login-id/forgot`(아이디 찾기, 늘 202). 새 오류 코드 `ACCOUNT.LOGIN_ID_TAKEN`(409 — 예약어 · 살아 있는 · 탈퇴한 아이디 모두) · `LOGIN_ID_REQUIRED`(403) · `LOGIN_ID_ALREADY_SET`(409). 응답에 `loginId` 키(켠 앱에서만): `me` · `auth/methods`(`{minLength,maxLength}`) · 관리자 목록(`?loginId=` 정확히 일치). 계약: [docs/account-http-contract.md](docs/account-http-contract.md) FINAL-7 L1~L13, 설명 · 위협: [docs/accounts.md](docs/accounts.md) "로그인 아이디".
- **설계에서 일부러 정한 것**: ① 아이디 로그인의 한도 버킷은 **입력 방식마다 따로**(`loginId:<입력>` — 이메일 버킷과 합치면 이메일을 아는 사람이 `429` 시점으로 그 계정의 아이디를 맞힌다. 대가: 계정당 비밀번호 추측이 창마다 이메일 몫 + 아이디 몫) ② 정하기 한도(`claim-limit`)는 **계정별 + IP 별**이고 형식을 통과한 시도만 센다(정하기 → 버리기 → 재로그인으로 아이디를 영구히 태우는 것을 묶는다. 대가: 한 IP 뒤 사용자들이 한도를 같이 쓴다) ③ 탈퇴 뒤 재사용 금지는 원문을 지우고 **서버 비밀의 HMAC 해시**만 `account_used_login_ids` 에 남긴다(`used_at` 은 UTC 날짜로만 남아 가입한 날과 하루 단위로만 겹친다) ④ 아이디는 `me` · 아이디 찾기 메일 · 관리자 응답 **세 곳**에만 나간다(토큰 · 게시판 · 알림 · 이벤트에 없고, 로그에도 없다 — 단 로컬 편의 `LogOnlyMailTransport(showLinks=true)` 는 메일 본문을 찍으므로 아이디 찾기 메일의 아이디가 찍힌다). 로그인 실패 · 잠김 이벤트의 `detail.id` 는 아이디 입력이면 서버 비밀의 HMAC.
- **스키마**: `V20261008173435__account_login_id.sql`(두 방언: `accounts.login_id varchar(30)` 유니크 + 새 표 `account_used_login_ids(hash, used_at)` — `migrations.lock` 에 있음). 설정과 무관하게 생기고 값은 꺼진 동안 비어 있다. 탈퇴 익명화는 `login_id` 만 비우고 해시는 남긴다.
- **배포 선언에서 바꿀 것**: 아이디를 켠 앱은 보호 환경(`<P>_ENV=stage|prod`)에서 **`<P>_ACCOUNT_BLOCKS_SECRET` 이 없으면 기동 실패**한다(`AccountDeployGuard` — 재가입 차단 키와 같은 이름, 관리자 API 만 켠 앱은 지금처럼 경고). `deploy/app.yaml` 의 `secrets:` 에는 이미 있다([docs/deploy.md §11](docs/deploy.md)). 처음 정한 뒤 바꾸지 않는다. **개인정보 처리방침에 적을 것(앱의 몫)**: 탈퇴 뒤에도 아이디의 되돌릴 수 없는 해시가 재사용을 막으려고 기한 없이 남는다.
- **`apps/sample` 이 켰다**: 예약어 9개(`admin` … `notes`), 로컬 시드 아이디 `sample-user` · `sample-admin` · `sample-moderator`. 켜지 않는 앱(`apps/api` 스타터 포함)은 한 글자도 바뀌지 않는다 — 기존 시험이 무수정으로 통과한다.
- **컴파일**: `Account` 에 `loginId`(기본 null) · `AccountRepository` 에 `findByLoginId` · `loginIdUsed` · `claimLoginId`(기본 없음 — 자기 구현이 있는 앱은 더한다) · `insert(account, identities, loginIdHash = null)` · `search(…, loginId = null)` · `MeView` · `AdminAccountResponse` 에 `loginId`(켠 앱에서만 JSON 키), `MailKind.LOGIN_ID_REMINDER`(`AccountMailTemplates` 를 바꿔 끼운 앱은 `vars["loginId"]` 가 **없는** 경우도 처리해야 한다 — 아이디를 아직 안 정한 계정에게도 간다), `AccountEventType.LOGIN_ID_SET` · `LOGIN_ID_REMINDER_SENT`, `SeedAccount.loginId`. 내부 이름: `EmailRequiredRules.kt` → `GatePathRules.kt`(`typealias EmailRequiredRule` 유지). 꺼진 상태의 모양은 그대로다.
- **알려진 한계**: 아이디가 "있는지" 콕 집어 한 번 묻는 것은 막지 못한다(실시간 확인은 로그인 · 캡차 없이 답한다 — 사용자가 다른 곳에서 쓰는 핸들을 아이디로 정하면 이 서비스 가입 여부가 추정된다). 규칙은 나중에 넓힐 수 있어도 좁힐 수 없다.

### 이메일을 받는 시점 — `skeleton.account.email.required-when` (2026-10-09)

- **`email.required-when`(`SIGN_IN` | `WRITE`, 기본 `SIGN_IN` = 지금 동작과 한 글자도 다르지 않다)**: `required: true` 일 때 **언제 막는가.** `WRITE` 면 주소 없는 계정이 **읽기(`GET` · `HEAD` · `OPTIONS` 글자 그대로)는 전부 통과**하고 허용 목록 밖의 **변경 요청에서만** `403 ACCOUNT.EMAIL_REQUIRED` 를 받는다. 허용 목록은 지금 것 + 아이디 두 경로(아이디를 켰을 때) + `PATCH /account/me`(이 방식에서만) + 앱의 `email.extra-exclude-paths`. **결제는 열지 않는다**(기본이 "막힘"). 메서드 덮어쓰기 헤더 · `_method` 로 쓰기를 읽기로 속일 수 없다. `me` 에 새 키 **`emailRequiredToWrite`**(이 방식에서만 있고 주소가 없으면 `true`; `emailRequired` 는 늘 `false`). `required: false` 인데 `WRITE` 면 기동 실패. 문서: [docs/accounts.md](docs/accounts.md) "이메일을 받는 시점"(읽기 · 쓰기 표 · 모듈별로 열어 둘 경로), 계약 FINAL-7 E7~E12.
- **Behaviour change (apps/sample)**: **견본 앱은 `required-when: WRITE` 로 바뀌었다** — 소셜 계정이 로그인 직후가 아니라 쓰려 할 때 이메일을 등록한다. `email.extra-exclude-paths` 세 줄(알림 읽음 표시 둘, `POST /storage/presign-download`)은 [docs/sample.md](docs/sample.md). 이전 동작은 yml 에서 `required-when` 을 지우면 돌아온다(`EmailRequiredJourneyIntegrationTest` 가 이 방식을 계속 시험한다). 오래된 세션의 첫 이메일 등록은 규칙 그대로 제공자 재확인(`REAUTH_REQUIRED`)이라 쓰기 때 방식에서는 보통 길이다.
- **`POST /account/discard` 의 뜻**: 조건은 그대로이고 이름 · 설명이 "등록 미완료 계정" → **"이메일 없는 계정(아무것도 쓰지 못한 계정)"** 으로 바뀌었다. 아이디를 정한 계정도 버릴 수 있고 그 아이디는 다시 쓸 수 없다. (`DISCARD_NOT_ALLOWED` 의 기본 문구는 그대로.)
- **프런트가 할 일**: 로그인 직후 막은 `emailRequired === true` 일 때만. 쓰기의 `403` 은 등록 화면을 열고 끝나면 **같은 호출을 다시 보낸다**. `emailRequiredToWrite === true` 면 쓰기 화면에 들어서기 전에 알린다. 화면은 닫을 수 있다("나중에 하기").
- **이 게이트 밖**: WebSocket 은 경로와 무관하게 MVC 인터셉터가 걸리지 않는다 — 소켓으로 쓰기 메시지를 받는 앱은 그 핸들러에서 직접 확인한다. 상태를 바꾸는 `GET`(스켈레톤에는 게시글 상세의 조회수 하나)은 읽기로 본다.

### 새 기능 — 결제 장부 (payment · payment-jdbc · payment-toss, 견본 「응원하기」)

- **payment · payment-toss 결제 장부 R-BE 리뷰 2회차 — 작은 것들** (동작 보강): ① 모드가 다른 `PENDING` 에는 `sync` · 웹훅도 `MODE_MISMATCH` 를 찍지 않는다(선점한 적 없다 — `sync` 는 409 만, 웹훅은 줄만 닫음); 만료가 `PENDING` 을 닫을 때 그 줄의 `MODE_MISMATCH` 는 비운다. ② 결제사가 「받았다」고 답한 적이 있는(`AMOUNT_MISMATCH` · `ORDER_MISMATCH`) `PENDING` 은 모드가 달라도 만료가 닫지 않고 작업이 죽는다. ③ 결제사 빈이 없거나 꺼진 결제사의 `PENDING` 은 마감이 지나면 만료 작업이 조회 없이 `EXPIRED` 로 닫는다(마감 전이면 재시도, `CONFIRMING` 은 그대로); `PaymentCheckoutGateway` 에 「서버 승인 없이 돈이 움직이지 않는다」 계약을 적었다. ④ 토스의 주인 경보 `PAYMENT_PROVIDER_CREDENTIALS_REJECTED` 는 401 계열 두 코드(`INVALID_API_KEY` · `UNAUTHORIZED_KEY`)로 줄었다 — `FORBIDDEN_REQUEST` 는 분류(확정 거절)만 그대로. ⑤ `TossPaymentProperties.toString()` 이 `baseUrl` 값을 찍지 않는다(기본값인지만).
- **payment · payment-toss 결제 장부 R-BE 리뷰 1회차 ② — 작은 것들** (동작 보강, additive): ① 토스의 인증 계열 거절(`INVALID_API_KEY` · `UNAUTHORIZED_KEY` · `FORBIDDEN_REQUEST`)은 분류(확정 실패)는 그대로 두고 주인 경보 `PAYMENT_PROVIDER_CREDENTIALS_REJECTED` 를 낸다 — 새 `PaymentProviderCredentialAlert`(payment) + `alert` 연동 빈(장부 + `alert` 가 있을 때, 결제사 id 만 싣고 한 시간에 한 번으로 접힌다), 토스 변환기·공급자는 선택 인자로 받는다(기본 `NONE`). ② `TossPaymentProperties.toString()` 이 시크릿 키를 찍지 않는다. ③ 환불 전 확인이 결제사가 「받지 않았다」고 답한 스냅샷(`IN_PROGRESS` · `FAILED` · `EXPIRED`)도 조회가 없을 때와 같은 길로 막는다. ④ 작업 워커가 꺼진 채 장부가 켜져 있으면 환경과 무관하게 시작 때 경고 한 줄(`TossKeyGuard`, 막지는 않는다).
- **payment 결제 장부 R-BE 리뷰 1회차 ① — 꺼진 단일 결제사, 모드가 바뀐 뒤의 옛 주문** (동작 보강, 응답 모양 변경 없음): ① 결제사가 하나뿐이고 꺼져 있으면(`providers.<id>.enabled=false`) `GET /config` 가 `available:false`, 주문 만들기가 `503` 이다 — 라우터의 단일 결제사 지름길은 그대로 두고 결제창을 여는 쪽이 승인과 같은 문(`router.gateway`)으로 한 번 더 확인한다. ② 모드가 다른 **`PENDING`** 주문(승인을 선점한 적이 없어 돈이 움직였을 수 없다)은 만료 작업이 마감 뒤에 `MODE_MISMATCH` 표시 · 경보 · 결제사 조회 없이 `EXPIRED` 로 닫는다(마감 전이면 작업이 다시 온다). 모드가 다른 `CONFIRMING` 은 지금처럼 표시한다. ③ 운영자 `sync` 는 **끝난 주문**(`FAILED` · `EXPIRED` · `CANCELED`, 열린 환불 줄이 없는 `REFUNDED`)에 `MODE_MISMATCH` 를 찍지 않고 `409` 만 낸다. 알려진 한계 절 추가(`docs/modules/payment.md`).
- **payment 결제 장부 B1 — 결제사 능력 인터페이스** (additive, 호환): `PaymentGateway`(`providerId` · 통화 · 국가 · `mode`) 아래 `PaymentConfirmGateway` · `PaymentRefundGateway` · `PaymentLookupGateway` · `PaymentCheckoutGateway` · `PaymentWebhookGateway` 로 능력을 쪼갰고 `PaymentProvider` 는 그 합(+`cancel`)이라 기존 구현은 고치지 않고 컴파일된다(단 구현 클래스에 이미 다른 타입의 `mode` 멤버가 있으면 `PaymentGateway.mode` 와 충돌한다). `PaymentProviderRouter` 는 `List<PaymentGateway>` 를 받고 `gateway(providerId, 능력)` 이 능력이 없으면 `PAYMENT.CAPABILITY_UNSUPPORTED`(400). `PaymentOperationResult.remaining`(기본 null), `PaymentFailures.outcomeOf`(**결제사 모듈이 `PaymentProviderError.definitive=true` 로 명시한 4xx 거절만** `DEFINITIVE`, 그 밖 — 타임아웃 · 네트워크 · 5xx · 표시 없는 4xx · 해석 불가 · 헷갈림 — 은 전부 `UNKNOWN`; `definitive` 는 끝자리 기본값 false 라 기존 생성자 호출은 그대로 컴파일되고 `retryable` 의 뜻과 사용처는 그대로다). 라우터는 후보를 **능력으로 먼저 거른 뒤** 라우팅하고(`resolve(provider, amount, country, 능력)` 으로 id 없이 능력별 라우팅), `PaymentCard.last4` 는 형식이 틀리면 null · `WebhookEnvelope.toString` 은 원문을 찍지 않고 · `WebhookDelivery.headers` 는 소문자로 정규화 · 예외 메시지는 결제사 id 를 싣지 않는 고정 문장 · `PaymentAmount.sameAs` · 웹훅 거절용 `PaymentWebhookRejectedException`(`PAYMENT.WEBHOOK_REJECTED`, 400). 설계: `docs/superpowers/specs/2026-10-08-payment-ledger-design.md` §4.1.
- **payment-toss 결제 장부 B2 — 조회 · 환불 결과 · 결제창 값 · 키 가드** (additive + 결함 수정): `TossPaymentProvider` 가 승인 · 환불에 더해 `PaymentLookupGateway`(결제 키 · 주문 번호 조회, `404 NOT_FOUND_PAYMENT` → null, 상태 대응표, `balanceAmount` · `cancels[]`(`DONE` 만) → 환불 목록, 카드사 코드 + 끝 네 글자) · `PaymentCheckoutGateway`(`TOSS_PAYMENT_WINDOW`, 클라이언트 키, `testMode`) · `PaymentWebhookGateway`(`signed=false`, 결제 키 · 주문 번호만) 를 한 빈으로 구현하고 `mode` 를 시크릿 키 접두사로 낸다. 새 설정 `skeleton.payment-toss.client-key` · `lookup-path` · `lookup-by-order-path` · `lookup-timeout`(10s) · `allow-test-keys-in-protected-env`, 별칭 `TOSS_PAYMENTS_CLIENT_KEY`(워크벤치). 새 `DeployGuard` `payment-toss`(`TossKeyGuard`): 키 모드 · 종류 불일치 · 결제위젯 키 · 로컬의 실결제 키 · 보호 환경의 테스트 키(허락 스위치 없으면)는 기동 실패, 장부가 있을 때의 클라이언트 키 없음 · 워커 꺼짐 · 짧은 응답 제한은 경고(메시지에 키 값 · 접두사 뒤 글자 없음).
  - **결함 수정**: `refund` 가 응답 상태를 보지 않고 늘 `REFUNDED` 를 돌려주던 것 → 응답 상태로 정한다(`CANCELED`/`PARTIAL_CANCELED` → `REFUNDED`, 진행 중 → `PENDING`, `ABORTED`/`EXPIRED` → `FAILED`, `DONE`·그 밖 → `UNKNOWN`). 결과에 `remaining`(`balanceAmount`) · `providerOperationId`(취소 거래 키) · 환불 금액이 실린다. 승인의 `Idempotency-Key` 는 호출자가 안 주면 주문 번호로 채운다.
  - **Behaviour change (개인정보)**: 오류 변환기가 응답 **본문을 예외에 싣지 않는다** — `PaymentProviderError.message` · `rawBody` 는 늘 null, 코드(`[A-Z0-9_]`)와 추적 번호만. 확정 거절은 **허용 목록**(`TossPaymentErrorMapper.DEFINITIVE_CODES` — 토스 오류 코드 문서에서 돈이 움직이지 않았음이 분명한 거절 · 인증 · 취소 불가 코드)만 `definitive=true` 이고 나머지(`ALREADY_*` · `IDEMPOTENT_REQUEST_PROCESSING` · `PROVIDER_ERROR` · 목록에 없는 코드 포함)는 모름이다. `retryable` 은 429 · 5xx · 일시 오류 코드(원래 뜻). 웹훅 `parse` 는 읽을 수 없거나 결제 이벤트가 아닌 본문에 `IllegalArgumentException` 대신 `PaymentWebhookRejectedException` 을 던진다. 읽을 수 없는 응답(깨진 JSON · 모르는 상태)은 원인 없이 `UNREADABLE_RESPONSE`(모름)로 던진다.
  - **Behaviour change**: `enabled=true` 인데 시크릿 키가 비면 기동 실패가 아니라 제공자 빈만 만들지 않는다(문서가 늘 그렇게 적었다) + 가드 경고. **보호 환경(`skeleton.env=stage|prod`)에서는 기동 실패**(리뷰 반영 — 비밀을 빠뜨린 배포가 정상으로 뜨지 않게).
  - **리뷰 반영(B2)**: 결제 키 · 주문 번호는 모양을 확인한 뒤에만 결제사를 부른다(틀리면 400 `TossIdentifierRejectedException`) · 조회의 오류는 확정으로 표시하지 않는다 · 환불 결과는 `cancels[]` 에서 결제의 `lastTransactionKey` 와 거래 키가 같은 항목으로 찾고 못 찾으면 모름 · 승인 결과는 응답의 키 · 총액 · 통화만 쓴다 · 결제창은 `ck` 모양의 같은 모드 키만 내려준다 · 환불의 `NOT_CANCELABLE_AMOUNT` · `NOT_CANCELABLE_PAYMENT` · `EXCEED_CANCEL_LIMIT` 는 확정이 아니다 · 결제창 `attributes` 에서 `customerKey` 제거(SDK 상수) · 웹훅 이벤트 이름은 소문자 · 점도 받아 `unsupported` 로 돌린다.
  - 시험: 가짜 토스 HTTP 서버(JDK `HttpServer`, 시험 소스) — Basic 인증 · `Idempotency-Key` · 본문 · 경로 · 지연 · 5xx · 깨진 JSON · 연결 끊기, 심은 이름 · 이메일 · 전화 · 전체 카드 번호가 결과 · 예외 · 로그에 없음(`TossPlantedValuesTest`), `TossKeyGuardTest`. 문서: `docs/modules/payment-toss.md`.
- **payment 결제 장부 B3 — 주문** (additive; `PaymentLedgerStore` 빈이 없으면 `payment` 는 이전과 한 글자도 다르지 않다): 새 포트 `PaymentLedgerStore`(트랜잭션 열기 · 주문 줄 잠그기 · 이력 — 잠그지 않은 줄의 쓰기를 거절한다) · `PaymentTasks`(지연 작업 넣기, 부르는 쪽 트랜잭션에 참여) · `PaymentTaskRunner`/`PaymentTaskHandler`(작업 종류별 처리 — 큐 어댑터가 부른다; 재시도해도 소용없는 것은 `PaymentTaskPermanentException`) 와 앱 계약 `PaymentCatalog`(금액의 유일한 출처) · `PaymentOrderListener`(지급 · 회수) · `PaymentOperatorPolicy` · `PaymentReviewNotifier`. 주문 만들기(`Idempotency-Key` → `dedupe_key`)·승인 **선점(커밋) → 호출(락 밖) → 확정(커밋)**(요청 금액은 비교만 하고 결제사에는 줄의 금액 + 주문 id 멱등 키, 모름은 아무것도 바꾸지 않고 `CONFIRMING`, 모드 불일치 거절)·그만둠·`PaymentConvergence.converge` 한 곳(금액 · 주문 · 모드 대조, 닫힌 주문은 결제사 조회 증거로만 `PAID`, `PAID` 이후는 늦은 실패로 되돌리지 않음, 환불 맞추기는 `PaymentRefundConvergence` 자리)·뒷일 작업 `payment-order-expire`/`-reconcile`/`-fulfil`·지급(주문 줄 락 안에서 한 번)·"확인 필요" 표시(`alert` 가 있으면 `PAYMENT_REVIEW_NEEDED`, 주문 id 만 싣는다; `src/noOptionalTest` 가 `alert` 없이도 도는 것을 증명). 설정 `skeleton.payment.checkout-ttl` · `reconcile.first-delay` · `reconcile.max-attempts`, 오류 코드 `PAYMENT.ORDER_NOT_FOUND` · `ITEM_NOT_PURCHASABLE` · `IDEMPOTENCY_CONFLICT` · `AMOUNT_MISMATCH` · `ORDER_NOT_PAYABLE` · `MODE_MISMATCH` · `DECLINED` · `UNAVAILABLE`. 시험 대역은 `testFixtures`(`ScriptedGateway` · 메모리 저장소/작업 · `PaymentLedgerStoreContract` — 저장소 구현이 같은 계약을 상속한다). 설계: `docs/superpowers/specs/2026-10-08-payment-ledger-design.md` §3 · §6.
- **payment-jdbc 결제 장부 B4 — 저장소 · 표 · 작업 어댑터** (새 모듈, additive; `payment-jdbc` 를 끼우지 않으면 `payment` 는 이전과 같다): `PaymentLedgerStore` · `PaymentTasks` 를 JDBC(PostgreSQL · MySQL)로 구현한다. 마이그레이션 `V20261009124513__payment_ledger`(두 방언)이 **표 네 개를 한 번에** 만든다 — `payment_orders`(`check` 제약 포함: 금액 ≥ 0 · 환불 합 ≤ `coalesce(paid_amount, amount)`) · `payment_refunds` · `payment_events` · `payment_webhook_events`(환불 · 웹훅 표는 뒤 단계가 쓴다). 지워지는 개인정보 칸은 `card_issuer` · `card_last4` 둘뿐. 락은 주문 줄 하나(`select … for update` 로 잠그고 새 잠금 읽기로 판단), 한 트랜잭션에 주문 하나, 유니크는 DB 가 가른다. 작업은 `job-queue-jdbc` 에 싣는다 — 장부와 같은 연결이라 롤백되면 작업 줄도 사라지고, 장부 트랜잭션 밖에서 넣으면 던진다; `PaymentTaskHandler` 빈마다 `JobHandler` 가 빈 정의로 등록돼 앱이 더한 처리기도 따라온다(처리기 없는 종류가 있으면 시작이 멈춘다); `PaymentTaskPermanentException` → `PermanentJobFailureException`. 자동설정 `dev.sumin.skeleton.payment.jdbc.PaymentJdbcAutoConfiguration`(이름은 `payment` 의 `afterName` 이 가리킨다). MySQL 판은 결제사가 준 값 · 우리 키 열이 `utf8mb4_bin`. 시험: `PaymentLedgerStoreContract`(메모리 대역과 같은 계약) · 16 스레드 유니크 경합 · `check` 제약 · 열 분류 · 심은 값 스캔 · 작업 넣기 롤백 · 서비스 경주(진짜 락) · `review_reason` 실행 계획 — `postgresTest` · `mysqlTest`. 카탈로그 항목 `payment-jdbc` · 모듈 문서 · `new-project.sh`(`payment` 만 고르면 안내) · `persistence-jooq` 의 코드 생성 증명이 이 마이그레이션도 읽는다.
- **payment 결제 장부 B5 — 환불** (additive): `PaymentRefunds` — 본인은 **요청만**(사유 코드 `CUSTOMER_REQUEST` · `DUPLICATE` · `NOT_DELIVERED`, 자유 문장 없음)·거둠, 운영자는 승인 · 거절 · 바로 환불(origin `OPERATOR`) · 「결제사와 맞추기」. 돈 길은 **환불 전 확인(조회 → 장부 맞추기) → 선점(`PENDING`, 커밋; 결제사 멱등 키 = 환불 줄 id) → 호출(락 밖) → 확정**이고, 환불 전 확인이 실패하면 보내지 않는다(`PaymentRefundNotSentException`). 모름이면 **다시 보내지 않고** `settle-delay` 뒤 조회 작업이 정산한다(이뤄졌으면 한 번만 `SUCCEEDED`, 아니면 `FAILED(NOT_APPLIED)` 로 닫아 다시 환불할 수 있게). 결제사 결과의 금액 · 남은 금액 · 거래 키를 줄과 대조해 어긋나면 성공으로 올리지 않고 `REFUND_MISMATCH`. 주문당 열린 환불 하나(`open_key`), 락 안에서 `총액 - 환불 - 열린 환불` 과 견줘 초과 금지. `LedgerRefundConvergence`(`PaymentConvergence` 의 환불 쪽): 결제사 관리 화면의 취소는 `origin=PROVIDER` 줄 하나로(두 번 맞춰도 한 줄), 낡은 스냅샷은 남은 금액 대조에서 뺀다. 회수 `payment-refund-apply`: `onRefunded` 는 주문 줄 락 안에서 한 번, 던져도 돈의 상태는 그대로이고 재시도 — **지급 전 전액 환불된 주문은 `onPaid` 를 건너뛰고(`fulfilled_at` 비어 있음) `onRefunded` 만, 일부 환불이면 지급한 뒤 회수해 `onRefunded` 가 `onPaid` 보다 앞서지 않는다.** 설정 `skeleton.payment.refund.requests-enabled` · `settle-delay`, 오류 코드 `PAYMENT.REFUND_NOT_FOUND` · `REFUND_NOT_ALLOWED` · `REFUND_IN_PROGRESS` · `REFUND_AMOUNT_EXCEEDED` · `REFUND_DECLINED`(`PaymentRefundGateway.refundDeclineCategory` → `data.category`; 토스는 일부 환불 불가 · 환불 기간 지남을 분류). 저장소 포트에 환불 줄 메서드를 더했고(메모리 대역 · 계약 시험 · JDBC 같이) V 파일은 그대로다. 시험: 환불 전이표 · 입구 × 상태 매트릭스 · 정산 · 맞추기 · 회수 순서, 두 방언 `RefundConcurrencyDbTest`(운영자 둘 · 같은 키 열여섯 · 환불 ↔ 승인 ↔ 맞추기 ↔ 정산 경주).
- **payment-jdbc 결제 장부 B4 리뷰 반영 — 마이그레이션 `V20261009124513__payment_ledger` 를 한 번 고쳐 다시 잠갔다** (`perl scripts/migrations-lock.pl --rewrite`; 이 브랜치는 아직 어디에도 나가지 않았다 — 배포된 적 없는 파일이라 `docs/schema-management.md` 의 예외 줄을 쓴다. 이미 이 파일로 migrate 한 개인 DB 가 있으면 Flyway 가 체크섬 불일치를 말한다 → 그 DB 를 새로 만든다): 운영자 기본 목록을 받치는 `idx_payment_orders_created (created_at, id)` 추가 · 커서 목록 인덱스 셋(`idx_payment_orders_review` · `idx_payment_refunds_status` · `idx_payment_webhook_events_status`)에 `id` 꼬리 · 이름 없던 유니크 셋에 이름(`uq_payment_orders_dedupe` · `uq_payment_refunds_open` · `uq_payment_refunds_dedupe`, 두 방언 같다) · MySQL `payment_refunds.requested_by` · `decided_by` · `payment_events.actor_id` 도 `utf8mb4_bin`(주문의 `account_id` 와 같게) · `checkout_expires_at` 은 `not null` 그대로(주석: 2단계의 구독 갱신 주문은 만든 시각을 채운다). 그 밖의 DDL 은 그대로. 시험: `PaymentSchemaDbTest` 가 인덱스 · 유니크를 이름 → 열 구성(순서까지)으로 단정하고 이름 없는 인덱스가 남지 않음을 본다, `PaymentIndexPlanDbTest` 는 MySQL 에서 `explain` 의 `key` 열(실제로 고른 인덱스)을 읽고 운영자 기본 목록이 `idx_payment_orders_created` 를 타는지 더한다. **B4 리뷰 2회차에서 같은 파일을 한 번 더 `--rewrite`**: MySQL `payment_orders.origin_ref` 도 `utf8mb4_bin`(2단계 구독 기본키와의 조인 대비; 머리말의 이진 정렬 열 목록에 더함 · `PaymentSchemaDbTest` 의 이진 정렬 열 집합에 `payment_orders.origin_ref`), 두 방언의 `review_reason` 주석 이유 목록에 `FULFILMENT_UNRESOLVED` · `REFUND_APPLY_UNRESOLVED`(와 이미 쓰이던 `ORDER_MISMATCH`)를 적고 "돈 쪽 이유가 지급 쪽 이유를 덮어쓴다"를 덧붙임, 두 방언 머리말에 `TOMBSTONE` 이 그 계정이 산 주문의 줄에서만 계정 id 를 바꾼다는 주석 한 줄. 그 밖의 DDL 은 한 글자도 같다. **B4 리뷰 3회차에서 한 번 더 `--rewrite`(주석만, DDL 은 한 글자도 바뀌지 않았다)**: 두 방언의 `payment_events.actor_id` · `payment_refunds.requested_by` · `decided_by` 줄 주석을 머리말과 맞췄다 — `TOMBSTONE` 은 그 계정이 산 주문의 줄 · 이력에서만 바뀌고, 운영자로서 남긴 값은 탈퇴로 바뀌지 않는다.
  - **죽은 작업의 고리** (additive): `PaymentTaskHandler.onDead(run)` · `PaymentTaskRunner.onDead(run)` 이 기본 빈 구현으로 생겼고(앱이 만든 처리기 · 러너는 그대로 컴파일된다), `payment-jdbc` 의 `PaymentJobDeadListener`(`JobDeadListener` 빈)가 큐가 작업을 DEAD 로 만드는 모든 길(멈춤 복구 포함)에서 우리 작업이면 이 고리를 부른다. 조회 작업은 아직 `CONFIRMING` 이고 표시가 없는 줄에 `CONFIRM_UNRESOLVED`, 환불 정산 작업은 환불이 `PENDING` 인 주문에 `REFUND_MISMATCH` 를 찍는다(두 번 불려도 한 번). 만료 · 지급 · 회수 작업은 빈 구현(이유는 KDoc). 앱이 같은 종류의 `JobHandler` 를 직접 두면 시작이 멈춘다(워커가 말없이 하나를 고르던 것). 시험: `PaymentTaskDeadHookTest`(메모리), `PaymentDeadJobDbTest`(두 방언 — 멈춤 복구 · 마지막 시도의 DB 오류 · 두 번 불림 · 끝난 줄 · 남의 작업 · 고리가 던짐).
  - **바깥 트랜잭션 경로 시험 + "한 트랜잭션 한 주문"의 범위** (시험 · 문서, 동작 변경 없음): 앱이 연 `TransactionTemplate` 안에서 `hasOpenTransaction()` 이 참이고 승인 · 환불이 결제사를 부르기 전에 던지며, 바깥 롤백이 주문 줄 · 이력 · 작업 줄을 함께 지우고, 한-주문 규칙은 **가장 바깥 `inTransaction` 블록 단위**(물리 트랜잭션이 아님 — 바깥에 합류해 블록을 여러 번 열면 블록마다 다른 주문을 잠글 수 있고 락은 바깥이 끝날 때 풀린다; 락 순서는 호출자의 몫)임을 클래스 주석과 `JdbcOuterTransactionDbTest` 로 못 박았다.
  - **고친 것(작은 것)**: `inTransaction` 이 검사 예외를 `UndeclaredThrowableException` 으로 싸 던지던 것 → 포트 계약대로 그대로 다시 던진다(계약 시험 추가) · PostgreSQL 주문 넣기가 `on conflict (dedupe_key)` 로 좁아져 결제 키 충돌이 "dedupe 키가 있다"로 삼켜지지 않는다 · 열 분류에서 `order_name` 은 `CODE` 가 아니라 `LABEL`(앱이 정하는 문장) · 심은 값 스캔이 16진수로 나올 수 없는 조각만 심는다 · 샘플 `MigrationUpgradeIntegrationTest` 의 기대치를 "잠금 수 - 1" 에서 **잠금 줄과 클래스패스에 보이는 V 파일 이름의 교집합**으로 바꿨다(샘플에 없는 저장 모듈이 생길 때마다 깨지던 것).
- **payment 결제 장부 B5 리뷰 반영 — 환불의 돈 길** (동작 보강, 공개 API 는 additive): ① `NOT_APPLIED` 판정이 `settle-delay` 를 **스냅샷을 얻은 시각**(`ConvergeContext.snapshotAt`, 없으면 지금)으로 잰다 — 조회를 먼저 하고 락을 기다린 뒤 판정해도 보내기 전의 낡은 스냅샷으로 "안 나갔다"고 닫지 않는다(닫으면 다시 눌러 이중 환불). 새 기동 가드: 장부가 있는데 `skeleton.payment.refund.settle-delay` 가 결제사 응답 제한(`skeleton.http.clients.payment-toss.response-timeout`)보다 길지 않으면 기동 실패(`first-delay` 가드와 같은 자리, `TossKeyGuard`); 두 지연 모두 문자열 키가 아니라 묶인 `PaymentProperties` 에서 읽는다. ② 환불됨 응답이 도착했는데 줄이 이미 `PENDING` 이 아니고 응답의 거래 키를 장부가 모르면(다른 길이 먼저 `NOT_APPLIED` 로 닫았다 · 같은 금액의 콘솔 취소가 이 줄을 가져갔다) 버리지 않는다 — 이력(`LATE_RESULT`) · 로그, 결제사 취소 목록으로 `converge`, 끝에 `REFUND_MISMATCH`. ③ `REFUND_MISMATCH` 자동 해제는 사람이 누른 「결제사와 맞추기」(`SYNC`)이거나 그 주문에 `PENDING` 환불 줄이 없을 때만; 결제사가 요청과 다른 금액을 취소한 표시는 줄의 `failure_code=RESULT_MISMATCH` 로 남아 `SYNC` 로만 풀리고 그 줄은 자동으로 `NOT_APPLIED` 로 닫지 않는다. ④ 결제사가 "처리 중"이라 답한 환불은 줄의 `failure_code=PROVIDER_PENDING`(이력 `provider_code` 도 같음)으로 남기고 `NOT_APPLIED` 로 닫지 않는다 — 정산 작업이 재시도하다 마지막 시도(와 죽은 작업)에 `REFUND_MISMATCH`; 나중에 조회에 보이면 한 번만 `SUCCEEDED`(그때 접수 표시는 지워진다). ⑤ `REFUND_MISMATCH` 가 있는 주문(이미 있거나 환불 전 확인이 방금 찍음)에는 환불을 보내지 않는다 — `PaymentRefundNotAllowedException`(409), 승인이면 요청은 `REQUESTED` 그대로, 먼저 「결제사와 맞추기」. ⑥ 응답 경로도 `fits`(합이 결제액을 넘는 성공은 올리지 않고 `RESULT_MISMATCH`), 조회 경로의 거래 키는 응답 경로와 같은 `LedgerValues.code`(앞뒤 공백은 떼고 식별자 모양이 아니면 버림)·같은 키 하나·금액 0 은 버리고 로그 한 줄(값 없음). ⑦ 주문이 전액 환불되면(콘솔 취소 등) 열려 있던 본인의 `REQUESTED` 줄은 `WITHDRAWN` + 이유 `ORDER_REFUNDED`(이력 `REFUND_WITHDRAWN`, 행위자 시스템)로 닫힌다. 문서: `PaymentOrderListener` KDoc(지급한 적 없는 주문에도 `onRefunded` 가 온다), 이력 `provider_code` 에 우리 코드가 들어간다는 것, `docs/config/modules/payment.yml` 의 `settle-delay`. 시험: `RefundSettlementTimingTest` · `RefundLateResultTest` · `RefundReviewFlagTest` · `RefundProviderPendingTest` · `RefundConvergenceInputTest` · `TossKeyGuardTest`/`TossPaymentWiringTest`(가드) · 두 방언 `RefundConcurrencyDbTest`(같은 요청 열여섯 스레드 승인 · 같은 결제사 취소 열여섯 번 맞추기).
- **payment 결제 장부 B6 — 웹훅 수신함** (additive; `PaymentLedgerStore` 빈이 없으면 수신함 · 처리기 · 경로 · 공개 경로 · 가드가 하나도 등록되지 않는다 — `payment` 는 이전과 한 글자도 다르지 않다. `payment` 가 `spring-boot-starter-webmvc` 에 의존하게 됐다): 웹훅은 **신호일 뿐이고 사실은 늘 결제사 조회에서 온다** — 본문의 상태 · 금액은 어디에도 쓰지 않고, 결제 키 · 주문 번호만 꺼내(결제사 모듈의 `PaymentWebhookGateway.parse`) 모르는 주문은 저장하지 않고 `200`. `POST <skeleton.payment.http.base-path>/webhooks/{provider}` · `…/{provider}/{token}` (공개 경로 — `PublicEndpointContributor`, POST 두 모양뿐): `200`(받았다 · 중복 · 모르는 주문 · 다루지 않는 이벤트 — 구별하지 않는다) · `404 PAYMENT.WEBHOOK_NOT_FOUND`(모르는 결제사 · 웹훅 능력이 없는 결제사 · 비밀 조각이 틀리거나 없음 — 같은 응답) · `401 PAYMENT.WEBHOOK_REJECTED`(진위 거절 · 읽을 수 없는 본문; 이 코드의 상태가 400 → 401) · `413 PAYMENT.WEBHOOK_TOO_LARGE`(주소가 맞은 요청만) · `429`(호출자 IP 마다, 주소 확인 전에 센다). **서명 없는 결제사(토스의 결제 이벤트)는 주소의 비밀 조각이 맞아야 하고(상수 시간 비교), 설정된 조각이 비어 있으면 그 경로는 늘 404 다.** 수신은 DB 쓰기 한 번 — 줄(`(provider, event_key)` 한 줄, `deliveries` 가 올라간다)과 처리 작업 `payment-webhook` 을 **한 트랜잭션**에 넣고 바로 `200`; 처리 작업(`PaymentWebhookTaskHandler`)이 결제사에 조회해 `converge(source=WEBHOOK)` 한다(조회 시작 시각을 `snapshotAt` 으로 넘기고, `PENDING` 환불 줄은 `NOT_APPLIED` 로 닫지 않는다 — 그건 환불 정산의 일). **재전송 우회**: 이미 있는 줄이 `FAILED` · `DEAD` 면(재전송 상한 안에서만 — 아래 2회차 ②) 대기 · 시도 예산을 건너뛰고 새 작업을 바로 넣는다(`RECEIVED` 는 작업이 이미 기다리는 중이라 전달 수만 올리고, 끝난 `PROCESSED` · `IGNORED` 는 아무것도 안 한다). 죽은 작업은 `onDead` 로 줄을 `DEAD` 로, 실패 사유(`last_error`)는 **우리 코드만**(`LOOKUP_UNAVAILABLE` · `MODE_MISMATCH` …). 수신함은 본문 원문을 저장하지 않는다(토스는 `payload` NULL, 본문 해시만). 운영자 입구(HTTP 는 B7): `PaymentWebhookInbox.retry(id)`(없는 id → `PaymentWebhookEventNotFoundException`, `PROCESSED` 면 줄 그대로, 그 밖(`RECEIVED` 포함 — 아래 2회차 ②)은 줄을 `RECEIVED` 로 두고 새 작업을 바로 넣은 뒤 줄을 돌려줌) · `list(status, before, size)`(최신순 커서). 포트 `PaymentLedgerStore` 에 `findOrderByProviderPayment` · `findWebhookEvent` · `listWebhookEvents`, 트랜잭션에 `recordWebhookDelivery` · `lockWebhookEvent` · `updateWebhookEvent`(락 순서: 주문 → 수신함 줄). **가드**(`DeployGuard` `payment`): 서명 없는 결제사의 웹훅이 있는데 `webhook.path-token` 이 비었거나 약하면(24자 미만 · 주소에 못 쓰는 글자 · 서로 다른 글자 8개 미만) 보호 환경에서 기동 실패, 그 밖에서는 경고(메시지에 값 없음). 설정 `skeleton.payment.webhook.{enabled,path-token,max-body-bytes,rate-limit.{capacity,window}}` · `skeleton.payment.http.base-path`. 토스 이벤트 키(`tosspayments-webhook-transmission-id`)와 본문 모양은 **가정이다 — B9 실측 대상**(KDoc · `docs/modules/payment-toss.md` 「검증 기록」). 설계: `docs/superpowers/specs/2026-10-08-payment-ledger-design.md` §3 · §6.5 · §9.3.
- **payment 결제 장부 B4 · B5 리뷰 2회차 반영 — 검토 이유의 우선순위, 접수된 환불의 출구, 죽은 지급 · 회수 작업** (동작 보강, 공개 API 는 additive; 시험은 메모리 + PostgreSQL · MySQL): ① `PaymentReviewReason` 에 `FULFILMENT_UNRESOLVED`(지급 작업이 죽었는데 주문이 미지급) · `REFUND_APPLY_UNRESOLVED`(회수 작업이 죽었는데 `SUCCEEDED` 환불이 미회수) — 칸이 하나라 **돈 쪽 이유가 지급 쪽 이유를 덮어쓰고 반대는 안 되며** 같은 급은 먼저 찍힌 것이 남는다(덮으면 이력 `REPLACED_<앞선 이유>` + 경보 다시). `OrderFulfilTaskHandler` · `RefundApplyTaskHandler` 의 생성자에 `store` · `convergence` 가 더해졌다(빈 조립은 그대로) ② 운영자의 `sync` 는 맞추기 전부터 미지급이던 `PAID` 계열 주문에 지급 작업을, 미회수 `SUCCEEDED` 환불에 회수 작업을 **한 번씩** 다시 넣고 두 지급 쪽 이유를 푼다(이력 `<이유>_CLEARED`) · `MODE_MISMATCH` 는 지금 모드가 주문의 모드와 같으면 푼다 ③ 접수된(`PROVIDER_PENDING`) 환불 줄이 `PENDING` 으로 남아 있으면 `sync` 도 `REFUND_MISMATCH` 를 풀지 않는다; 출구는 새 설정 `skeleton.payment.refund.provider-pending-timeout`(기본 24시간, 양수) — 보낸 지 그 시간이 지났고 조회에 여전히 안 보이면 **사람이 누른 `sync` 만** `NOT_APPLIED` 로 닫는다(이력 `PROVIDER_PENDING_EXPIRED`; 정산 작업은 닫지 않는다) ④ 환불 전 확인의 "보내지 않는다"는 칸이 아니라 맞춘 뒤의 숫자(결제사 남은 금액 대 장부 남은 금액)로 가른다 — 다른 이유가 칸을 차지한 주문에서도 불일치면 결제사 환불 호출이 0 ⑤ 늦게 도착한 성공 응답(`LATE_RESULT`)의 `REFUND_MISMATCH` 는 `SYNC` 로만 풀린다(닫힌 줄의 `failure_code` 가 `LATE_RESULT` 로 바뀐다 — 이전의 `NOT_APPLIED` 는 이력에 남는다) · 거래 키 없는 환불됨 응답이 `FAILED` 줄에 도착해도 같은 처리 ⑥ `REFUND_MISMATCH` 검사를 선점 락 안에서 한 번 더(직접 환불 · 승인) ⑦ `RefundSettlement.settle` 이 `snapshotAt` 을 필수 인자로 받는다(`?: now` 안전망 제거) · 정산의 마지막 갈래도 낡은 스냅샷이면 표시하지 않고 다시 한다(`Result.STALE_SNAPSHOT` → 정산 작업은 재시도) ⑧ `PaymentTaskHandler.onDead` 는 최대 한 번(DEAD 커밋과 알림 사이에 죽으면 안 불린다 — 마지막 안전망은 운영자 목록의 오래된 `CONFIRMING` 주문 · `PENDING` 환불). ⑨ 심은 값 스캔(`PaymentPlantedValuesDbTest`)의 목록이 대시 없는 전체 카드 번호 `4111111111111111` 을 다시 찾는다(Minor 수정으로 대시 있는 조각만 남아 이 번호가 `card_last4` 밖의 열로 새도 통과하던 구멍) — 웹훅 표 스캔도 같은 목록을 쓴다. 변이(카드 번호를 `failure_code` 로 흘림)로 옛 목록은 통과 · 새 목록은 빨강을 확인했다.
- **payment 결제 장부 B6 리뷰 반영 ① — 웹훅 주소의 비밀 조각이 우리 로그에 남지 않는다** (additive; 플랫폼에는 더하기만 — 기본 규칙 · 설정 규칙은 그대로이고 기여자 빈이 없으면 이전과 같다): `platform` 에 `LogMaskingContributor`(빈이 `LogMasker` 에 정규식 규칙을 더하는 자리, `skeleton.redaction.output.patterns` 뒤에 붙는다)가 생겼고, `RequestLoggingFilter` 의 `→` · `←` 줄이 경로를 `LogMasker.current` 로 거쳐 찍는다(앱이 logback 가림 조각을 안 넣어도 닿는다 — 경로에는 **기여자의 규칙만** 적용된다: 플랫폼 기본 규칙 · 설정 규칙은 경로에 태우지 않는다, 아래 2회차 ①). `payment` 의 웹훅 자동설정이 `<base-path>/webhooks/<provider>/` 뒤의 것 전부(세 조각짜리 잘못된 주소의 나머지까지)를 가리는 규칙 하나를 내놓는다 — `http.base-path` 를 바꾸면 따라간다. 시험: 진짜 필터가 도는 웹 시험이 맞는 토큰 · 틀린 토큰 · 세 조각 주소의 로그 출력과 오류 응답 본문에 토큰이 없음을 본다.
- **payment 결제 장부 B6 리뷰 반영 ② — 웹훅 재전송 · 새 이벤트 키의 조회 유발에 상한** (동작 보강, additive): ⓐ 같은 이벤트의 재전송은 줄이 `FAILED` · `DEAD` 일 때만 새 작업을 넣고 줄을 `RECEIVED` 로 되돌린다(스펙 §3 11 의 "죽은 이벤트의 재전송은 즉시"는 그대로) — `RECEIVED` 는 작업이 이미 기다리는 중이라 `deliveries` 만 올리고, `PROCESSED` · `IGNORED` 는 아무것도 안 한다. 같은 배달 16번 동시 = 줄 1 · 작업 1, 재전송이 연달아 와도 줄마다 작업 하나(B6 의 "끝나지 않은 줄마다 새 작업"을 뒤집음). (운영자 `retry` 는 이 문장 뒤 2회차 ② 에서 `RECEIVED` 줄에도 새 작업을 넣게 됐다.) ⓑ **새 설정 `skeleton.payment.webhook.per-order-limit.{capacity(30), window(10m)}`** — 새 이벤트 키는 그 주문(결제)의 창 안 저장 줄 수가 상한이면 저장 없이 200 + 식별자 없는 경고 로그 한 줄(`result=LIMITED`). 수신함 표로 세므로 인스턴스가 여럿이어도 같은 숫자고(2회차 ③: 이제 `order_id` 로 주문 줄 락 안에서 세어 정확히 상한이다), 줄의 `resource_id` 는 본문이 댄 결제 키가 아니라 **우리 주문의 결제 키**(없으면 `order:<주문 id>`)라 키를 바꿔 보내도 상한을 비켜 가지 못한다. `PaymentLedgerStore` 에 `findWebhookEventByKey` 가 더해졌다(세는 메서드는 2회차 ③ 에서 트랜잭션 쪽 `countWebhookEventsOfOrder` 로 바뀌었다). `WebhookReceipt.LIMITED` 추가 + 수신 결과 종류가 식별자 없는 로그 한 줄로 남는다(`payment webhook result=STORED|DUPLICATE|REQUEUED|UNKNOWN_ORDER|UNSUPPORTED|LIMITED`).
- **payment · payment-jdbc 결제 장부 B6 리뷰 반영 ③ — 작은 것들** (동작 보강): 모드가 다른 웹훅은 **열린 주문(`PENDING` · `CONFIRMING`)에만** `MODE_MISMATCH` 를 표시한다(끝난 주문은 줄만 `DEAD`) · 수신함 목록: 상태를 정하지 않으면 문장 하나 `order by id desc`(커서는 id — 같은 줄이 두 번 나오지 않고 첫 쪽을 읽을 때 이미 커밋돼 있던 줄은 빠지지 않는다; 커밋이 늦은 줄은 커서가 지나간 뒤면 그 훑기에 안 나오고 새로 고치면 보인다), 상태를 정하면 `received_at < ? or (received_at = ? and id < ?)` 로 풀어 쓴 커서(MySQL 이 `range` 로 탄다 — `PaymentIndexPlanDbTest` 가 `type` 열로 잰다) · **`skeleton.payment.webhook.max-body-bytes` 는 1 ~ 1048576(1 MiB)** — 그 밖은 기동 실패(`Int.MAX_VALUE` 근처에서 읽기 산수가 넘치던 것) · 시험: 위조 웹훅 한 번이 늦은 환불 결과 · 다른 금액 취소 · 접수된 `PENDING` 줄의 `REFUND_MISMATCH` 표시를 지우지 못함을 웹훅 처리기 경로로 고정, 웹훅 능력 없는 결제사의 `admit` 은 모르는 결제사와 같은 404.
- **platform 결제 장부 B6 리뷰 2회차 ① — 요청 로그가 인증 · 한도보다 앞에서 제곱 시간 정규식을 돌리던 것** (보안 수정, 동작은 되돌림 + 좁힘): `RequestLoggingFilter` 의 `→` · `←` 줄이 경로를 `LogMasker` 의 기본 정규식(`SENSITIVE_PAIR` · `JWT`)에 태워서, 7,801자 경로(Tomcat 기본 헤더 8KB 안) 한 번이 인증 없이 CPU 0.4~0.8초였다(필터 순서가 보안 체인 · `skeleton.web.rate-limit` 보다 앞). 고침 셋: ① 요청 로그의 경로는 `LogMasker.maskRequestPath` 로 찍고 **`LogMaskingContributor` 가 내놓은 규칙만** 적용한다(기본 규칙 · `skeleton.redaction.output.patterns` 는 경로에 태우지 않는다 — 1회차의 "경로의 `token=…` · JWT 조각이 가려짐" 동작을 되돌림). **기여자가 없으면 경로는 정규식 없이 그대로** 찍힌다(요청 로그가 `LogMasker` 를 거치기 전과 글자까지 같다) ② 기여자가 있으면 가리기 **전에** 경로를 512자로 자르고(`LogMasker.MAX_PATH_CHARS`, 잘렸으면 끝에 `...[truncated]`) 규칙은 그 위에서 돈다 — 느린 정규식을 내놓는 기여자가 있어도 입력이 묶인다 ③ `LogMasker` 기본 정규식의 무한 반복을 유한 + 소유형으로: JWT 는 헤더 5~512 · 내용 5~8192 · 서명 0~2048, `name=value` 쌍은 키 이름 앞 조각 64자(`\b` 는 뺐다 — 더 긴 이름도 키워드 앞 64자에서 시작해 같은 값을 가린다), 이메일은 앞 조각 64자(`mask-emails` 를 켠 앱) — logback 가림 조각을 켠 앱이 예전부터 가진 같은 문제도 줄었다(8KB 줄 한 번 0.4~0.8초 → 20ms 아래). `LogMasker` 생성자에 `pathPatterns`(기본 빈 목록)가 더해졌다. 시험: 8KB 악성 경로(`/a-a-a…` · `/eyJ-eyJ-…` · 기여자 규칙을 겨냥한 긴 꼬리)가 시간 예산(50ms, 5회 중 최솟값) 안에 가려진다 · 기여자가 없으면 요청 로그 줄이 경로 그대로 · 512자 넘는 경로는 잘려 찍힌다 · 기존 가림 시험 그대로 통과.
- **payment · payment-jdbc 결제 장부 B6 리뷰 2회차 ② — 웹훅 수신함의 막다른 길 · 재전송 상한 · 상한에 걸린 신호** (동작 보강, 포트 additive/교체; **`payment-jdbc` 의 V 파일에 인덱스 하나가 더해져 다시 잠갔다** — 이 브랜치는 main 에 나가기 전이라 `perl scripts/migrations-lock.pl --rewrite` 로 더했다: `idx_payment_webhook_events_order (order_id, received_at)`, PostgreSQL · MySQL 둘 다. 이 파일을 migrate 한 적 있는 개인 DB 는 Flyway 체크섬이 어긋나므로 새로 만든다): ⓐ **운영자 `retry` 는 `RECEIVED` 줄에도 새 작업을 넣는다** — 작업이 죽었는데 표시가 안 찍힌 줄(DEAD 커밋과 알림 사이에 프로세스가 죽음 · `onDead` 의 DB 오류)과 긴 백오프에 작업이 있는 줄에 출구가 없던 것을 연다(운영자는 인증된 사람이라 연타를 막지 않는다). `PROCESSED` 만 줄 그대로. ⓑ **새 설정 `skeleton.payment.webhook.redelivery-requeue-limit`(기본 10, 0 이상)** — `FAILED` · `DEAD` 줄에 결제사가 같은 이벤트를 다시 보낼 때 줄의 `deliveries`(이번 전달을 센 값)가 이 값 이하일 때만 새 작업을 넣고 넘으면 `DUPLICATE`. 실패한 작업은 백오프(큐 기본 10회)에 살아 있어 상한 없이 얹으면 줄당 작업이 끝없이 늘고 워커를 웹훅 작업이 채웠다. 운영자 `retry` 는 상한과 무관. ⓒ **상한에 걸린 신호는 버리지 않는다** — 새 이벤트가 `per-order-limit` 에 걸리면 주문당 창마다(창 번호 = 받은 시각 / `window` 의 몫) 수신함에 **표식 줄 하나**(`event_key=limited:<주문 id>:<창 번호>`, `event_type=LIMIT_REACHED`, `resource_type=LIMIT_MARKER`, `deliveries` = 그 창에서 상한에 걸린 수; 유니크 `(provider, event_key)` 가 여러 대에서도 하나로 묶는다)와 **창 끝에 도는 `payment-webhook` 작업 하나**를 건다. 그 작업은 보통 웹훅 작업과 같이 결제사에 조회해 맞추므로, 창이 가득 찬 동안 온 진짜 신호(결제사 콘솔의 취소)도 창 끝에 장부에 닿는다. 표식 줄은 상한 계산에 세지 않고(`resource_type` 이 `PAYMENT` 가 아니다) 운영자 목록에 보인다(상한에 걸린 주문이 어느 것인지). 진짜 이벤트 키가 `limited:` 로 시작하면 표식과 겹치므로 `401`(읽을 수 없는 본문과 같음)로 받지 않는다. ⓓ **상한은 주문 줄 락 안에서 `order_id` 로 센다** — 수신이 주문 줄을 먼저 잠그고(락 순서: 주문 → 수신함 줄) 센 뒤 같은 트랜잭션에서 넣으므로 여러 대가 동시에 받아도 정확히 상한이다(B10 실측: 상한 30 에 +2~15 넘던 것이 0). `order:<주문 id>` 대체 키와 결제 키로 둘로 나뉘던 셈도 없어졌다. 수신이 같은 주문의 승인 · 환불 전이와 주문 줄 락을 나눠 쓰게 됐다(짧은 트랜잭션). 포트: `PaymentLedgerStore.countWebhookEvents` 가 빠지고 `PaymentLedgerTx.countWebhookEventsOfOrder(orderId, resourceType, since)` 가 더해졌다(그 주문을 잠갔어야 한다; 포트 구현을 직접 가진 앱의 컴파일이 깨진다 — 계약 시험이 약속을 잰다). 설정 문서 `docs/config/modules/payment.yml`. 시험: `WebhookInboxTest`(재전송 고리에서 작업 수가 상한에서 멈춤) · `WebhookInboxOperatorTest`(`RECEIVED` 줄 retry) · `WebhookPerOrderLimitTest`(표식 줄 · 창 끝 조회가 콘솔 취소를 맞춤 · 다음 창 새 표식 · 열여섯 스레드 정확히 상한) · 두 방언 `WebhookInboxDbTest` · `MultiInstanceWebhookDbTest`(독립 조립 셋 · 정확히 상한) · `PaymentIndexPlanDbTest`(새 인덱스).
- **platform · payment 결제 장부 B6 리뷰 3회차 — 상한을 넘는 JWT · 따옴표 붙은 긴 키가 평문으로 남던 것, 표식 줄을 운영자가 `retry` 하면 그 창의 신호가 버려지던 것** (보안·동작 수정): ① `LogMasker` JWT 규칙 앞에 `\beyJ[A-Za-z0-9_.-]{512,}+` 를 더했다 — 유한 반복의 상한(헤더 512 · 내용 8192 · 서명 2048)을 넘는 JWT(x5c 인증서 사슬이 든 헤더 · 큰 내용 · 서명)는 일치가 아예 실패해 **통째로 평문**이었다(logback 가림 조각을 켠 앱과 조각과 무관하게 나가는 `alert` 문장). 이제 `eyJ` 뒤로 512자 넘게 이어지는 덩어리는 통째로 가려진다(성공한 일치는 소비되므로 선형). ② `name=value` 규칙의 닫는 따옴표를 `\2` 에서 `["']?` 로 — 키 이름이 64자 앞 조각보다 길 때 `"<65자 이상>_token":"값"` 이 가려지지 않던 것(2회차에서 생김)을 되돌렸다. ③ 시간 시험을 절대 50ms 에서 **n → 2n 배율**(3배 미만, 제곱이면 4배) + 넉넉한 절대 상한 200ms 로 바꿨다(CI 에서 거짓 실패하지 않게). ④ `PaymentWebhookInbox.markLimited`: 표식 줄이 `RECEIVED` 가 아니면(운영자의 「다시 처리」로 `PROCESSED` 가 됐거나 시계가 어긋난 인스턴스의 작업이 먼저 돎) 같은 창에서 상한에 걸린 신호가 오면 표식을 `RECEIVED` 로 되돌리고 창 끝 작업을 다시 건다 — `RECEIVED` 인 동안 더 걸린 신호는 작업을 더 걸지 않는다. ⑤ `webhook.redelivery-requeue-limit` 의 뜻을 문서 · KDoc 에서 실제에 맞췄다(동작 그대로: 넣어 준 횟수가 아니라 그 줄의 **총 전달 수**, 첫 전달 포함, 이하일 때만 — 1 이하면 재전송은 작업을 넣지 않는다). 시험 이름 둘(`…processes like any webhook job` · `…long backoff…`)을 단정에 맞췄고 `MultiInstanceWebhookDbTest` 의 늘 0 인 초과 출력은 뺐다.
- **payment-jdbc 결제 장부 B10 — 여러 인스턴스 시험** (시험 · 문서만, 제품 코드 변경 없음): 같은 DB 를 보는 **독립된 백엔드 셋**(각자 연결 풀 · 저장소 · 서비스 묶음 · 큐 워커 · 시계 · 지급 훅 — 객체 동일성을 단정한다; 공유는 DB 와 결제사 흉내 하나뿐)이 같은 일을 같은 순간에 한다: 같은 주문 만들기 · 같은 주문 승인(결제사 호출 1 · 지급 1) · 같은 결제 키를 두 주문에 · 승인 ↔ 만료 · 같은 직접 환불 · 다른 키의 동시 환불 · 같은 요청의 동시 승인 · 같은 웹훅 배달 · 승인 응답 ↔ 웹훅 · 작업 워커 여러 대 · 웹훅 주문 단위 상한을 PostgreSQL · MySQL 에서 라운드를 반복해(방언당 약 40~60초). `lockOrder` 의 `for update` 를 빼 보면 같은 주문 승인(결제사 호출 12)·같은 환불·결제 키 경주가 빨강이 됨을 확인했다. **잰 값**: 웹훅 주문 단위 상한(30)은 세고 넣는 사이의 경합으로 동시 요청 18건에서 **최대 15건**까지 넘게 저장된다(PostgreSQL 3~12 · MySQL 2~15) - 「폭주를 막는 것이지 정확한 계량이 아니다」가 맞다. **드러난 것(고치지 않음)**: `job-queue-jdbc` 의 `claim` 이 MySQL(기본 REPEATABLE READ)에서 워커 둘이 동시에 짧은 큐를 집으면 `idx_jobs_claim` 의 틈 잠금끼리 교착해 InnoDB 가 한쪽 폴링을 되돌린다(200 라운드 중 72번; PostgreSQL 0번) - 작업은 `PENDING` 으로 남아 다음 폴링이 집으므로 돈은 안전하고 워커 로그에 오류가 쌓인다; 재현 시험은 MySQL 에서만 `@DisabledIf` 로 꺼 두었다. 어긋난 시계(1분 빠른 한 대)는 마감 · 정산 대기를 판단하는 쪽 시계로 정해 다른 대가 받아 줄 승인을 거절하고 정산 대기를 일찍 끝냄을 시험으로 고정했다(끝 상태는 하나, 늦게 적용된 환불은 맞추기가 잡는다). 못 재는 것(진짜 두 프로세스 · 네트워크 분할 · DB 장애 조치)은 `docs/modules/payment-jdbc.md` 에 적었다.
- **payment · payment-jdbc · payment-toss 결제 장부 B7 — HTTP(사용자 · 운영자) · 오류 코드 · 탈퇴 고리 · 내보내기 고리** (additive; `PaymentLedgerStore` 빈이 없으면 경로 · 빈이 하나도 늘지 않아 `payment` 는 이전과 한 글자도 다르지 않다. 계약: `docs/payment-http-contract.md`, 모듈 설명: `docs/modules/payment.md` 를 다시 썼다 — 「왜 HTTP 엔드포인트가 없나」 절은 「세 조건이 이 설계로 채워졌다」로 바뀌었다):
  - **사용자 HTTP** `/api/v1/payments`(`skeleton.payment.http.base-path`, 끄기 `skeleton.payment.http.enabled=false` — 웹훅 경로는 `webhook.enabled` 로만 닫는다): `GET /config` · `POST /orders`(**앱이 `PaymentCatalog` 빈을 둘 때만** — 금액의 출처가 없으면 경로가 없다; `Idempotency-Key` 필수, 201 / 같은 키 다시 200) · `POST /orders/{id}/confirm`(`PAID` 200 · `CONFIRMING` 202 · 금액 불일치는 결제사를 부르기 **전** `400 AMOUNT_MISMATCH` · 확정 거절 `402 DECLINED` + `data.providerCode` · `data.category`) · `POST /orders/{id}/abandon` · `GET /orders/{id}` · `GET /orders`(커서, `PENDING` 제외) · `POST /orders/{id}/refund-requests`(본인은 **요청만**, 201 / 같은 키 200) · `POST /refunds/{id}/withdraw`. 주문 응답에 `openRefundStatus`(`REQUESTED` · `PENDING` · null), 환불 줄에 `closedBy`(`USER` · `SYSTEM`). 사용자 응답에는 결제사 · 결제사 결제 번호 · 검토 이유 · 운영자 id · 환불 줄의 `failureCode` · 내부 키 · 수신함 칸이 없다. 주문 만들기에는 요청 수 한도(계정 · IP — `429 COMMON.TOO_MANY_REQUESTS`, 저장소는 플랫폼의 `RateLimitStore`: `redis-rate-limit` 이 없으면 인스턴스별 메모리).
  - **운영자 HTTP** `/api/v1/admin/payments`(`skeleton.payment.admin.enabled`, **기본 꺼짐 — 경로가 없어 404**; 켜면 `PaymentOperatorPolicy` 를 매 호출 확인해 거절은 403, 기본 정책은 토큰의 `ROLE_<admin.role>`): 주문 목록(`status` · `accountId` · `q` 정확한 값 · `review` · `includeErased` · 커서) · 한 건 `{ order, refunds, events }`(이력 `id` 는 주문별 순번, `actorId` 칸 포함) · 직접 환불(200 `SUCCEEDED` / 202 `PENDING` / 402 `REFUND_DECLINED`) · 환불 요청 목록(기본 `REQUESTED`) · 승인 · 거절 · 결제사와 맞추기(`sync`) · 웹훅 수신함 목록 · 다시 처리. 「확인 필요」(`review=true`)는 줄에 찍힌 이유 + 파생(오래 `CONFIRMING` = `STALE_CONFIRMING` · 오래 `PENDING` 환불 = `STALE_REFUND` · 오래 미지급 `PAID` · 오래 미회수 `SUCCEEDED` 환불)이고 기준은 새 설정 `admin.stale-after`(1h). 탈퇴한 계정의 주문은 목록에서 기본으로 숨긴다(`includeErased=true` · `q` · `review=true` 는 보인다). 환불 · 승인 경로의 `PAYMENT.*` 오류는 `PENDING` 줄을 남기지 않았을 때만, 선점 전 장부 코드가 아닌 실패(`PROVIDER_NOT_FOUND` · `ROUTING_FAILED` · `CAPABILITY_UNSUPPORTED`)는 `503 UNAVAILABLE`. 검토 이유 아홉 개(백엔드 일곱 + 파생 둘)와 푸는 길은 계약 문서 §7. 수신함 목록에는 상한에 걸린 신호의 **표식 줄**(`resourceType=LIMIT_MARKER`, `eventType=LIMIT_REACHED`)이 보통 줄과 같이 나오고 `retry` 도 받는다.
  - **오류 코드** `PAYMENT.*` 22개가 HTTP 에서 나간다(`docs/errors.md` · 계약 §10): 주문 · 환불(`ORDER_NOT_FOUND` · `REFUND_NOT_FOUND` · `ITEM_NOT_PURCHASABLE` · `IDEMPOTENCY_CONFLICT` · `AMOUNT_MISMATCH` · `ORDER_NOT_PAYABLE` · `MODE_MISMATCH` · `DECLINED` · `REFUND_NOT_ALLOWED` · `REFUND_IN_PROGRESS` · `REFUND_AMOUNT_EXCEEDED` · `REFUND_DECLINED` · `UNAVAILABLE`), 결제사(`PROVIDER_NOT_FOUND` · `ROUTING_FAILED` · `PROVIDER_ERROR` · `CAPABILITY_UNSUPPORTED` · `PROVIDER_PAYMENT_NOT_FOUND` — 운영자 `sync` 에서 결제사가 그 결제를 모를 때 404), 웹훅 넷(`WEBHOOK_REJECTED` **401**(B1 항목의 400 이 아니다) · `WEBHOOK_NOT_FOUND` 404 · `WEBHOOK_TOO_LARGE` 413 · `WEBHOOK_EVENT_NOT_FOUND` 404).
  - **B7 리뷰 2회차에서 바뀐 동작** (동작 수정; 기존 공개 타입의 동작 변화 포함): ① `PaymentProviderException`(결제사가 오류로 답함, 502)의 응답 `detail` 이 **고정 문장**이 됐다 — 결제사가 한 말은 운영자 응답의 `data` 와 로그에만 있다. 옛 `PaymentService` 경로의 502 `detail` 도 같이 바뀐다(이 타입을 잡아 `detail` 을 읽던 앱이 있다면 영향). ② 운영자 `sync` 에서 결제사가 그 결제를 모르면 `404 PAYMENT.PROVIDER_PAYMENT_NOT_FOUND`(장부는 그대로). ③ 주문 만들기가 `GET /config` 와 같은 판정(`PaymentCheckoutGateway.canOpenCheckout`)을 본다 — 결제사가 결제창 값을 못 내면 `503 PAYMENT.UNAVAILABLE` — 새 주문이면 주문 · 만료 작업을 만들지 않는다(같은 키 재전송이면 앞선 `PENDING` 주문이 남고 만료 작업이 닫는다). ④ 운영자 응답 `AdminOrderResponse` · `AdminRefundResponse` 가 `@JsonUnwrapped` 대신 칸을 평평하게 가진다 — JSON 은 글자까지 같고, 운영자 경로를 켠 앱의 `GET /api/v1/docs` 가 500 이던 것이 고쳐졌다(운영자 경로는 문서에 보인다 — 계정 관리자와 같은 관례; 웹훅 수신 경로만 숨긴다). ⑤ 운영자 접근 검사가 두 겹이다 — 인터셉터가 하위 타입까지 보고, 컨트롤러의 `@ModelAttribute` 가 인터셉터 없는 조립에서 아홉 핸들러를 `403` 으로 닫는다.
  - **탈퇴 고리 · 내보내기 고리**: `PaymentAccountErasure`(플랫폼의 `AccountErasureListener`) — 결제하지 않은 `PENDING` 주문은 `CANCELED`, 그 계정의 **모든** 주문 줄에서 `card_issuer` · `card_last4` 를 NULL 로 + `account_erased_at` 을 찍는다(한 문장 update, 멱등; 이 시각이 찍힌 줄은 나중에 `PAID` 가 돼도 카드 두 칸을 다시 쓰지 않는다). **주문 줄은 남는다**(대금결제 기록 보존). 새 설정 `skeleton.payment.erasure.account-id`(`KEEP` 기본 / `TOMBSTONE` — 그 계정이 산 주문의 줄에서만 계정 id 를 바꾼다. 운영자로서 남의 주문에 남긴 id 는 남는다). `PaymentAccountDataExporter` — 내보내기 구역 `payments`(주문 · 환불 줄을 사용자 응답과 같은 모양으로). `PaymentLedgerStore` 에 읽기 · 벌크 메서드가 더해졌다(포트 구현체는 같이 늘려야 한다 — `PaymentLedgerStoreContract` 가 약속을 잰다). `docs/accounts.md` 「처리방침에 적을 것」에 결제 기록 항목이 더해졌다.
  - **`PaymentConfirmGateway.confirmDeclineCategory`**(additive, 기본 `OTHER`): 확정 거절 코드를 `DECLINED` 의 `data.category`(`LIMIT_OR_BALANCE` · `CARD_DECLINED` · `TEMPORARY` · `OTHER`)로 옮긴다. 토스: `REJECT_CARD_*` 등 카드 · 계좌 거절 → `CARD_DECLINED`, `EXCEED_MAX_*` → `LIMIT_OR_BALANCE`, 그 밖 → `OTHER`. **`TossIdentifierRejectedException`(모양이 틀린 결제 키 · 주문 번호)의 오류 코드는 이름 없는 `HTTP.BAD_REQUEST` 가 아니라 `COMMON.VALIDATION_FAILED`**(400)이다.
  - **새 설정 키**(모두 기본값이 기존 동작을 바꾸지 않는다): `skeleton.payment.http.enabled`(true) · `http.order-rate-limit.{account-capacity(10), ip-capacity(30), window(10m)}` · `admin.{enabled(false), base-path, role(ADMIN), stale-after(1h)}` · `erasure.account-id`(KEEP). 환경변수/배포: 선언의 `secrets:` 에 `<P>_PAYMENT_WEBHOOK_PATH_TOKEN`(운영자 값, 24자 이상 — 약하면 stage · prod 기동 실패), `<P>_PAYMENT_TOSS_CLIENT_KEY`(비밀 아님 — `env:`), `<P>_PAYMENT_ADMIN_ENABLED`. `docs/deploy.md` §7 · `deploy/app.yaml` · `.env.example` · `docs/new-project-recipe.md` 에 반영. `payment` 가 `springdoc` 에 의존한다(컨트롤러의 명세 기여; 웹훅 경로는 공개 OpenAPI 문서에서 숨긴다).
  - **`payment-jdbc` 의 V 파일을 한 번 더 고쳐 다시 잠갔다** (`perl scripts/migrations-lock.pl --rewrite`; 이 브랜치가 main 에 나가기 전이라 가능하다 — 이 파일을 이미 migrate 한 개인 DB 는 Flyway 체크섬이 어긋나므로 새로 만든다): 인덱스 둘 `idx_payment_orders_unfulfilled (fulfilled_at, status, created_at, id)` · `idx_payment_refunds_unapplied (applied_at, status, requested_at, id)`(「확인 필요」의 지급 · 회수 안전망 질의) — 두 방언 모두, PostgreSQL 에는 확장 통계(`create statistics … (mcv) on status, fulfilled_at` / `on status, applied_at`) 둘이 더해졌다(상태와 지급 · 회수 시각이 같이 움직인다는 것을 계획에 알려 소수를 찾으려고 표 전체를 읽지 않게). B6 리뷰 3회차에서 한 번 더(**주석만** — DDL 은 한 글자도 같다, 주석을 뺀 SQL 이 직전과 같음을 확인): `payment_webhook_events.resource_type` 주석에 `LIMIT_MARKER`(주문 단위 창 상한에 걸렸다는 우리 표식 줄), `event_key` 주석에 `limited:<주문 id>:<창 번호>` — 두 방언, `perl scripts/migrations-lock.pl --rewrite` 로 다시 잠갔다. **B7 리뷰에서 한 번 더(PostgreSQL 판만)**: 위 확장 통계 둘(`st_payment_orders_status_fulfilled` · `st_payment_refunds_status_applied`)과 그 `[jooq ignore]` 표식 · 주석을 **뺐다** — 실측(PostgreSQL 18, 다섯 분포)에서 미지급 질의의 계획을 한 번도 바꾸지 못했다(정상 상태 12만 줄에서 계획기가 `idx_payment_orders_created` 를 거꾸로 훑으며 12만 줄을 전부 읽었다). 인덱스 둘과 그 밖의 DDL 은 한 글자도 같다(`git diff` 가 통계 줄 · 표식 · 주석 삭제뿐), 같은 `--rewrite` 로 다시 잠갔고 **V 파일은 PostgreSQL 12 를 요구하지 않는다**(`create statistics … (mcv)` 가 12 에서 생긴 문법이었다). 다만 저장소의 `with c as materialized` 가 12 이상을 요구한다. 대신 저장소가 PostgreSQL 에서 미지급 `PAID` 를 `with c as materialized (…)` 로, 환불 갈래(`STALE_REFUND` · `UNAPPLIED_REFUND`)를 `id = any(array(select order_id …))` 로 보낸다(걸름을 먼저 굳힌 뒤 정렬 · 자름; MySQL 은 그대로 — 두 방언 계획 시험 `PaymentIndexPlanDbTest`).
- **apps/sample · apps/workbench 결제 장부 B8 — 응원하기(`cheer/`) + 결제 조립** (additive; 토스를 켜지 않으면 샘플은 예전처럼 뜬다): 샘플이 `payment-jdbc` · `payment-toss` 를 조립하고 작은 조각 `cheer/` 를 얹었다 — `CheerCatalog`(`PaymentCatalog`: 서버가 가진 금액 목록 1,000 · 3,000 · 5,000원, `itemType=cheer`, `itemRef=cheer-<금액>`; 목록 밖 · 수량 ≠ 1 · 다른 종류는 `ITEM_NOT_PURCHASABLE`) · `CheerOrderListener`(`onPaid` 가 `cheers` 표에 한 줄 — 멱등, 이미 지워진 계정의 주문은 건너뜀 · `onRefunded` 가 환불된 금액을 올리고 전액이면 `REFUNDED` + 환불 시각, 기록이 없으면 아무것도 안 함) · `GET /api/v1/cheers/options` · `GET /api/v1/cheers/me`(최신순 커서, 카드는 장부의 주문 줄에서) · `CheerErasure`(탈퇴 때 그 계정의 응원 기록 삭제 — 장부의 주문 줄은 보존) · `CheerPaymentConfiguration`(`PaymentOperatorPolicy` 를 `AccountCallers.requireAdmin` 으로 — 매 호출 저장소의 역할을 다시 읽는다).
  - **새 마이그레이션** `apps/sample/.../postgresql/V20261008205449__create_cheers.sql`(샘플은 PostgreSQL 전용이라 한 방언만; 잠금 갱신).
  - **설정**: 샘플 `application.yml` — `skeleton.http.clients.payment-toss.response-timeout: 30s`(플랫폼 기본 5초; 토스를 켜면 `reconcile.first-delay` · `refund.settle-delay` 가 이보다 길어야 기동) · 벤더 별칭 `TOSS_PAYMENTS_SECRET_KEY` · `TOSS_PAYMENTS_CLIENT_KEY` · 웹훅 비밀 조각은 환경변수로만(`SKELETON_PAYMENT_WEBHOOK_PATH_TOKEN`, yml 에 값 없음). `application-local.yml` — 운영자 경로를 켜고 주문 만들기 한도를 푼다(프런트 e2e). 워크벤치는 `payment-jdbc` 를 조립한다(주문 만들기는 `PaymentCatalog` 빈이 없어 닫혀 있다).
  - **여러 대 시험 재시도** (시험만): `MultiInstanceJobClaimDbTest` 의 「워커가 퍼 가는 동안 장부 트랜잭션이 작업을 넣는다」 시험이 MySQL 에서 `job-queue-jdbc` 의 알려진 선점 교착으로 간헐 실패하던 것 → 되돌려진 폴링은 운영의 워커처럼 삼키고 다음 폴링에 다시 한다(세어 `MEASURED` 로 찍는다). 「장부 트랜잭션은 교착의 희생자가 되지 않는다」는 그대로 단정하고, 끝에 남은 작업을 모두 치워 유실이 없음을 본다(PostgreSQL 은 폴링 롤백 0 도 단정). MySQL 20회 연속 통과. `job-queue-jdbc` 는 고치지 않았다.
  - **시험**: `cheer/` 통합 시험(진짜 PostgreSQL · 보안 체인 · 결제 장부 + 시험 소스의 `ScriptedGateway`) · 환경변수만으로 진짜 기동(`PaymentEnvironmentOnlyBootTest`) · `AccountJourneyIntegrationTest` 에 결제 줄(탈퇴 뒤 전체 표 스캔) · `MigrationUpgradeIntegrationTest` · `MySqlMigrationUpgradeTest`(진짜 `JdbcPaymentLedgerStore` 로 MySQL 에서 탈퇴 고리). 문서: `docs/sample.md` 「결제 — 응원하기」.
- **apps/sample · payment 결제 장부 B8 리뷰 반영** (동작 보강, 시험·문서 위주): ① **찍은 프로젝트에서 깨지던 시험**: `PaymentEnvironmentOnlyBootTest` 의 `SPRING_APPLICATION_JSON` 이 따옴표 안의 중첩 JSON 뿌리 키 라 `rename-skeleton.sh` 가 못 잡아 `--with-sample` 프로젝트에서 값이 무시됐다 — 점 표기 평면 키로 바꾸고, 이름 바꾸기의 잔여 검사가 이 모양을 실패로 잡는다. ② `CheerHttpSurfaceIntegrationTest`: 결제 · 응원 HTTP 표면 전체(21 매핑)를 진짜 보안 체인에서 훑는다(익명 401 · 일반 계정이 운영자 아홉 핸들러 403 · 운영자 꺼짐에서 익명 401 / 로그인 404 · 공개 문서에 웹훅 경로 없음). ③ **탈퇴 고리 순서**(Behaviour change, 작음): `PaymentAccountErasure` 가 `Ordered`(`ORDER` = 0)가 돼 순서를 말하지 않은 고리보다 앞에 돈다 — 앱의 `CheerErasure`(`@Order(LOWEST_PRECEDENCE)`)가 장부 고리 뒤라서 그 사이 `PAID` 가 된 주문이 지운 표에 줄을 되살리지 않는다. ④ `CheerCatalog` 의 이름이 JVM 로케일을 타지 않음 · 손댄 응원 내역 커서의 시각이 범위 밖이면 500 이 아니라 400 · `ScriptedGateway.clearScripts()`(시험 도우미) · `MultiInstanceJobClaimDbTest` 가 교착(1213)만 삼키고 되돌려진 폴링 비율에 상한 · `deploy/app.yaml` 의 `[payment]` 꼬리표가 샘플 경로를 말하지 않음 · `docs/sample.md`(탈퇴한 계정의 늦은 `PAID` 경고 · e2e 가 싣는 키 · 작업 큐 문장).
- **결제 장부 B9 — 진짜 토스 검증 스크립트 · 안내 문서** (additive; 동작 변화 · 컴파일 호환 깨짐이 아래에 따로 적혀 있다): ① **새 스크립트 `scripts/payment-webhook.sh`** — 토스 `PAYMENT_STATUS_CHANGED` 모양의 본문을 떠 있는 서버의 웹훅 수신함 주소로 손으로 보낸다(중복 `--repeat` · 모르는 주문 · 틀린 비밀 조각 `--wrong-token` · 거짓 상태를 싣는 `--decoy-status`). `--url` · `--payment-key` · `--order-id` 가 필수이고 기본 서버 주소는 없다. 비밀 조각은 `--env-file`(앱이 읽는 이름 `SKELETON_PAYMENT_WEBHOOK_PATH_TOKEN` 의 줄만 꺼낸다 — 셸로 실행하지 않는다) · `--token` · 환경 변수로 주고, 없으면 멈추며(`--no-token` 을 명시해야 조각 없이 보내 404 를 기대한다) 조각은 출력되지 않는다. 찍은 프로젝트에서는 `payment-toss` 를 고르지 않으면 이 스크립트와 `docs/real-provider-setup.md` 의 토스 절(§11)이 함께 빠진다(죽은 링크가 남지 않는다). ② **`scripts/check-real-providers.sh` 의 토스 구역과 `--toss-only`** — 테스트 시크릿 키가 있으면 토스에 돈이 움직이지 않는 호출만 여섯 번(없는 주문 · 결제 키 조회, 없는 결제 취소를 같은 `Idempotency-Key` 로 두 번, 틀린 키 조회, `TossPayments-Test-Code` 헤더를 붙인 취소) 보내 응답을 장부가 읽는 대로 `✓`/`✗` 로 말한다. 키 이름은 모듈의 이름(`SKELETON_PAYMENT_TOSS_*_KEY`)이 먼저이고 벤더 별칭(`TOSS_PAYMENTS_*_KEY`)은 그다음이다(샘플 · 워크벤치 yml 과 같은 순서); 두 이름에 다른 값이 있으면 `✗`. 별칭은 찍은 스타터(`apps/api`)가 읽지 않으므로 `.env.example` · 안내 문서도 모듈 이름을 권한다. 시험용 `CHECK_TOSS_BASE_URL` 이 켜져 있으면 출력 첫머리에 「가짜 서버 대상」이 찍힌다.
  - **종료 코드 3**: 문제는 없지만 클라이언트 키가 없어 결제 승인 단계를 건너뛴 경우의 코드이고, **`--toss-only` 일 때만** 낸다. 소셜 · 메일 점검 뒤에 토스 구역이 딸려 도는 평소 점검은 같은 이유로는 0 으로 끝난다(「건너뜀」 줄만 찍는다) — 평소 점검을 0 으로 기대하는 CI · 스크립트가 깨지지 않는다. (`--toss-only` 로 부르는 쪽은 3 을 "문제 없음 + 건너뜀"으로 읽는다.)
  - **추적 번호 헤더** (동작 보강): 진짜 토스의 오류 응답은 추적 번호를 헤더 `X-TossPayments-Trace-Id` 로만 준다(2026-10-09 실측, 본문에는 없다). `TossPaymentErrorMapper.TOSS_TRACE_HEADERS` 의 첫 이름으로 더했다 — 이전에는 로그의 `providerRequestId` 가 비어 있었다.
  - **컴파일 호환이 깨지는 변경** (B7 리뷰 3회차에서 들어간 것을 여기 적는다): `PaymentAdminController.requireOperator` 가 **`final`** 이다. kotlin-spring(allopen)이 `@RestController` 의 멤버를 열어 두므로, 이 컨트롤러를 상속해 `requireOperator` 를 재정의하던 앱은 컴파일이 깨진다 — 재정의하면 운영자 경로의 둘째 잠금을 끌 수 있어서 닫았다. 운영자 판정을 바꾸려면 `PaymentOperatorPolicy` 빈을 쓴다.
  - **로그 수준** (동작 보강): `PaymentOrders.openableCheckout`(`GET /payments/config` 의 `available` 판정)이 결제창을 못 여는 이유를 `WARN` 이 아니라 `debug` 로 남긴다(`/config` 는 요청 한도가 없어 호출마다 `WARN` 이 찍혔다). 주문 만들기만 이유를 `WARN` 으로 말한다.
  - **문서·시험**: `docs/real-provider-setup.md` §11 (키 두 개 · 웹훅 주소 등록 · 스크립트 사용 · 「검증 기록」과 「못 잰 가정」); 검증 기록에 테스트 코드 헤더의 실측(토스는 `TossPayments-Test-Code` 를 결제 존재 확인보다 먼저 적용한다 — 없는 결제의 취소에 붙여도 그 코드가 돌아온다)이 있다. 스크립트 시험 `--self-test` 는 가짜 토스로 돌고 호출이 이 여섯뿐인지(메서드 + 경로, `/confirm` 없음)·5xx · 닿지 못함 · 시간 초과(그 뒤 호출 없음) · 취소만 다름 · 멱등 재응답이 다름을 본다.
- **payment · payment-toss 결제 장부 B2 · B3 리뷰 반영 — CHANGELOG 에 빠졌던 것** (동작 보강): ① **새 기동 실패 조건**: 보호 환경(`skeleton.env=stage|prod`)에서 토스를 켰는데 시크릿 키가 비면 기동 실패(그 밖의 환경은 경고); 장부가 있는데 `skeleton.payment.reconcile.first-delay` 나 `refund.settle-delay` 가 `skeleton.http.clients.payment-toss.response-timeout` 보다 길지 않으면 어느 환경이든 기동 실패(`TossKeyGuard`) ② `PaymentConfirmGateway.acceptsPaymentKey`(additive, 기본 true) — 장부가 승인을 **선점하기 전에** 결제 키의 모양을 묻는다. 이전에는 선점 뒤에 결제사 호출이 모양을 거절해 주문이 `CONFIRMING` 에 갇히고 조회 작업이 같은 키로 끝까지 실패했다; 지금은 선점 없이 `400 COMMON.VALIDATION_FAILED`(field `providerPaymentId`). 주문 줄 락 안에서 불리므로 I/O 금지 ③ 토스의 **확정 거절 허용 목록은 24개 코드 집합으로 고정**(`REFUND_REJECTED` 는 사유 없는 코드라 뺐고, 환불의 `NOT_CANCELABLE_AMOUNT` · `NOT_CANCELABLE_PAYMENT` · `EXCEED_CANCEL_LIMIT` 도 확정이 아니다) ④ 포트 `PaymentLedgerStore.hasOpenTransaction()`(구현체는 같이 늘려야 한다 — 바깥 트랜잭션 안에서 결제사를 부르는 코드가 던지는 근거) ⑤ 검토 이유 `ORDER_MISMATCH`(결제사가 다른 주문의 결제를 가리킴)가 더해졌다 ⑥ 주문의 `method` 는 결제 수단 **종류 코드**(`[A-Z][A-Z0-9_]{0,39}`)만 받는다 — 라벨 · 사람 이름 · 숫자만인 값은 버리고, 토스의 한글 라벨 → 코드 대응표는 `payment-toss` 가 갖는다. 문서: `docs/modules/payment-toss.md` 의 확정 목록 · 가드 표(`settle-delay` 줄)를 고쳤다.

### 실제 배포 · 실제 제공자 시험에서 나온 것 (2026-10-08)

- **업그레이드 안내**: 버전을 올릴 때 배포 선언에서 바꿀 것의 표 — [docs/deploy.md §11](docs/deploy.md). 작성자 프로필 묶음(`c4bef2c` · `8e7d8ad` · `f5863fb`)부터 OPAQUE 첨부 키 앱은 `secrets:` 에 `<P>_STORAGE_WEB_KEY_SECRET`(32자 이상), `e88e1b5` 부터 관리자 API 를 켠 앱은 `<P>_ACCOUNT_BLOCKS_SECRET`. 앞의 것이 없으면 설정 이름(`skeleton.storage.web.key-secret`)을 말하며 기동 실패, 뒤의 것은 경고만(JWT 비밀을 돌리면 재가입 차단이 풀린다). `scripts/test-deploy-contract.sh` D 단계가 "첨부 키 비밀을 빼면 이름을 말하며 실패" 를 본다.
- **docs/deploy.md**: §10 맨 위에 "가드가 막으면 메시지가 설정 이름을 말한다" 한 줄, §12 "여러 인스턴스로 올릴 때"(Flyway 락 · 마이그레이션만 돌리는 방법은 없다 · 작업 큐 · 계정 임대 · 속도 제한 · 멱등성 · SSE · 스케줄러 — 코드로 확인한 것만).
- **요청 로그에 오류 이유** (`skeleton.debug.request`): 4xx · 5xx 로 답한 요청의 종료 줄에 `code=<오류 코드> reason=<고정 제목[ fields=…]>` 이 붙는다(예: `← POST /api/v1/notes 400 (3ms) code=COMMON.IDEMPOTENCY_ERROR reason=Missing Idempotency-Key`). platform 의 새 `RequestErrorNote`(`GlobalExceptionHandler` 와 `Idempotency` 인터셉터가 채운다) — 본문 · 헤더 값 · 키 · 토큰은 싣지 않는다. **응답 `code` 는 바뀌지 않았다**: `Idempotency-Key` 누락은 이미 `400 COMMON.IDEMPOTENCY_ERROR` 로 검증 오류(`COMMON.VALIDATION_FAILED`)와 구분된다 — 프런트 영향 없음.
- **`scripts/check-real-providers.sh` 의 Kakao 진단**: 제공자가 준 `error` · `error_code` · `error_description` 원문을 그대로 보이고(비밀은 `***`), 아는 코드는 한국어 조치를 붙인다 — `KOE004`(카카오 로그인 사용 설정 꺼짐 — 이전에는 "client id 또는 secret 이 틀렸다"고 잘못 말했다) · `KOE006` · `KOE010` · `KOE101` · `KOE320`(가짜 코드의 정상 응답), 출처는 Kakao 문서 "문제 해결". Google · LINE · X 도 원문을 함께 보이고, Naver 도 가짜 코드 + `state` 로 토큰 서버를 한 번 두드린다(`CHECK_NAVER_TOKEN_URL`). `--self-test` 가 가짜 응답으로 검증한다. `docs/real-provider-setup.md` 의 Kakao · Naver 절을 주인이 막힌 순서로 보강했다(활성화 스위치 · 닉네임 필수 동의 · 비즈 앱 이메일 · 기존 계정은 자동으로 채워지지 않는다 · Naver 별명 필수 · 개발 중 상태의 테스터).
- **Naver 토큰 요청의 `state`** (additive, 호환): 로그인 · 연결 · `socialReauth` 요청에 선택 필드 **`state`**(콜백이 받은 값)가 생겼고 `OAuthCodeExchange.state` 로 제공자에 넘어가 Naver 만 토큰 요청에 싣는다(공식 명세 원문은 도구로 열 수 없어 필수 여부는 확인하지 못했다 — 싣는 것은 해롭지 않다). 안 보내면 이전과 같다. **프런트(react-skeleton)**: Naver 를 쓰면 콜백의 `state` 를 요청에 같이 보낸다. 계약: [docs/account-http-contract.md](docs/account-http-contract.md) FINAL-3 표.
- **소셜 가입 때 제공자 이름을 가져올지** (`skeleton.account.social.import-display-name`, 모듈 기본 `true` = 지금과 같다): `false` 면 Google 실명 · Kakao 닉네임 · OIDC `name` 을 버리고 이름 없는 계정으로 만든다(`display-name.fallback` 규칙은 그대로). 재로그인 · 수동 연결(`IdentityService.link`)은 원래 제공자 이름을 계정에 쓰지 않는다. **`apps/sample` 은 제공자의 실명을 가져오지 않는다**(`false`) — 소셜 가입 직후 계정은 이름이 없고 프런트의 「닉네임 정하기」 띠 · 글쓰기 전 게이트가 받는다. `apps/api` 는 기본값 그대로. 이메일은 이 설정과 무관하다.

### 새 기능 (모두 꺼진 채 시작) — 이메일 필수, 연락받을 이메일 (2026-10-08)

- **`skeleton.account.email.required`(기본 false = 지금 동작)**: true 면 주소 없는 계정(Kakao · Naver · X · LINE · 비-Gmail Google · 이메일 동의를 안 한 소셜)은 허용 목록(`me` · `email/change` · `delete` · `auth/**` · `legal/**` · `docs/**`) 밖 **모든 API(다른 모듈 포함)에서 `403 ACCOUNT.EMAIL_REQUIRED`**. `account` 의 MVC 인터셉터(`legal` 재동의와 같은 방식, 순서는 주소가 먼저). `me.emailRequired`(켠 앱에서만 키가 있다). **첫 이메일 등록은 재인증 없이**(주소가 한 번도 없던 계정 · 마지막 *로그인* 1시간 안 — `email.first-registration-window`; 아니면 평소의 제공자 재동의), 이미 쓰인 주소는 같은 202 + 주인에게 "이미 계정이 있어요" 메일(코드 없음). 위협 · 근거: docs/accounts.md. `apps/sample` 은 켠다(`GlobalSocialJourneyIntegrationTest` 는 주소 없는 계정의 전 생애를 보려고 `required=false` 로 돌린다; 켠 길은 `EmailRequiredJourneyIntegrationTest`). `apps/api` 는 기본 그대로.
- **`skeleton.account.contact-email.enabled`(기본 false)**: 계정 이메일과 별개의 **연락받을 이메일** 하나. 로그인 수단 · 복구 수단 · 중복 판정이 아니고 유니크하지 않다. `POST /account/contact-email` → 코드 → `…/confirm`, `DELETE`. 재인증 없음(등록 · 변경 · 삭제마다 계정 이메일로 알림). `me.contactEmail`(키는 늘 있고 꺼져 있으면 null). 계정 · 보안 메일은 늘 계정 이메일 — `MailRoutingTest` 가 받는 주소별 통수로 못 박는다. 서비스 알림 수신 주소는 platform 의 새 SPI `ContactAddresses`(연락 ?: 계정 이메일).
- **리뷰 반영 (같은 묶음, 아직 push 전)**:
  - **첫 이메일 등록의 면제가 세션 단위**가 됐다(보안): 계정의 `last_login_at` 이 아니라 *요청 세션이 로그인으로 열린 시각*(`auth` 의 새 계약 `SessionInspector`, `auth-session` 이 구현)이 창 안일 때만. 옛 세션 · 리프레시로 이어 온 세션 · 세션을 읽을 수 없는 구성은 제공자 재동의(`403 ACCOUNT.REAUTH_REQUIRED`). **프런트**: 앱을 오래 열어 둔 세션은 첫 등록에서 `socialReauth` 를 실어야 할 수 있다.
  - **`EmailRequiredInterceptor` 경로 우회 수정**(보안): `/%61pi/…` 로 403 을 건너뛸 수 있었다 — 스프링이 핸들러를 고르는 방식(디코드 후)으로 읽고(platform 의 새 `RequestPaths`), `/api/` 아래는 핸들러 종류와 무관(함수형 라우트 포함)·HEAD 는 GET 을 따른다. 같은 결함의 **속도 제한 필터**(`/%61pi/…` 가 제한을 건너뜀)도 고쳤고 `legal` 재동의 인터셉터는 함수형 라우트도 지킨다.
  - **설정 이름 바꿈**(push 전이라 호환 부담 없음): `email.include-paths` 제거, `email.exclude-paths` → **`email.extra-exclude-paths`**(더하기만 — 필수 경로는 코드에 고정, 읽지 못한 항목은 기동 실패). 인터셉터는 `account.http.enabled=false` 여도 `required` 면 등록된다.
  - **`POST /account/discard`**(새, 주소 없는 계정이 `email.required` 에서 유예 없이 즉시 버린다 · 새 에러 `409 ACCOUNT.DISCARD_NOT_ALLOWED` · 이벤트 `ACCOUNT_DISCARDED`) · 새 메일 `MailKind.EMAIL_REGISTRATION_ATTEMPT`(첫 등록에서 남의 주소를 넣었을 때 주인에게 — 가입 문구와 분리) · `AccountPurgeService.purgeNow`.
  - **연락 이메일**: 주인의 복구 동작(메일함 증명 · 비밀번호 재설정 · 변경 · 사용자의 "모든 기기 로그아웃")이 연락 이메일도 비운다(`SessionRevokeReasons.USER_REVOKED_ALL`), 계정 이메일이 없는 계정은 등록 · 변경에 `socialReauth`, 알림 문구 변경, `me.contactEmail` 은 **기능이 꺼졌으면 키가 없다**(켠 앱에서 없으면 `null`) — `MeView.contactEmail` 의 타입이 `Optional<String>?`, `ContactAddresses` 는 ACTIVE 계정의 확인된 주소만.
  - **MySQL**: 같은 주소로 두 계정이 동시에 `changeEmail` 하면 교착이 500 으로 새던 것을 `LockRetry` 로 고쳤다(진 쪽은 `EMAIL_TAKEN`). `proveMailbox` 의 같은 트랜잭션이 연락 이메일 코드도 닫는다. `scripts/check-real-providers.sh`: bash 3.2 의 빈 배열 전개 · 제공자가 되돌려 준 client id 는 앞 6글자만.
- **스키마**: `V20261008053037__account_contact_email.sql`(두 방언: `accounts.contact_email` · `contact_email_verified_at`, 널 허용, 인덱스 없음 — `migrations.lock` 에 있음). 탈퇴 익명화가 둘 다 비운다(`JdbcErasureDbTest` 표 전체 스캔 · `AccountJourneyIntegrationTest` · 업그레이드 시험이 덮는다).
- 컴파일: `Account` 에 마지막 칸 `contactEmail`, `AccountPatch` 에 `contactEmail` · `clearContactEmail`, `MeView` 에 `emailRequired` · `contactEmail`, `MailKind` 에 `CONTACT_EMAIL_CODE` · `CONTACT_EMAIL_NOTICE`, `AccountEventType.CONTACT_EMAIL_CHANGED` — `when` 을 빠짐없이 도는 코드는 가지를 더한다.

### Behaviour change — 소셜 이메일 병합은 "권위자"일 때만, 샘플 앱은 병합을 끈다 (2026-10-08)

- **문제**: Google 은 비-Gmail 주소로 만든 계정에도 주소의 주인이 바뀐 뒤까지 `email_verified: true` 를 준다. `merge-on-verified-email=true` 앱에서 옛 주인이 새 메일함 주인의 계정에 자동으로 붙을 수 있었다.
- **Behaviour change (auth-social-google)**: `OAuthUserProfile` 에 `emailAuthoritative`(기본 `emailVerified` 와 같다 — 다른 제공자는 그대로)가 생겼고 Google 은 `email_verified` 이고 (`@gmail.com`/`@googlemail.com` 이거나 ID 토큰 `hd` == 주소 도메인)일 때만 true 다. 병합 · 메일함 증명(미확인 계정의 확인 처리) · **새 계정에 주소 저장**이 이것만 본다. 권위자가 아닌 주소: 기존 계정과 겹치면 `409 ACCOUNT.SOCIAL_EMAIL_CONFLICT`(예전처럼), 안 겹치면 **주소 없는 새 계정**(예전에는 확인된 주소가 저장됐다). 새 설정 `skeleton.auth-social.providers.google.email-trust: AUTHORITATIVE`(기본) | `VERIFIED_CLAIM`(옛 동작을 명시적으로 되살린다).
- **Behaviour change (apps/api, apps/sample)**: `social.merge-on-verified-email` 을 더는 켜지 않는다(모듈 기본). 같은 이메일의 소셜 로그인은 200 이 아니라 `409 ACCOUNT.SOCIAL_EMAIL_CONFLICT` 이고 사용자는 기존 방법으로 로그인해 설정에서 직접 연결한다. 켠 하위 앱은 yml 에 그대로 두면 된다(위 권위자 규칙이 적용된다).
- **컴파일**: `SignInProof` · `OAuthUserProfile` 의 마지막 칸에 `emailAuthoritative` 가 생겼다(위치 인자 호출은 그대로 컴파일된다). 스키마 변경 없음. 설정: [config](docs/config/modules/auth-social.yml), [Google](docs/modules/auth-social-google.md), [accounts.md](docs/accounts.md) "충돌 · 병합 규칙".

### 이식 안내 — 작성자 프로필: 한 계정이 닉네임 여러 개, 서로 이어지지 않게 (2026-10-08)

하위 앱(rename-skeleton 으로 찍은 레포)이 위에서 아래로 따라 하면 된다. **켜지 않으면 아무것도 달라지지 않는다**(모듈을 끼우지 않은 앱의 응답은 덧붙는 키 `mine` · `authorRequired` 뿐이고 `apps/api` 시험은 한 줄도 바뀌지 않았다). 설계: `docs/superpowers/specs/2026-10-07-author-profiles-design.md`, 프론트 계약: `docs/author-profile-http-contract.md`, 모듈 페이지: `docs/modules/author-profile.md` · `author-profile-jdbc.md` · `board.md` · `storage.md`, `docs/accounts.md` "작성자 프로필".

**A. 켤지 정한다 — 권고: 새로 시작하는 앱(실사용 프로젝트등)은 첫 배포부터 켠다.** 켜기 전에 쓴 글은 계정 id 를 공개 작성자 id 로 내보낸 적이 있어 켠 뒤 계정의 **첫 프로필과 영영 이어진다**(켜기 전의 받은편지함 payload · 첨부 키에도 계정 id 가 남는다). 비밀이 필요한 활동은 새 프로필로 하라고 안내하는 것은 앱의 몫이다. 모듈을 다시 빼는 것은 지원하는 방향이 아니다(글은 `author_ref` 를 유지하고 이름만 사라진다).

**B. 컴파일이 깨지는 곳 (켜지 않아도 먼저 고친다).**
- platform: `AuthorCard` 가 세 번째 속성 `deleted: Boolean = false` 를 얻었다(두 인자 생성은 그대로 컴파일되고 `copy` · `component3` · `equals` / `hashCode` / `toString` 이 달라진다). 새 SPI `AuthorIdentities`(`allows(accountId, authorId, AuthorContext)`) · `AuthorAdoptionListener`(`name`, `pendingAccounts(limit, after)`, `adopt(accountId, authorId)`).
- board: **`BoardCommentNotice` 에 필수 위치 인자 `publicAuthorId` 가 `authorName` 앞에 생겼다** — 직접 만들어 쓰는 코드(자기 알림 보내기 · 시험)는 **이름 인자로 호출**하고 `publicAuthorId` 를 넘긴다(`authorName` 을 위치로 넘기던 호출은 컴파일 오류 또는 잘못된 칸이 된다). `BoardService` · `PostService` · `CommentService` 생성자가 필수 `authorRules: BoardAuthorRules` 를 받는다(자동 구성 빈은 `@ConditionalOnMissingBean`) — 손으로 조립하는 앱만 해당. `PostSummaryView` · `PostDetailView` · `CommentView` 가 `publicAuthorId` · `authorDeleted` · `mine` 을 얻었다.
- **자기 `PostRepository` · `CommentRepository` 를 두는 앱**: `Post` · `PostListItem` · `Comment` · `NewPost` · `NewComment` 의 마지막 칸 `authorRef: String? = null` 을 쓰기에 저장하고 모든 읽기에서 돌려준다. 켜는 앱은 옛 행 넘겨받기를 위해 `AuthorAdoptionListener` 도 제공한다(`board-jdbc` 는 이미 한다).
- 알림 문구를 바꾸는 앱(`BoardNotificationFormatter`): `notice.comment.authorId` 는 **계정 id** 다 — 문구에 넣으면 남의 편지함에 영영 남는다. 작성자 id 가 필요하면 `notice.publicAuthorId`.
- account: `AccountEventType.AUTHOR_LINK_VIEWED` 가 새 값이다 — 열거를 빠짐없이 도는 `when` 이 있으면 가지를 더한다. 그 밖의 `account` 변경은 없다(마이그레이션 없음).

**C. 응답이 달라지는 곳 (켜지 않아도).** 글 요약 · 상세 · 댓글 응답에 **`mine: boolean`**(호출자 *계정*이 쓴 글 — 수정 · 삭제 단추는 `authorId === accountId` 대신 이것으로), `GET /boards/config` 에 **`authorRequired`**(켜지 않으면 `false`). 둘 다 늘 실린다.

**D. 켠다 (`--modules author-profile,author-profile-jdbc`, PostgreSQL · MySQL, 메모리 저장소 없음).**
1. 의존: `author-profile` + `author-profile-jdbc`. 새 마이그레이션은 `V20261007150825__board_author_ref.sql`(board-jdbc, 두 방언: `board_posts` / `board_comments` 에 널 허용 `author_ref varchar(64)` + `(author_ref, author_id)` 인덱스; 기존 행은 NULL = 기능 이전)과 `V20261007170317__author_profiles.sql`(author-profile-jdbc). 둘 다 `migrations.lock` 에 있고 업그레이드 시험(`MigrationUpgradeIntegrationTest` · `MySqlMigrationUpgradeTest`)이 기준선 데이터 위에서 돌린다.
2. 켠 뒤의 board: 응답 `authorId` 는 **프로필 id**(`prf_…`; 아직 안 넘겨받은 옛 행은 `pending:p<번호>` / `pending:c<번호>`)이고 계정 id 는 어떤 응답에도 없다. `POST …/posts` · `…/comments` 는 본문 **`authorId`** 가 필수(없으면 `400 BOARD.AUTHOR_REQUIRED`, 남의 · 없는 · 지워진 · 모양이 틀린 id 는 한 가지 답 `403 BOARD.AUTHOR_NOT_ALLOWED`; 모듈이 없는 앱에 `authorId` 를 보내도 같은 `403`). `PATCH` 는 작성자를 바꾸지 못한다. 권한 · `mine=true` 목록 · 알림 수신자 · 한도 · 반응은 계정 기준 그대로다. 댓글 알림 payload 의 `authorId` 는 공개 id 다.
3. 프로필: `GET/POST /api/v1/author-profiles`, `PATCH/DELETE /{id}`, `GET /config`. 계정당 5개(`max-per-account`), 만들기 30일에 5번(`create-limit` · `create-window`, 지운 것도 센다 — 한도는 잠금 안에서 센다), 이름 바꾸기는 계정의 닉네임 변경 한도를 모든 프로필 합산으로. 지우기는 즉시 · 되돌릴 수 없다(글은 "삭제된 사용자"). 첫 프로필은 첫 `GET` 에 계정 닉네임을 한 번 복사해 만들어지고 그 계정의 옛 글을 넘겨받는다(`adopt-on-startup` 기본 켜짐). 관리자 연결 조회는 `admin.enabled`(기본 꺼짐, `ADMIN` 만, 감사 `AUTHOR_LINK_VIEWED`; 감사가 남는 길(`account.audit.enabled`)이 없으면 배포 가드가 경고).
4. 첨부(`storage`)를 같이 쓰면: **`skeleton.storage.web.key-owner: OPAQUE`** + 비밀 `<P>_STORAGE_WEB_KEY_SECRET`(32자 이상, 선언의 `secrets:`; 짧으면 기동 실패) — 배포 선언에서 바꿀 것 표: [docs/deploy.md §11](docs/deploy.md)가 필요하다 — 키가 `<prefix>/o/<uuid>.<mac>/file[.<확장자>]` 가 되어 계정 id 도 원래 파일 이름도 없다(알려진 확장자만 남는다). 비밀을 바꾸면 이미 발급한 `OPAQUE` 키가 소유 확인에서 떨어지니 **서버를 옮길 때 같이 들고 간다**. 새 빈 `StorageKeyOwnership.owns(accountId, key)` 를 앱의 첨부 검사에 쓴다(`apps/sample` 의 `OwnAttachmentKey` 가 그렇게 바뀌었고 `OwnedKeys.isOwnedBy` 는 없어졌다). `ACCOUNT_ID`(기본)에서도 **동작이 바뀌는 한 가지**: 소유 확인이 접두사 `uploads/<계정 id>/` 만 있는 키를 `404` 로 거절한다(예전 `startsWith` 는 통과시켰다).
5. 새 프로젝트는 `scripts/new-project.sh --modules author-profile,author-profile-jdbc`; 카탈로그 항목 `author-profile` · `author-profile-jdbc`, 설정 조각 `docs/config/modules/author-profile.yml`. `apps/sample` 이 모두 켠 예다(`key-owner: OPAQUE`, 배포 선언의 storage 비밀, 로컬 · e2e · 시험의 고정 더미 비밀).

**E. 검증 — 켜는 앱이 자기 앱으로 옮길 시험.** `apps/sample/src/test/kotlin/.../leak/` 와 `src/test/resources/leak-seeds.yml` 이 연결 누출 스캔이다: 진짜 PostgreSQL · 보안 체인에서 Y(일반) · Z(비로그인) · 운영자가 읽을 수 있는 모든 경로(받은편지함 · SSE 이벤트 · 오류 · 검색 · OpenAPI 포함)에 X 의 계정 id · 이메일 · 톰스톤 · 계정 이름이 없고 프로필 조각이 **값으로** 겹치지 않음을 삭제 · 정지 · 탈퇴 유예 · 두 가지 지우기 경로 뒤에도 보며, `board*` · `notification*` · `author_profile*` 의 모든 열을 공개 / 비공개로 분류해 새 열이 조용히 계정 id 를 담지 못하게 한다(MySQL 은 열 목록). **앱이 새 표 · 읽기 경로를 더하면 `AuthorLinkColumns` 의 표와 `LeakSweep` 의 경로에 적는다** — 스켈레톤의 스캔은 샘플 앱의 경로만 안다. 변이 확인 기록: `docs/modules/author-profile.md`. 작성자 빈이 없는 board 의 응답 키는 `NoOptionalGoldenKeysTest` 가 `e76e8e7` 기준으로 고정한다.

**남는 위험** (스펙 §14): 문체 · 활동 시간 · 관심사 같은 행동 상관, 탈퇴 · 정지 때 프로필이 같은 순간에 사라지는 것, 관리자 조회의 로그 `traceId` 결합과 감사 행의 `by` scrub, 만들기 한도의 `Retry-After` 가 창 전체 길이인 것, 같은 `OPAQUE` 키를 API 직접 호출로 두 프로필의 글에 싣는 것, 사진 내용(EXIF)은 앱의 몫.

### Frozen migrations — `migrations.lock`, upgrade tests, no silent local wipe
- **`migrations.lock` + `scripts/migrations-lock.pl`**: path + sha256 of every Flyway migration the repository ships (apps and modules, both dialects, `src/main`), sorted, plus a `baseline <version>` line. **From this commit on the locked files are never edited or deleted — the next change is a new `V` file.** `--check` fails on a changed or missing locked file ("이미 배포됐을 수 있는 마이그레이션은 고치지 않는다 — 새 V 파일을 추가하라 …"), on a new file that is not locked yet (`perl scripts/migrations-lock.pl` adds new files only) and, with its own message, on a new file whose version falls between locked versions of the same dialect (out-of-order). A changed hash is accepted only by `--rewrite <path>` (and a CHANGELOG line); `--regenerate` is for `new-project.sh`.
- **Checks**: `modules/migration-flyway` `MigrationLockTest` (runs in `./gradlew build`; also guards the script's behaviour on temporary trees), a fast `perl scripts/migrations-lock.pl --check` step in `.github/workflows/ci.yml`.
- **`scripts/new-project.sh`** writes a fresh lock for the stamped project (`--regenerate` after rename: only the files that project really has, its own dialect for `apps/api`); `scripts/test-new-project.sh` asserts it for the default and the `--db mysql` combination.
- **Upgrade tests** (`apps/sample`): `MigrationUpgradeIntegrationTest` (PostgreSQL, every module's migrations on one database, the app's repositories read and write the old rows) and `MySqlMigrationUpgradeTest` (MySQL, raw rows, the repo's mysql folders) — migrate to the lock's `baseline`, insert representative rows for every module, migrate to the latest, assert. Any new migration now runs over existing data (a `NOT NULL` column without a default fails).
- **Local databases are no longer wiped silently**: `skeleton.migration.clean-on-validation-error` is `false` in `application-local.yml` of `apps/api`, `apps/sample` and `apps/workbench` (the module setting is unchanged and still defaults to `false`; `SKELETON_MIGRATION_CLEAN_ON_VALIDATION_ERROR=true` turns the old behaviour on for one run). A changed applied migration stops startup with `FlywayValidationFailureAnalyzer` (undo the edit and add a new file, or drop the local DB volume and start again).
- **Docs**: `docs/schema-management.md` "When you may edit a migration" rewritten (table of cases, exception procedure, baseline, local databases); `capabilities.json` gains `script-migrations-lock`.
- **Behaviour change**: editing a locked migration used to be fine locally (the DB was wiped); now it fails the build and the local start. Existing local databases stay as they are.

### Review fixes for the nickname work (independent review + live QA, 2026-10-07)

- **Contract changes the frontend must know** (docs/account-http-contract.md "FINAL-5 review changes", R1–R9): `POST /auth/verify-email` takes an optional `displayName` and a nickname clash (`409`) keeps the attempt; `resendAvailableAt` may be `null` (no resend left); nickname changes are limited (`429`, `display-name.change-limit` 10/day); `displayName: ""` is `Required`; the "already registered" mail carries no token by default (`mail.forgot-path`, opt-in `sign-up.existing-account-mail.include-credentials-links`); IPv6 addresses are canonical (`::1`); comment notifications carry `authorId` only; `ACCOUNT.ERASURE_IN_PROGRESS`.
- **Nickname rules are a replaceable bean** (`DisplayNameRules`, default `DefaultDisplayNameRules`): invisible characters (CGJ, variation selectors, Default_Ignorable) can no longer make the same visible name a different key — the key drops them; ZWJ emoji sequences and variation selectors after a visible character are allowed in the display string. A reserved word can no longer come in as a provider name.
- **Erasure**: a refused unsuspend/suspend is a `409` without an event; an administrator erase whose first listener fails releases its claim (`AccountRepository.releaseErasureClaim`, default no-op), a later failure keeps it and the same erase call finishes it.
- Sign-up: form-only errors precede the per-IP allowance; unknown resend ids get a decoy window derived from the id (stable inside a cooldown); `account-jdbc` retries deadlock / lock-timeout losers at the outermost transaction. `auth-magic-link`'s `MagicLinkIssuer` follows `http.enabled`. **No migration was added or changed.**

### Nicknames on the board — `AuthorDirectory`, `authorName` / `authorTag`, display-name modes (contract FINAL-5)
- **platform `AuthorDirectory`** (`resolve(ids, AuthorContext(source, scope)) -> Map<id, AuthorCard(name, tag)>`, `AuthorDirectory.NONE`): the place `board` and `account` meet without knowing each other (like `AccountErasureListener`). `account` registers the default (`AccountAuthorDirectory`, `@ConditionalOnMissingBean`, one `where id in (…)` lookup); an app bean of the same type replaces it — e.g. a different nickname per fandom, keyed by `AuthorContext.scope` (the board code). Without any bean the names are `null`. `FieldValidationException(field, code, message)` is a new platform exception: `400 COMMON.VALIDATION_FAILED` with `errors[]` like Bean Validation.
- **board**: post summary, post detail and comment responses gain **`authorName: string | null`** and **`authorTag: string | null`** (keys always present; `authorId` and `authorDeleted` stay). One directory call per request (list / thread collect distinct author ids — `AuthorNamesTest` counts the calls); a tombstoned author is never looked up; a failing directory costs only the names. (The comment notification payload does NOT carry the name — an inbox row outlives the author's erasure; the reader resolves `authorId`.) New bean `AuthorNames` (`@ConditionalOnMissingBean`); no schema change, `board` does not depend on `account`.
- **account `skeleton.account.display-name.*`**: `uniqueness` `NONE` (default) | `UNIQUE` | `TAGGED` (4-digit tag, `Ann#0417`), `required-on-sign-up` (`400` field `displayName` — same answer for a registered and a new address), `fallback` `NONE` | `GENERATED` (`user-1a2b3c`, random, never from the email), `reserved: []` (administrators and seeds exempt). Rules for every nickname (`DisplayNameRules`): trim, fold spaces, 1..60 code points, no control / invisible characters, no `#` `@`, no `deleted:` prefix, NFKC + lower-case comparison key. Provider / seed names are fixed instead of refused; a taken provider name under `UNIQUE` is replaced by the generated one (a social sign-up never fails over a nickname). `409 ACCOUNT.DISPLAY_NAME_TAKEN` at verification completion and on `PATCH /account/me`; the sign-up request itself stays a uniform `202`. `GET /account/me` and the admin views gain `displayTag`. A nickname is held during the deletion grace and freed when the account is erased.
- **Schema (edited in place, nothing deployed)**: `accounts.display_name_key varchar(255)` (MySQL `utf8mb4_bin`), `accounts.display_tag char(4)`, unique `(display_name_key, display_tag)` on both dialects — the same for every mode (`NONE` stores the key with a NULL tag, `UNIQUE` the tag `0000`, `TAGGED` `0001`..`9999`; NULLs never collide). Switching mode on a DB that already has accounts: docs/accounts.md "닉네임" (do-nothing is safe; backfill SQL for both dialects).
- **`AccountRepository` gains** `setDisplayName(id, name, key, tag, now)`, `namesOf(ids)`, `displayTagsOf(key)`; `AccountPatch.displayName` is **removed** (a name now always travels with its key and tag); `Account` gains `displayNameKey` / `displayTag`; `insert` also refuses a (key, tag) clash. `AccountCore` gains `names` / `placeName` / `insertNamed`. `MeView` gains `displayTag`.
- **`apps/sample`** turns on `uniqueness: TAGGED`, `required-on-sign-up: true` and `deletion.self-restore: true` (`fallback` stays `NONE`: an account made without a name — magic-link sign-up, a provider that gives none — is asked for one by the frontend) (its tests now sign up with a `displayName`, and a login during the grace is `403 AUTH.ACCOUNT_DELETION_PENDING`); `apps/api` keeps the module defaults (no board, no consumer of a nickname). The `mail.login-path` default `/login` matches react-skeleton `apps/sample`'s route.
- **Tests**: `DisplayNameRulesTest`, `DisplayNameFlowsTest`, `DisplayNameWebTest`, `DisplayNameTaggedWebTest`, `AccountAutoConfigurationTest`, `JdbcDisplayNameDbTest` (both dialects), `AuthorNamesTest`, `BoardAuthorNamesWebTest`, `BoardNotificationTest`, `FieldValidationExceptionTest`, `AuthorDirectoryTest`, the sample journey / board tests.
- **Behaviour change**: board responses and `GET /account/me` / admin items gain fields (additive). Sign-up now **refuses** a nickname the rules reject (`#`, `@`, invisible characters, `deleted:`) with `400` where it used to store it; `PATCH /account/me` likewise (a name over 60 characters or blank was already `400`). Social / seed names are fixed silently. Apps with their own `AccountRepository` must implement the three new methods and stop using `AccountPatch.displayName`; apps with their own board services construct `PostService` / `CommentService` with an `AuthorNames`. **Existing databases** that applied the earlier `accounts` migration: `flyway repair` does not add the columns — see docs/accounts.md "닉네임" (`alter table` + the key backfill).

### Review fixes for the erasure work + code countdowns, revived resend, richer "already registered" mail (contract FINAL-4)
- **Erased rows are never written again** (`AccountRepository.update` / `updateUnlessLast` / `changeEmail` / `addIdentity*` refuse `ERASED`; `ProfileService.update` checks first): an access token that outlived the erasure can no longer put a display name into the row, a racing unsuspend cannot resurrect it.
- **Erasure is claimed before the listeners run** (`AccountRepository.claimErasure`, column `accounts.erase_claimed_at`): a cancel / restore / unsuspend that reads a slower clock can no longer win after board tombstones and inbox deletion already ran. A failed administrator erase is `503 ACCOUNT.ERASURE_RETRY` (was a 500), a changed status `409 ACCOUNT.NOT_SUSPENDED` (was a silent 204).
- **Sign-in paths**: a password-only account in its deletion grace reaches the pending state by magic link (it was `410`), no link is mailed after the grace; a suspended account gets nothing attached and no login recorded by magic link / merging social sign-in; the login recorded after a cancel names the real sign-in method (`DeletionService.cancelWithMethod`).
- **Re-registration blocks** also stop email change (at confirmation) and identity linking; the block key falls back to the JWT secret only with a `DeployGuard` warning for apps that enable the admin API (`<P>_ACCOUNT_BLOCKS_SECRET`, declared under `secrets:` — see the table in docs/deploy.md §11; **rotating the JWT secret lifts every block when the key is derived**); `AccountProperties.Blocks.toString` hides the secret; the module no longer ships a compiled-in block key (`AccountBlocks.local` is random per instance).
- **`email-verification=false` + restore / cancel / unsuspend** returns the account `ACTIVE` (`AccountCore.reopenedStatus`), not `PENDING_VERIFICATION`.
- **`account-jdbc` `purge`** (DELETE mode, forced erase) scrubs tokens, codes and the audit IP/detail like `erase` does; the maintenance lease is released only with the owner token that took it (`account_locks.owner`); `ErasureRequest.accountKept` (unused) is removed.
- **Code windows (contract FINAL-4)**: `expiresAt` + `resendAvailableAt` (ISO-8601 instants) in the 202 bodies of `POST /account/sign-up`, `/account/verification/resend`, `/account/email/change`, `/account/reauth/confirmation`, `/account/delete/confirmation` — same shape and computation whether or not a mail went out or the address has an account. The platform CORS default now exposes the **`Date`** response header (server clock for cross-origin frontends).
- **Resend revives an expired sign-up attempt** (new code, same `signUpId`, same limits: 3 resends, 30 s cooldown, 3 mails and 40 guesses per address per hour — the brute-force arithmetic in docs/accounts.md is unchanged). `ChallengeStore.replaceCode` no longer requires an unexpired row.
- **Every 6-digit code is valid 10 minutes**: `email-change.ttl` and `deletion.confirmation-ttl` default `30m` → `10m` (sign-up was already 10). The reset link (30 min) is unchanged.
- **"You already have an account" mail** carries the login page link (`mail.login-path`, default `/login`), one sentence per sign-up method (ko / en), a password-reset link (the normal reset token and reset budget) and — with `auth-magic-link` — a one-time sign-in link (`MagicLinkIssuer`, same per-address budget as a link request). Mail golden files updated. Without the magic-link module the line is absent; `account` does not depend on it.
- **Tests**: `ErasedRowStaysErasedTest`, `ErasureClaimTest`, `SignInDepartedAndFrozenTest`, `BlockedAddressBypassTest`, `AccountMaintenanceLeaseTest`, `CodeWindowTest`, `AlreadyRegisteredMailTest`, `AlreadyRegisteredTemplateTest`, `CodeLifetimeTest`, `AccountBlocksKeyTest`, and the DB tests in `JdbcErasureDbTest` / `JdbcAccountMaintenanceLeaseDbTest` (both dialects); the planted-value scans now assert that every planted value is found before the erasure (`AccountJourneyIntegrationTest` also plants an old-address reset token).
- **Behaviour change**: the 6-digit code lifetimes above (10 min), the `202` bodies of the five endpoints (new fields, nothing removed), `410` → `403 AUTH.ACCOUNT_DELETION_PENDING` for a password-only account in its grace on a magic link, `ACCOUNT.REGISTRATION_BLOCKED` on email-change confirmation / social link.
- **Behaviour change for apps with their own `AccountRepository` / lease**: `AccountRepository` gains `erase(id, now, forced)` and `claimErasure(id, now, forced)` and `purge(id, now, forced)` has a new parameter (their code no longer compiles until they implement / adapt them; an own repository must also keep tokens, codes and audit IP/detail out of an erased row — the module's `erase` does it inside its transaction, so apps that replaced `OneTimeTokenStore` / `ChallengeStore` clear their own tables there); `AccountMaintenanceLease.tryAcquire` returns an owner token (`String?`) and `release(name, owner)`; `ChallengeStore.replaceCode` semantics (expired rows allowed).
- **Existing databases** that applied the earlier version of the `accounts` migration (the files were edited in place): `flyway repair` alone does **not** add `accounts.erased_at` / `erase_claimed_at` — run repair + `alter table accounts add column erased_at …, add column erase_claimed_at …` + create `account_blocks` and `account_locks` (with `owner`) as in the migration, or `clean` a local database.

### Account erasure keeps the row (owner decision) — anonymise instead of delete, frozen suspensions, self-service cancel
- **`skeleton.account.deletion.mode: ANONYMIZE | DELETE`, default `ANONYMIZE`**: after the grace the account row stays with the new terminal status `ERASED` (`id`, `created_at`, `deleted_at`, `erased_at` only) so references from other tables never dangle; email, name, locale, time zone, suspended reason, last login, sign-in methods (password hash, provider subjects), roles, tokens, codes, pending email changes and the IP/detail of the account's audit rows are removed **in one transaction** (`AccountRepository.erase`; `purge` stays for `DELETE`). `accounts.email` is NULL-able-unique, so the address is free for a new sign-up, which gets a **new** account id (proven on PostgreSQL and MySQL). `ERASED` can never log in, be restored (`410 ACCOUNT.ERASED`), be granted roles, be found by email or appear in `me`; the admin list leaves it out unless `?status=ERASED`. Migrations edited in place (both dialects): `accounts.erased_at`, tables `account_blocks`, `account_locks`.
- **Suspension freezes (owner)**: a suspended account cannot request deletion (`ACCOUNT.SUSPENDED_CANNOT_DELETE`); one suspended during its grace is not erased until an admin lifts it (deletion resumes with a fresh grace) or erases it (`POST /admin/accounts/{id}/erase`, SUSPENDED only). Its sign-in methods stay, so the same email / provider subject cannot start over; a sign-up code cannot take over a suspended unproven account (`ACCOUNT.REGISTRATION_BLOCKED`). An admin erasure leaves **hash-only re-registration blocks** (HMAC-SHA256 with `skeleton.account.blocks.secret`; `blocks.retention` default until removed; `GET/DELETE /admin/accounts/blocks`) — the sign-up request still answers 202 identically, only someone who proves the mailbox / provider account is refused. Personal-data retention to mention in the privacy policy: docs/accounts.md "정지는 박제다".
- **Self-service cancel (`deletion.self-restore`, default `false`)**: a correct sign-in (password, magic link, social) of an account in its grace answers `403 AUTH.ACCOUNT_DELETION_PENDING` with `data.purgeAfter` + a single-purpose `restoreToken` (15 min, created only after the authentication succeeded); `POST /account/delete/cancel {restoreToken}` restores the account and returns the login response, mails a notice, publishes `DELETION_CANCELLED`. Not for suspended accounts. `auth`: `LoginBlock.DELETION_PENDING`, `AuthAccount.blockData` (lazy), `AccountBlockedException(block, data)`. New mail kind `DELETION_CANCELLED` (13 kinds, golden files). Contract: docs/account-http-contract.md §8.
- **Maintenance**: `skeleton.account.cleanup.expired-retention` (default `1d`, was a hard-coded constant; expiry is enforced on read regardless); the periodic purge is single-flight across instances through a short lease (`AccountMaintenanceLease`, `account_locks` row in `account-jdbc`; with the job queue only one instance enqueues per interval); one account that fails no longer aborts the batch.
- Tests: `AccountErasureTest` · `FrozenAccountTest` · `SelfRestoreTest` · `SelfRestoreWebTest` · `MagicLinkSelfRestoreWebTest`, `JdbcErasureDbTest` · `JdbcAccountBlockDbTest` · `JdbcAccountMaintenanceLeaseDbTest` (both dialects; `PlantedDataScan` looks for the planted email / name / provider subject / IP / password hash in **every column of every table**), `AccountJourneyIntegrationTest` (same scan across all modules of `apps/sample`).
- **Behaviour change**: after the grace the account row is no longer removed by default — set `deletion.mode: DELETE` for the old behaviour. Stamped projects that applied the old `accounts` migration need `alter table accounts add column erased_at …` and the two new tables.

### Flaky tests under shared-host load — two root causes, both ours
- **`ExternalHttpClientTest` `PrematureCloseException` / stray 404**: test servers bound the wildcard address (`InetSocketAddress(0)`); on macOS that succeeds even when another process listens on the same port at 127.0.0.1, and connections to 127.0.0.1 then reach the other process. Reproduced with a loop of the same setUp / one GET / tearDown under 10 busy loops: **9 failures in 9300 iterations (wildcard; kinds: PrematureCloseException, ExternalHttpStatusException 404, UnsupportedMediaType) → 0 in 6000 (127.0.0.1)**; no port was ever reused, so pooled-connection reuse is ruled out. Fixed in the five tests that used the wildcard (platform, json, google/kakao/naver); `TestServerRulesTest` forbids the shape.
- **Testcontainers Ryuk initialisation error (`notification-jdbc`, recipe-community)**: Ryuk's start-up wait defaults to 30 s and a busy host needs longer (observed `ryuk started in PT30.35S`); the first DB test then dies with `ExceptionInInitializerError` and every later one with `NoClassDefFoundError` (34/34). Root `build.gradle.kts` sets `TESTCONTAINERS_RYUK_CONTAINER_TIMEOUT=120` for every Test task (`TestcontainersTimeoutsTest`); `DbTestDatabase` containers are `by lazy`. Not reproduced naturally on a quiet host (Ryuk starts in ~1 s); the chain was reproduced by forcing the wait to 0 (`Could not connect to Ryuk`, 4/4 failed) and is gone with the build setting (see docs/testing.md).

### DB not ready at startup (found in a real homeserver deploy)
- `persistence-jdbc` `DatabaseUnavailableFailureAnalyzer`: a connection failure while starting (refused / unknown host / server starting up / timeout) is reported as `Cannot connect to the database at <host>:<port> during startup: …` plus the likely causes (DB still starting, wrong `SPRING_DATASOURCE_URL`, network) — never credentials; the missing-dialect analyzer stays separate.
- Opt-in `skeleton.persistence-jdbc.startup-wait.{enabled,timeout,interval}` (module default off) retries the first connection before the context starts; `apps/api` and `apps/sample` enable it (60s / 2s; their test configs disable it). `scripts/test-deploy-contract.sh` A2 starts the app before the DB exists: it comes up without a restart once the DB appears, and fails with the readable message (no URL credentials) when it never does. See docs/deploy.md §3.

### BREAKING (unreleased) — module tables lose the `skeleton_` prefix (owner decision; full old → new list: `docs/table-names.md`)
- Every module table, index, constraint and migration description drops exactly the `skeleton_` token: `skeleton_accounts` → `accounts`, `skeleton_account_identities` → `account_identities`, `skeleton_auth_sessions` → `auth_sessions`, `skeleton_auth_refresh_tokens` → `auth_refresh_tokens`, `skeleton_boards` / `skeleton_board_*` → `boards` / `board_*`, `skeleton_jobs` → `jobs`, `skeleton_alerts` → `alerts`, `skeleton_notification_inbox` → `notification_inbox`, `idx_skeleton_x` → `idx_x`, `uq_skeleton_x` → `uq_x`. No name deviates from "prefix removed"; none is a reserved word in PostgreSQL or MySQL 8.4.
- Nothing was deployed, so the migration files were edited **in place on both dialects** (files renamed to the new description, versions unchanged) — no rename migrations. A local database that applied the old files: `flywayClean` / recreate it.
- **Projects stamped earlier** (they keep the old tables and cannot edit applied migrations) need rename migrations: one `alter table … rename to …` / `alter index … rename to …` / `alter table … rename constraint …` per row of `docs/table-names.md` (MySQL: `rename table`, `alter table … rename index`), then take this version of the module sources (repositories use the new names).
- `scripts/rename-skeleton.sh`: the `skeleton_jobs` exception is gone; the leftover scan now fails on any remaining `skeleton_` identifier in SQL/Kotlin; the refresh cookie default `skeleton_refresh` (not a table) becomes `<prefix>_refresh` in a stamped project. `MigrationFileRules` (`RepositoryMigrationsTest`) fails the build when a migration name or description carries `skeleton_` again. `scripts/test-new-project.sh` checks both.
- jOOQ: generated table classes are `Jobs`, `Accounts`, … (no `Skeleton` prefix).

### Global social login — LINE · X · generic OIDC, PKCE end to end (contract: `docs/account-http-contract.md` "FINAL-3 + social PKCE")
- **PKCE (S256) + nonce in `auth-social`**: providers declare `pkce` / `nonce` (`REQUIRED | SUPPORTED | UNSUPPORTED`); `codeVerifier` / `nonce` ride on `POST /auth/social/{provider}/login`, `POST /account/identities/social/{provider}` and every `socialReauth`; checked BEFORE the provider (and before a re-auth proof) is touched: `400 AUTH.SOCIAL_PKCE_FAILED` / `AUTH.SOCIAL_NONCE_FAILED`, new `401 AUTH.SOCIAL_ID_TOKEN_INVALID`. `GET /auth/methods` social entries gain `pkce`, `nonce`, `authorize{url,scopes,params}`. `OAuthProvider` gains `pkce`, `nonce`, `autoEnabled`, `publicClientId`, `publicRedirectUri`, `authorize`, `fetchProfile(OAuthCodeExchange)` (all defaulted — existing providers unchanged); `OAuthUserProfile.avatarUrl`; `OAuthTokenErrors` classifies token endpoint errors. Google: `pkce=SUPPORTED` (forwards `code_verifier`; web-client enforcement is 확인 필요).
- **`auth-social-oidc`** (new): generic OpenID Connect provider from properties — several providers per instance, discovery (cached, stale-on-error, startup validation only for enabled providers), explicit endpoints, JWKS cache with key rotation + refresh cooldown, ID token validation (RS256/ES256/HS256 allow list, `iss`, `aud`/`azp`, `exp`/`nbf` + skew, `nonce`), userinfo fallback, claim mapping, `email-trust`. **LINE preset** (`providers.line.client-id` / `client-secret` only): HS256 web-login tokens verified with the channel secret, PKCE + nonce required, email never treated as verified.
- **`auth-social-x`** (new): X OAuth 2.0 Authorization Code + PKCE (required), confidential client (Basic), `GET /2/users/me`, optional `users.email` / `confirmed_email` (never verified by default), 429 with `x-rate-limit-reset`.
- **`account`**: one-letter sign-in method codes are allowed (`x`); `SocialReauth` / `LinkSocialRequest` / `SocialReauthRequest` carry `codeVerifier` + `nonce`; address-less LINE/X accounts live the whole lifecycle (`GlobalSocialJourneyIntegrationTest`).
- **Wiring**: `apps/sample` gets google + oidc + x (provider entries exist only when a client id is configured; `SocialDefaultsIntegrationTest`), capability entries + decision row, `docs/deploy.md` §7 rows, module pages with console checklists, `.env.example`, `scripts/test-new-project.sh` section 7b.

### Mail templates + real-provider readiness (2026-10-07)
- **HTML account mails**: every account mail kind (12) now ships a table-based, inline-CSS HTML alternative next to the text part (ko/en): large monospace code block for code mails, one button + raw URL for link mails, preheader, footer ("ignore if you did not request this", service name, support address). Brand by configuration only: `skeleton.account.mail.brand.{service-name,logo-url,accent-color,support-address,footer}`, `html-enabled=false` = text only. SPI: `AccountMailLayout` (frame; receives raw values and escapes itself) and `AccountMailTemplates` (copy). Hostile values are escaped (property-style test), placeholders are expanded in one pass, subject/recipient/reply-to line breaks are rejected (`MailMessage`) or flattened (subject). Golden files (`src/test/resources/mail-golden`, `UPDATE_GOLDEN=1`), `./gradlew :modules:account:mailPreview`, a real SMTP round trip against mailpit (`SmtpMailSenderMailpitTest`, skipped when mailpit is absent).
- **Fix — documented social env var names did not bind**: `<P>_AUTH_SOCIAL_PROVIDERS_<X>_CLIENT_ID|CLIENT_SECRET|REDIRECT_URI` (docs/deploy.md, `secrets:`) never reached `AuthSocialProperties` (Map values + env underscores) so a deploy booted with `clientId must not be blank`. `AuthSocialEnvironmentAliasPostProcessor` rewrites those names to dotted properties.
- Social token-exchange rejections log `provider/status/error/error_code` (never the code or secret) — the user only sees `INVALID_AUTHORIZATION_CODE`. Startup log line `account sign-in methods: …; social: …; mail: …`.
- `apps/sample` adds `auth-social-google|kakao|naver` (off until `SKELETON_AUTH_SOCIAL_PROVIDERS_<X>_ENABLED=true`); `scripts/dev-sample.sh` reads `.env.local`; `scripts/check-real-providers.sh`; guide `docs/real-provider-setup.md`.

### Legal documents and consent records — new modules `legal` + `legal-jdbc` (HTTP contract `docs/legal-http-contract.md`, model `docs/legal.md`)
- **`legal`**: document types are string codes (`terms`, `privacy` by default; apps add `marketing`, `age`, `refund` …); the app ships `manifest.json` + `<type>/<version>.<locale>.md` (`skeleton.legal.location`, default `classpath:legal/`); versions have an effective date and a status (`DRAFT` / `REVIEWED`); `{{fact}}` placeholders are filled from `skeleton.legal.facts.*`; a safe markdown subset is validated at start (no raw HTML, images, unsafe link schemes); the hash is sha256 of the normalised source per locale. Without a manifest the module serves its own **TEMPLATE** ko/en documents (`terms`, `privacy`, `marketing`) which a `DeployGuard` refuses in stage/prod unless replaced or acknowledged (`skeleton.legal.acknowledge-template=true`); the guard also refuses a `DRAFT` with an effective date and missing facts (names only, never values).
- **Hash pinning**: `REVIEWED` versions must declare their hashes; an append-only ledger (`legal_document_versions`, trigger-protected) pins every (type, version, locale) at first start — a published text/effective date that changes, a published version that disappears, or a draft promoted in place fails the start with a readable message that names the version and says "add a new version".
- **Consent records**: append-only events keyed by **subject** (`subjectType` + `subjectId`, default `account` + account id) with optional `referenceId` (an order): type, version, content hash, locale shown, time, source (`sign-up` / `consent` / `re-consent` / `checkout` / `withdraw`), client IP and user agent (configurable; scrubbed after `record.personal-data-retention`, default 365d). `requireCurrent(subject, types)`, idempotent `record` (sequence number in the unique key — 16 racing threads leave one row, tested on PostgreSQL and MySQL), withdrawal of optional documents as its own event, previous-version grace window (`previous-version-grace`, default 0), per-subject daily cap, history / admin / export, `AccountErasureListener` (default `ANONYMIZE`: tombstone subject, no IP/UA, proof kept; `DELETE` removes the rows after anonymising).
- **HTTP** (`/api/v1/legal`, opt-in like other modules): public `GET /documents` · `GET /documents/{type}?version=&locale=` (ETag, `Cache-Control: public`), signed-in `GET /consents/me` · `POST /consents` · `POST /consents/{type}/withdraw` · `GET /consents/me/history`, admin `GET /admin/consents` · `GET /admin/documents`. Opt-in re-consent filter (`skeleton.legal.reconsent.enabled`) answers `403 LEGAL.RECONSENT_REQUIRED` with the missing list on real endpoints (legal/auth/account excluded).
- **`account` bridge without a dependency either way**: `SignUpConsentGate` (new, in `platform`) — `POST /account/sign-up` may carry `consents: [{type, version, locale?}]` (max 8); with `legal` present a missing/stale/unknown claim is `400 LEGAL.CONSENT_REQUIRED` (checked from the request body only, so the answer is the same for new / in-flight / registered addresses); the claims ride on the sign-up attempt and are recorded when the code is verified, **in the same transaction as the account** (`AccountTransaction`, new in `account`, implemented by `account-jdbc`). Social / magic-link first sign-ins have no consent at creation: the re-consent filter and `GET /consents/me` make the frontend collect it before the session is usable (documented in the contract).
- **Wiring**: `apps/api` (starter) and `apps/sample` carry `legal-jdbc` (turn-key: terms + privacy + (sample) marketing documents, sign-up consent, re-consent on); the starter's sign-up now needs `consents` for `terms` + `privacy` (`template-1`); `apps/workbench` has it on the class path with the auto-configuration off (like `account`). Local profiles switch the filter off (seed accounts never consented). Deploy: `docs/deploy.md` §10 and `scripts/test-deploy-contract.sh` D step (acknowledge the template for the trial deploy; without it the guard names `skeleton.legal.acknowledge-template`). MySQL needs `log_bin_trust_function_creators=1` (or no binlog / SUPER) for the trigger migration — set in the MySQL test containers and the `new-project.sh --db mysql` template.
- **Tables** (no `skeleton_` prefix, owner decision): `legal_consents`, `legal_document_versions`, migration `V20261006174411__legal.sql` for both dialects.
- **Tests**: `modules/legal` (unit, MockMvc, auto-configuration, `noOptionalTest` without Spring Security), `modules/legal-jdbc` `dbTest` (PostgreSQL + MySQL), `modules/account` `SignUpConsentTest` / `SignUpConsentWebTest`, `account-jdbc` `JdbcAccountTransactionDbTest`, `apps/api` `LegalStarterIntegrationTest`, `apps/sample` `LegalJourneyIntegrationTest`.

### Account — confirmation review of the verification-code design (2026-10-07; HTTP contract unchanged, see "FINAL-3 clarifications")
- **C1 email-change codes share the per-address buckets of sign-up**: open (`signup:email`, 5/h), mail (`verification:email`, 3/h) and a new guess counter (`verification.guesses-per-email`, default 40/h, `guess:email`) are per TARGET address across sign-up attempts and email-change challenges of any number of accounts -> at most 40 guesses / hour / address (0.004 % per hour, median ~2 years to a hit; was 25 per account per hour). An over-budget email change is answered and displayed identically and stores a challenge no code can win. `email/change/confirm` is limited per IP (same bucket as `verify-email`) and per address. An email change no longer triggers the first-admin bootstrap.
- **I1** a used refresh token goes to the reuse rule before the rotation limiter. **I2** resend reissues for an address that has a verified account exactly as for a free one. **I3** no code/link in any mail subject; log-leak tests cover every code/link mail kind through the real mailer including the SMTP failure path. **I4** every per-IP limiter keys on `ClientIps.limitKey` (IPv6 /64): sign-up, resend, verify, forgot, magic link, login, email-change confirm; `LoginAttempt.limitKey`, `PasswordLoginService.login(..., limitKey)`.
- **I5** `AccountRepository.changeEmail(..., expectEmailVerified)` (+ `STALE`) and `addIdentityIfEmailVerified` re-check `email_verified` under the account row lock; the email-change challenge records the state it was requested in; the `proveMailbox` transaction also deletes the account's open codes and the address's sign-up attempts.
- **Minor**: `Locale.ROOT` for codes; session codes check the session before spending an attempt (another session cannot burn the owner's 5 guesses; a new request still replaces the open one - documented); `LOGIN_SUCCESS`/`lastLoginAt` after token issuance (`RegistrationService.recordSignIn`); conditional password-hash upgrade (`AuthAccountRepository.upgradePasswordHash(id, new, old)`, `updateIdentitySecret(..., expectedSecret)`); dead code (`OneTimeTokens.fingerprint/pending`, `TokenRequest`, `clientIp`) and stale comments/yml/doc references removed; third-party sign-up-blocking trade-off documented next to the mail-budget one.
- **Tests**: `EmailChangeAddressBudgetTest`, `ResendOracleTest`, `ClientIpLimitKeyWebTest`, `MagicLinkClientIpKeyTest`, `LateLandingAfterMailboxProofTest`, `VerifiedAccountNeverOverwrittenTest`, `VerifyEmailSignInRecordingWebTest`, HMAC-key wiring, generator structure/uniformity, locale, real `socialReauth` ownership + provider-code replay; the unfailable `gap < 15_000` assertion and the 6-digit-substring log check were replaced; `TestContainerRulesTest` also rejects per-test-instance containers.

### Account — second security review (HTTP contract FINAL-3, see `docs/account-http-contract.md` top)
- **C1 pre-hijack, closed by construction (breaking, unreleased)**: sign-up creates a **sign-up attempt** (own password hash, own 6-digit code, 10 min, 5 guesses), not an account. `POST /account/sign-up` -> 202 `{status, signUpId}`; the mail carries a code (never a link); `POST /auth/verify-email {signUpId, code}` creates the account with the password of THAT attempt, discards the address's other attempts and **signs the browser in** (AuthTokenResponse). Wrong code -> `400 ACCOUNT.CODE_INVALID` (`data.attemptsLeft`), expired/used up/taken -> `410 ACCOUNT.CODE_EXPIRED`. `resend` takes `{signUpId}`. The fingerprint mechanism and the VERIFY_EMAIL link are removed; PENDING rows are no longer created (so a squat can no longer block an email change — the PENDING-TTL minor is moot; `AccountStatus.PENDING_VERIFICATION` stays for legacy rows).
- **Codes instead of links where a session exists**: email change (`POST /account/email/change/confirm {code}`; the public `POST /auth/confirm-email-change` is gone), re-authentication (`confirmationToken` -> `confirmationCode`, mailed to the account address), delete confirmation — all bound to account + session, 5 guesses. Reset and magic link stay links.
- **New tables/ports**: `skeleton_account_challenges` (migration `V20261006143346`, both dialects), `ChallengeStore` (+ `account-jdbc` adapter, in-memory default; DeployGuard problem in protected envs), `CodeHasher` (HMAC-SHA256 with a key derived from the JWT secret — 6 digits cannot be protected by a slow hash).
- **I1 verification-off mode**: `AccountRepository.proveMailbox` — one transaction removes every identity except the proving one (and replaces the password row id), sets the password, verifies; codes/links/sessions closed afterwards. `PasswordService.change` no longer re-creates a deleted password row. DeployGuard **warns** on email-verification=false together with a mailbox-proving method or social merge.
- **I2/I3**: accounts without an email (Naver, unverified-provider sign-ups) re-authenticate with `socialReauth {provider, authorizationCode, redirectUri?}` (a fresh code of a provider already linked to the account) for email change, social link, unlink and delete — so they can delete themselves.
- **Unlink needs re-authentication**: `DELETE /account/identities/{id}` + optional body. The social-link proof is checked before the provider code is exchanged and spent before linking (two concurrent links with one code could both succeed).
- **I5**: `skeleton.auth-session.rotation` (default 30 per 10 min per session, `RateLimitStore`) bounds refresh-token rows; over the limit -> `429 AUTH.TOO_MANY_REFRESHES` (session intact). Theft detection is untouched (used tokens are still remembered for the session's life).
- **I4 client IP**: the platform injects `<PREFIX>_CLIENT_IP_MODE` / `_CLIENT_IP_TRUSTED_PROXIES` (no `WEB_`, lower-case, comma list). `apps/api` and `apps/sample` read exactly those via `application.yml` aliases (the long relaxed names still work); `ClientIpPlatformEnvTest` (also reads the homeserver `app.tf` when it sits above this repo), `docs/deploy.md`, `deploy/app.yaml`, `scripts/test-deploy-contract.sh` corrected. Platform-side items (docker-subnet trust, `CF-Connecting-IP` off the tunnel) are in `docs/client-ip.md`.
- **Idempotency**: `@IdempotentOperation(cacheClientErrors = false)` — `email/change` and `delete` do not store 4xx under the key (a mistyped password no longer sticks); `IdempotencyStore.release` added.
- **Tests that could not fail now can**: `/auth/methods` Cache-Control asserted exactly; the actuator exposure is asserted by a signed-in 404 on `/env` & co and by the exposed endpoint set; `/health` 503 `DOWN` without details at test level; the rotation key derivation has a wiring test.
- **MySQL note**: the accounts/tokens MySQL migration `V20261005223426` was edited in place (`utf8mb4_bin` columns) before any release. No database outside local development has run it, so no follow-up `alter … collate` migration was added. A local DB that already applied the old version: `flyway repair` + re-create the columns, or drop the dev volume (`migration.clean-on-validation-error` does it in the `local` profile).
- **Missing tests added**: Naver never merges; the `proveMailbox` race and both dialects; refresh grace under 16-way concurrency on PostgreSQL and MySQL; log-leak test covers codes and sign-up ids (a real leak was found: `SignUpResponse.toString` at TRACE).

### Account
- **`POST /account/email/change` → `GET /account/me`**: the pending change is stored on the request thread, so `pendingEmail` is visible right after the 202 (it was `null` for ~120-200 ms while the deferred task ran). Only the mails stay deferred. A taken (or own) target address is stored and shown the same way — the state never reveals whether the address exists; no link is mailed to it. Contract §6 updated.

### Catalog / scripts
- `capabilities.json`: `account-jdbc` (`account-lifecycle`) and `auth-session-jdbc` (`session-refresh`) list their react capability and `@skeleton/auth`; `auth-session` lists `account-lifecycle`; the community / saas example commands no longer list starter modules (`auth-social`, `captcha-turnstile`); decision rows no longer carry `--packages auth` (always included). The mirror check against react-skeleton's recipe compares commands without starter modules, so an older react copy stays green.
- `scripts/sample-e2e-backend.sh`: the backend starts in its own session (process group), and `stop`/`status` read the ports and compose project from `build/sample-e2e/state.env` — no need to pass the env again.
- `scripts/new-project.sh` `in_list` (and the test scripts) piped a value into `grep -q` under `set -o pipefail`: grep exits early, the producer dies of SIGPIPE, and the pipeline reports "not found" — `unknown module: notification-jdbc` for a module that exists (seen once in `test-new-project.sh --full`). Here-strings now; `test-new-project.sh` guards against the pattern.

### Test infrastructure — containers, flaky tests (찍은 프로젝트가 가져갈 것은 아래 "복사할 것")
- **Testcontainers: JVM 당 컨테이너 하나.** 앱 · `job-queue-jdbc` · `alert-jdbc` · `persistence-jooq` 의 테스트 설정이 `@Bean @ServiceConnection` 컨테이너였다 → 서로 다른 스프링 컨텍스트마다 컨테이너가 뜨고 컨텍스트 캐시가 JVM 종료까지 붙들었다(찍은 프로젝트에서 `postgres:18` 32 개 · 스왑 95%). 이제 `object SharedPostgres`/`SharedMySql`(static, 한 번) + 컨텍스트마다 새 데이터베이스(`create database`) + `JdbcConnectionDetails` 빈. 앱 코드는 그대로, 컨텍스트마다 Flyway 는 그대로 돈다. `max_connections=500` · PostgreSQL `fsync=off` · 앱 시험 설정 Hikari `minimum-idle: 1`(실사용 프로젝트의 같은 수정과 맞춤). 실측(같은 호스트, load 40~75): `:apps:api:test` 동시 컨테이너 5 → 1(컨텍스트 5 → 4: MockMvc 유무만 달랐던 시험을 맞췄다), `:apps:workbench:test` 11 이상(중단 시점, 약 26초에 하나씩 증가) → 1(컨텍스트 21), `job-queue-jdbc` `postgresTest` 2 → 1. 포크는 태스크당 하나라 DB 종류당 컨테이너 1 개.
- **가드**: `TestContainerRulesTest`(platform)가 테스트 소스의 `@ServiceConnection` · 컨테이너 `@Bean` 을 막는다. `scripts/new-project.sh --db mysql` 의 `TestcontainersConfiguration` 도 같은 모양(`SharedMySql`).
- **`OpaqueUrlTokenCodecTest > rejects tampered token` 간헐 실패**: 마지막 base64 글자만 바꾸면 버려지는 비트만 건드려 바이트가 같을 수 있다(무작위 토큰의 약 6%). 서명 · 페이로드 바이트를 뒤집는 시험으로 바꾸고, `OpaqueUrlTokenCodec` · `AesGcmTextEncryptor` 가 **정규형이 아닌 base64url(패딩 · 0 이 아닌 버려진 비트)을 거부**하도록 했다(토큰 가변성 제거 — 한 값에 문자열 하나). JWT 에는 서명 · 페이로드 변조 시험을 더했다.
- **부하에 민감한 시험**(load 60~70 + CPU 부하 8 에서 30회 반복: `ExternalHttpClientTest` 4/30 → 0/30, `ExternalHttpJsonExtensionsTest` 20/30 → 0/30): `ExternalHttpClientTest` · `ExternalHttpJsonExtensionsTest` 의 연결 · 응답 상한을 2 초 → 30 초로, 시간 초과 시험은 `sleep(300)` 대 50ms 경주에서 "서버가 응답을 잡아 둠"으로 바꿨다(예외 종류만 단언). 같은 냄새를 쓸어 고친 것: `AccountResponseLevelSecurityTest`(응답 400ms 이내 · sleep 800/900 → 메일을 래치로 잡아 두고 "요청이 끝났다"로 증명, 메일 도착은 폴링), `AccountTaskRunnerTest`, `redis-lock` · workbench 래치 3초 → 30초. `MagicLinkWebTest` · `AccountWebTest` 는 요청 IP 를 1..250 무작위로 골라, 한도 시험이 채워 둔 고정 IP(.9 등)를 가끔 만나 메일이 없었다(깨끗한 복사본의 build 에서 1회 실패) — 돌아가며 쓰는 .100~.199 로.
- **복사할 것(실사용 프로젝트등 찍은 프로젝트)**: ① 앱의 `src/test/…/TestcontainersConfiguration.kt` 를 이 레포 것으로 교체(패키지만 바꾼다) ② `postgresTest`/`mysqlTest` 의 `DbTestcontainers.kt` 가 있으면 같은 방식으로 ③ `modules/platform` 의 `TestContainerRulesTest` ④ `modules/crypto` 의 `CanonicalBase64Url` + 두 호출부 + `OpaqueUrlTokenCodecTest` ⑤ 두 외부 HTTP 시험의 상한 · 래치 ⑥ `docs/testing.md` ⑦ 앱 `src/test/resources/config/application.yml`(Hikari `minimum-idle: 1`). 필요한 의존: 테스트 클래스패스의 `spring-boot-jdbc`(데이터 JDBC 스타터가 가져온다).

### Security review of the account lifecycle (fixes before the first release)
- **Pre-hijack closed**: a mailbox proof (magic link, verified social login) on an unverified account discards the password someone set at sign-up and closes sessions; verification links are bound to the password they were issued for.
- **Exact-match emails**: one normalisation rule (`Emails.normalize`: trim, NFC, lower case), exact comparison after lookup, mail to the stored address, `utf8mb4_bin` on MySQL (`email`, token `subject`); MySQL migrations keep jOOQ-unparsable clauses in `[jooq ignore]` markers (enforced by `MigrationFileRules`).
- **Sensitive actions re-authenticate**: email change, first password and social link need the current password or a mailed `confirmationToken` (`POST /account/reauth/confirmation`); a password change/reset kills pending sensitive links; the account is told of every link and email-change request; admin authorization re-reads the stored account.
- **Sessions**: `SessionEvent`s are wired (reuse -> account event + WARN + alert), the used-token memory lasts as long as the session, ended sessions are purged and erased with the account; refresh `reuse-grace` gives idempotent rotation (apps set 10s).
- **Deploy**: client IP mode guard (platform injects `<PREFIX>_WEB_CLIENT_IP_*`), honest `/health`, blank JWT secret is a named guard problem, local image + `secrets:`/`.local.env` documented, GHCR workflow on hold.
- New: `GET /auth/methods`, `me.pendingEmail`, last-administrator guard is atomic, restore/purge exclusive, social merge on a verified provider email (apps opt in).
- Capability catalog merged (`capabilities.json`, `llms.txt`) with entries for the account modules.


### 계정 수명주기 — account · auth-session · auth-magic-link (2026-10-06)

도메인과 메일 설정만 바꿔 켜기만 해도 가입 · 로그인 · 비밀번호 찾기 · 세션 관리 · 탈퇴가 있는 서비스 구색이 나온다. 전체: `docs/accounts.md` (흐름 · 새 로그인 수단 더하기 · 위협 모델과 각 행을 덮는 시험 · HTTP 계약).

- **새 모듈**: `account`(+`account-jdbc`) · `auth-session`(+`auth-session-jdbc`) · `auth-magic-link`. 선택 통합은 `account` 의 `compileOnly`(`notification-mail` · `captcha-turnstile` · `alert` · `idempotency` · `auth-social` · `job-queue-jdbc`)이고 `noOptionalTest` 가 없는 클래스패스를 증명한다.
- **로그인 수단 추상화**: 계정 하나에 `identities` 행(`method` 문자열 + `subject`) — 비밀번호 · 각 소셜 제공자 · 매직 링크가 같은 표의 행이다. `SignInMethod` 빈 + `AccountSignInService.signIn` 이면 새 수단이 스키마 · 계정 모듈 변경 없이 붙는다. 소셜은 제공자가 확인한 이메일만 믿고 기본은 병합하지 않는다(`409 ACCOUNT.SOCIAL_EMAIL_CONFLICT`); 마지막 수단은 못 뗀다.
- **가입 · 확인 · 재설정 · 변경**: 응답은 계정 유무와 무관(늘 202), 조회 · 토큰 · 메일은 요청 스레드 밖. 한 번 쓰는 링크는 해시만 저장 · 원자적 소비 · 용도 구분. 이메일 변경은 새 주소 확인 전엔 불변(옛 주소에 알림). 비밀번호는 델리게이팅 인코더(기본 bcrypt, 로그인 때 업그레이드, argon2 opt-in), 정책 설정 가능 + 유출 확인 선택 고리(`BreachedPasswordCheck`, 기본은 네트워크 호출 없음).
- **세션**: 리프레시 토큰 회전 + 재사용 탐지(가족 철회) · 기기 · IP · 마지막 사용 목록 · 철회 · 로그아웃. 전달 기본 body(CSRF 면 없음), cookie 는 opt-in(HttpOnly · Secure · SameSite=Strict + 헤더). 액세스 토큰은 그대로 JWT(`sid` 클레임 추가).
- **삭제**: 다시 인증 → 유예(30일) → 지우기(주기 또는 `job-queue-jdbc` 잡). 다른 모듈은 platform 의 `AccountErasureListener` 로 — **board**(작성자 → "삭제된 사용자", `authorDeleted`) · **notification-jdbc**(받은편지함). 데이터 내보내기는 `AccountDataExporter` 인터페이스만.
- **남용 대응**: 로그인 시도 제한(IP · 식별자, 없는 계정도 같게) · 캡차 고리(`captcha-turnstile`) · `AccountEvent*` 와 감사 표(선택) · `alert` 경보(제한 · 리프레시 재사용) · 운영자 도구(정지 · 역할, 선택 HTTP) · 안전한 첫 관리자(확인된 이메일 + ADMIN 부재일 때만).
- **`auth` 확장(선택 고리, 단독 사용은 그대로)**: `LoginHooks` · `LoginSessionIssuer` · `SessionRevoker` · `AuthAccount.loginBlock` · 계정이 없어도 해시 비교 한 번 · `upgradePasswordHash`. `AuthTokenResponse` 에 `refreshToken` · `refreshExpiresAt` · `sessionId`(있을 때만).
- **비밀이 로그에**: 비밀번호 · 토큰을 담은 요청/응답 DTO · `Identity` · `AuthAccount` 의 `toString` 을 가렸다 (실측: Spring MVC 가 DEBUG · TRACE 에서 요청 본문을 `toString` 으로 찍는다) — `PasswordLoginRequest` 포함.
- **배포 가드**: `account` · `auth-session` 이 `DeployGuard` 를 낸다 — 메모리 저장소 · 메일 길 없음 · 링크 주소 비어 있음 · 링크 로그 · 시드 계정 · 비보안 쿠키는 stage · prod 에서 기동 실패. `skeleton.env` 는 그대로 옵트인.
- **조립**: `apps/api`(스타터)에 `account-jdbc` · `auth-session-jdbc` — 가입 · 로그인 · 새로고침 · 삭제가 기본으로 돈다(메일은 `--modules notification-mail`). 시드 계정(user · admin · moderator)은 `skeleton.account.seed.accounts` 로 로컬 프로필 · 시험에서만. `apps/sample` 은 진짜 가입 · 로그인 · 메일(compose `mail` 프로필) · 매직 링크 · 삭제까지 + 전 구간 통합 시험. `apps/workbench` 는 시드 인증을 그대로 두고 새 모듈의 자동설정을 끈다(문서 스니펫 · 클래스패스 시험은 유지).
- **실측으로 잡은 것**: PostgreSQL 은 `(:p is null or id <> :p)` 의 타입 없는 null 매개변수를 못 정한다(`revokeAll` — 새로 쓴 DB 시험이 먼저 빨갰다); MySQL 의 기본 정렬은 대소문자를 구분하지 않아 로그인 수단 `subject` 는 `utf8mb4_bin`; 로그인 한도가 같은 컨텍스트에서 매 시험마다 로그인하는 통합 시험을 스스로 막았다(시험 · 로컬 e2e 는 한도를 넉넉히 설정).
- 문서: `docs/accounts.md`, `docs/modules/{account,account-jdbc,auth-session,auth-session-jdbc,auth-magic-link}.md`, `docs/config/modules/{account,auth-session,auth-magic-link}.yml`, `docs/deploy.md` · `deploy/app.yaml`(비밀 · 가드), `docs/errors.md`, `docs/minimal-composition.md`.

### 홈서버 배포 계약 · 배포 가드 (2026-10-06)

앱을 **이미지 하나 + 선언 한 장**으로 내놓는다. 운영용 compose · Caddyfile · cloudflared · 백업 선언은 두지 않는다(플랫폼이 선언에서 만든다). 전체: `docs/deploy.md`.

- **`Dockerfile`**: `ARG APP=api|sample` (워크벤치는 모든 모듈 데모라 빌드를 거부한다), 런타임은 busybox `wget` 이 있는 alpine 그대로(플랫폼 헬스체크 `wget -S -q -O /dev/null http://localhost:<port><health>`), 0.0.0.0:8080, stdout 로깅. `scripts/test-deploy-contract.sh` 가 앱마다 이미지를 빌드해 **계약의 환경변수만** 주어 일회용 postgres 와 띄우고 컨테이너 안 wget 헬스체크 · 다른 컨테이너에서의 도달(0.0.0.0) · 로그 stdout · 쓰지 않는 모듈 설정 비요구 · 보호 환경 가드 실패 화면을 증명한다(CI `.github/workflows/deploy-contract.yml`).
- **`deploy/app.yaml`** (배포 선언 템플릿): "tag 를 올리는 것이 배포", 선택한 모듈이 요구하는 환경변수와 빠졌을 때의 동작. `new-project.sh` 가 name · image(`OWNER` 는 직접) · `env_prefix` · `db` · `redis`(redis 모듈을 골랐으면 true)를 채우고 고르지 않은 모듈의 설명을 지운다. `rename-skeleton.sh` 는 `env_prefix: SKELETON`(밑줄이 없어 기존 규칙이 못 잡던 것)도 바꾼다.
- **`.github/workflows/image.yml`**: `v*` 태그 푸시에서만 GHCR 이미지를 `v<버전>` · `sha-<커밋>` 불변 태그로 올린다(latest 없음, 이미 있는 태그는 덮어쓰지 않고 실패). 스켈레톤 레포(GitHub 템플릿)에서는 `is_template` 조건으로 돌지 않는다 — 스켈레톤의 버전 태그가 앱 이미지를 publish 하지 않게.
- **배포 가드 SPI (`platform` · `common/deploy`)**: `DeployGuard`(`problems()` 는 기동 실패 · `warnings()` 는 로그, 메시지는 환경변수 · 속성 이름만), `DeployGuardRunner`(모든 빈이 만들어진 직후), `DeployGuardFailureAnalyzer`(읽을 수 있는 실패 화면), 기동 로그 요약(액추에이터 없이 가드 목록). 스위치 `skeleton.env`=`local|stage|prod`(환경변수 `SKELETON_ENV`, 찍으면 `<PREFIX>_ENV`)는 **옵트인** — 비우면 중립이고 스프링 프로필을 건드리지 않는다. 모르는 값은 기동 실패(값은 싣지 않는다), `skeleton.deploy.require-env=true` 면 빈 값도 실패, 스위치와 프로필 `prod` 가 어긋나면 경고. 설정 접두사 `skeleton.deploy`(platform).
- **기존 가드를 SPI 로 접었다(규칙 그대로)**: `auth` — `AuthStartupValidator.problems` 한 곳에 규칙이 있고 `AuthDeployGuard` 가 내놓는다(던지는 예외는 `DeployGuardViolationException` ⊂ `IllegalStateException`, 문제가 하나면 메시지는 예전과 같고, 이제 문제를 모두 나열한다). 스위치가 stage · prod 면 프로필 없이도 같은 규칙. `migration` — 규칙은 `MigrationCleanGuardRules`, DB 에 닿기 전 차단은 그대로 `EnvironmentPostProcessor`, 가드 빈(`migration-clean`)은 목록에 같은 규칙을 보인다. `migration` 이 `platform` 에 의존한다.
- **환경변수 접두사 증명**: `RedisEnvironmentVariablesTest`(`SKELETON_REDIS_HOST/PORT/SSL_ENABLED/KEY_PREFIX/PASSWORD`) · `RedisLockEnvironmentVariablesTest`(`…_REDIS_LOCK_ENABLED=false`)가 진짜 `systemEnvironment` 속성 원본 모양으로 바인딩을 본다 — 찍은 프로젝트에서는 rename 이 접두사를 바꿔 같은 테스트가 `<PREFIX>_REDIS_*` 로 돈다(`test-new-project.sh --full` 조합 7). `ProdRedisSslEnvironmentTest`: 워크벤치 prod 프로필의 `redis.ssl.enabled: true` 를 `<PREFIX>_REDIS_SSL_ENABLED=false` 가 이긴다.
- **`JWT_SECRET` 별칭**: `apps/api` · `apps/sample` yml 이 `skeleton.auth.jwt.secret: ${JWT_SECRET:<개발용 기본값>}` 을 읽는다(워크벤치와 같다) — 배포 선언의 `secrets: [JWT_SECRET]` 이 그대로 닿는다. 개발용 기본값은 보호 환경에서 여전히 기동 실패다.
- 문서: `docs/deploy.md`, `docs/modules/platform.md` · `migration.md`, `docs/config/modules/platform.yml`(`skeleton.deploy`), README · CLAUDE.md.

### 실사용 프로젝트 하드닝 이식 (2026-10-06)

실사용 프로젝트이 운영 설계(`hardening-design`)로 고친 것 중 범용인 것을 스켈레톤에 옮겼다. 각 항목은 고치기 전에 실패하는 테스트로 문제를 먼저 보였다.

- **`job-queue-jdbc` — 정확성 수정 3건 (동작이 바뀌는 변경)**: (1) `markDone`/`markRetry`/`markDead` 가 이제 `status='RUNNING' and locked_by and attempts` 가 내 청구와 같을 때만 반영된다 — 스테일 복구로 남에게 넘어간 잡을 옛 워커가 늦게 덮어쓰던 것을 막는다(시그니처에 `workerId`·`attempts` 가 늘고 `Boolean` 을 돌려준다). (2) 묶음 안의 잡은 차례가 올 때 `renew` 로 임대를 새로 잡고, 이미 남에게 넘어갔으면 돌리지 않는다 — 묶음이 한 `locked_at` 을 공유해 뒤 잡이 두 번 도는 문제. (3) 스테일 복구가 시도를 다 쓴 잡(`attempts >= max_attempts`)은 PENDING 이 아니라 DEAD 로 보낸다 — 워커를 죽이는 독 작업이 영영 되살아나지 않게. `recoverStale` 은 `StaleRecovery(recovered, dead)` 를 돌려주고, `UPDATE … RETURNING` 대신 한 트랜잭션의 select 후 update 라 MySQL 에서도 같다
- **`job-queue-jdbc` — 새 기능**: `JobDeadListener` 고리(재시도 소진 · 영구 실패 · 처리기 없음 · 멈춘 채 소진), `skeleton_jobs.log_context` 칼럼(양 방언 마이그레이션 `V20261005175044`)과 `JobContextPropagator` — `skeleton.job-queue.propagated-mdc-keys`(기본 `[traceId]`)의 MDC 값이 잡 줄에 실려 워커가 돌리는 동안 복원되고 `jobId`/`jobKind` 가 붙는다, `skeleton.job-queue.retention.*` — DONE/DEAD 줄 정리(**기본 꺼짐**: 줄 삭제는 보관 정책이라 앱이 고른다). 두 방언 모두 `postgresTest`/`mysqlTest` 로 검증
- **`platform` — 클라이언트 실수가 500 이 아니다**: 없는 메서드는 `405 COMMON.METHOD_NOT_ALLOWED`(+`Allow` 헤더), 받지 않는 본문 형식은 `415 COMMON.UNSUPPORTED_MEDIA_TYPE`, 못 주는 `Accept` 는 본문 없는 `406`(이전엔 ERROR 로그를 남겼다), 빠진 필수 쿼리 파라미터는 `400 COMMON.PARAMETER_VALIDATION_FAILED`(`errors[].code=Missing`). **동작이 바뀌는 변경**(405/415 가 `COMMON.INTERNAL_SERVER_ERROR` 500 이었다)
- **`platform` — 인메모리 rate limit 저장소 수정**: 청소가 **호출한 쪽의 창 길이**로 남의 카운터를 판단해, 짧은 창으로 부른 호출이 긴 창 카운터를 지우고 한도를 우회시켰다. 카운터마다 자기 창의 끝을 들고 청소는 초당 한 번, `sweep(now)` · `size()` 추가. 기본 저장소는 `TimeProvider` 시계를 본다
- **`platform` — `TimeProvider.asClock()`**: `Clock` 을 받는 코드가 같은 시계를 보게 하는 다리(UTC 고정)
- **`platform` — CORS 기본 `allowed-headers` 에 `X-Time-Zone`**: 프론트 api-client 가 모든 요청에 붙이는 헤더(`modules/time` 의 `zone-header` 기본값)라, 이전 기본값으로는 CORS 를 켜자마자 preflight 가 막혔다. CORS 는 기본 꺼짐이고 목록을 덮어쓴 앱은 영향 없다
- **`platform` — 출력 끝 로그 마스킹 `LogMasker` (opt-in)**: logback 변환기(`%m` · `%wEx`)와 구조 로그 커스터마이저가 완성된 줄에서 Authorization/Cookie 헤더 줄 · `Bearer …` · JWT 모양 · token/secret/password/apikey 쌍을 지운다. **앱이 `logback-masking.xml` 조각을 include 해야 켜진다**(기본 동작 불변). `skeleton.redaction.output.patterns`(앱 정규식, `(?<value>…)` 그룹만 가리기) · `mask-emails`(기본 false). 사용법 `docs/logging.md`
- **클라이언트 IP `ClientIps` (`skeleton.web.client-ip`)**: 한도 · 멱등 범위의 "누가 호출했나"가 `remoteAddr` 직접 읽기에서 한 규칙으로 옮겨 갔다 — `mode` = `direct`/`proxy`/`cloudflare`, 믿는 프록시 CIDR(기본 루프백), `X-Forwarded-For` 오른쪽부터 걷기, IPv6 한도 키는 /64, 믿을 수 없는 Cloudflare 범위 주소 거부. mode 를 정하면 `ClientIpFilter` 가 `ForwardedHeaderFilter` **앞**에서 한 번 풀어 둔다. 세 호출 지점 전환: platform `ClientIpRateLimitKeyResolver` · `redis-rate-limit` `PrincipalAwareRateLimitKeyResolver` · `idempotency` `PrincipalIdempotencyScopeResolver`. **보안 주의 — 기본(mode 미설정)은 기존 동작 그대로라 스푸핑 가능**: `ForwardedHeaderFilter`(기본 켜짐)가 `X-Forwarded-For` 로 `remoteAddr` 를 덮어써서 직접 붙은 호출자가 한도 키를 고른다(`ClientIpChainTest` 가 증명). 프록시 뒤 배포는 그 동작으로 실제 IP 가 보이므로 기본을 바꾸지 않았고 기동 시 WARN 을 남긴다 — 공개 서비스는 mode 를 명시한다. `docs/client-ip.md`
- **`storage` · `storage-s3` — `PresignedUploadRequest.cacheControl`**: presign 업로드가 `Cache-Control` 을 서명에 넣는다(정적 자산 immutable 캐시). 기본 null = 서명 안 함
- **새 모듈 `alert` (+ `alert-jdbc`) — 주인 경보, 스켈레톤의 에러 수집 답(Sentry 가 아니다)**: `OwnerAlerts.emit(kind, key, detail)` 는 업무 흐름에 던지지 않고, 트랜잭션 안이면 커밋 뒤에(`immediate` 는 즉시), (종류 · 키)로 접어 접은 수를 다음 알림에 싣는다. 채널은 Discord 호환 웹훅과(`notification-mail` 이 있으면) 메일 — 채널마다 가상 스레드에서 3번 재시도, 서로 막지 않는다. 기록(DB)이 막혀도 `directFallback` 종류(5xx 몰림)는 웹훅으로 **직접** 한 번. 트리거: 5xx 몰림(`ServerErrorSurgeFilter`), 기동 실패(`ApplicationFailedEvent`, 웹훅 직접 전송), 죽은 작업(`job-queue-jdbc` 의 `JobDeadListener`, 예외 클래스만 싣는다). `AlertKind` 는 닫힌 enum 이 아니라 인터페이스 — 앱이 자기 종류를 더한다. **웹훅 주소(`skeleton.alert.webhook-url`)가 없으면 꺼진다**(`OwnerAlerts` 는 로그만). `job-queue-jdbc` · `notification-mail` 은 `compileOnly` 라 없어도 뜬다(`noOptionalTest`). `alert-jdbc`: `skeleton_alerts`(양 방언 마이그레이션) 한 문장 조건부 갱신으로 여러 인스턴스 · 재시작을 가로질러 접는다(8 스레드 동시 시험, PostgreSQL · MySQL), 오래된 줄 정리는 기본 꺼짐. `apps/sample`(주소 없으면 꺼짐) · `apps/workbench`(웹훅 수신 통합 테스트) 에 얹었고 `new-project.sh` 모듈 선택 · `test-new-project.sh` MySQL 조합에 `alert-jdbc` 가 들어갔다. `docs/alert.md`
- **`persistence-jdbc` 문서**: `SqlDialect.insertIgnore` 의 갱신 행 수는 MySQL 에서 이미 있는 행에도 1 이다(`on duplicate key update`) — 넣었는지 판정하는 데 쓰지 않는다 (alert-jdbc 가 MySQL 에서 실제로 걸렸다)

### 게시판 모듈 `board` + `board-jdbc` — 글 · 대댓글 · 설정으로 늘리는 반응 (2026-10-05)

- **`modules/board`**(계약 · 서비스 · 정책 · HTTP · 설정 `skeleton.board`)와 **`modules/board-jdbc`**(PostgreSQL · MySQL 저장소 + 방언별 마이그레이션 `V20261005142218__skeleton_board.sql`, 테이블 `skeleton_boards` · `skeleton_board_posts` · `…_post_attachments` · `…_comments` · `…_reactions`). `notification`/`notification-jdbc` 와 같은 분리 — `board` 는 저장소를 모르므로 `--modules board,board-jdbc` 로 둘 다 적는다 (`board` 만 적으면 `new-project.sh` 가 알려 주고, 저장소 포트가 없으면 시작이 실패한다). 메모리 구현은 두지 않았다.
- **HTTP `/api/v1/boards`**(`skeleton.board.http.base-path`, `http.enabled=false` 로 끈다, 익명 읽기는 `http.allow-anonymous-read`): 설정 보고 `GET /config` · 게시판 · 글(목록 `sort=latest|reactions|comments` · `q` · `reaction=<코드>` 정렬 · 고정 글 먼저, 상세, 쓰기 · 고치기 · 소프트 삭제, 운영자 `moderation`) · 댓글(최상위만 페이지 + **모든 자손을 `root_id` 한 쿼리로** 평평하게) · 반응. 에러 `BOARD.*` 10 개. 계약은 react-skeleton `@skeleton/board` 와 같다.
- **반응은 문자열 코드** `skeleton.board.reaction.types`(기본 `[LIKE, DISLIKE]`) — 종류를 늘리는 데 코드 · 스키마 변경이 없다. `mode: SINGLE`(계정당 하나, 바꾸면 교체) | `PER_TYPE`. 유니크 키 `(target_type, target_id, account_id, reaction_type)` 하나로 두 모드를 다 돌린다. **동시성**: 모든 반응 변경이 대상 행을 `FOR UPDATE` 로 먼저 잠근다 — 같은 계정의 동시 LIKE · DISLIKE 가 둘 다 들어가거나(PG 중복 키) 교착(MySQL)이 나는 것을 `JdbcConcurrencyDbTest` 가 두 DB 에서 40 스레드로 확인하고, 잠금을 빼면 실패한다. 카운터(`comment_count` · `reaction_count` · `view_count`)는 같은 트랜잭션의 `x = x + :delta`, 종류별 개수는 쪽마다 `GROUP BY` 한 번. 잠금 순서는 글 → 댓글 하나.
- **댓글 트리**: `parent_id` + `root_id` + `depth`, `max-comment-depth` 기본 2(넘으면 422 `BOARD.COMMENT_TOO_DEEP`). 지우기 · 숨기기는 소프트 — 스레드 모양이 남고 본문만 `null`. 목록은 N+1 이 없다(행이 3 개든 30 개든 SQL 문장 수가 같다 — `JdbcQueryCountDbTest`).
- **권한**: `BoardPolicy`(기본: 작성자 · `skeleton.board.moderator-role`=`MODERATOR`), 내용 규칙(길이 · 제어문자 · 방향 덮어쓰기 문자 제거, **HTML 은 해석하지 않는다**), `BoardRateLimiter`(`rate-limit.enabled`, platform 의 `RateLimitStore` — redis-rate-limit 이 있으면 Redis).
- **선택 통합(컴파일 전용)**: `notification` 이 있으면 내 글에 댓글 · 내 댓글에 답글이 달릴 때 알림(`BoardNotificationFormatter` 로 문구 교체), `idempotency` 가 있으면 글 · 댓글 만들기에 `Idempotency-Key` 필수. `modules/board/src/noOptionalTest` 가 둘 다 클래스패스에 없을 때를 증명한다.
- **샘플 앱**: `board` + `board-jdbc` 를 더하고 `reaction.types: [LIKE, DISLIKE, EMPATHY]` · `seed-boards: general` 만 설정했다. 데모 계정에 `moderator@example.com`(`MODERATOR`) — `SampleAccounts.kt`. 통합 테스트 `BoardIntegrationTest`. 워크벤치도 두 모듈을 얹는다.
- **`new-project.sh`**: `src/dbTest` 가 있는 모듈은 모두 `dbTestModules` 에 넣는다(이전에는 두 이름을 하드코딩). `test-new-project.sh` 에 `--modules board,board-jdbc` 조합(`--full` 6번째). `ModuleDocumentationTest` 의 프론트 짝 목록에 `@skeleton/board`.
- 문서: `docs/modules/board.md`("Decisions and rejected alternatives": 모듈 분리 · 깊이 · 반응 유니크 키 · 카운터 · 소프트 삭제 · 알림 · 검색), `board-jdbc.md`, `docs/config/modules/board.yml`, 최소 구성 가이드 표.

### 샘플 앱 "Notes" — 새 기능을 어떻게 얹는지 보여 주는 제품 모양 예시 (2026-10-05)

- **`apps/sample`**(Gradle `:apps:sample`): 로그인한 사람이 노트(제목 · 본문 · 상태 · 고정 · 첨부 1개)를 관리한다. 스타터 + `idempotency` · `notification-jdbc`/`-sse` · `storage-s3` · `job-queue-jdbc` + 도메인 하나. REST `/api/v1/notes`(멱등 생성 · 목록 검색/필터/페이지 · 요약 · 통째 교체 · 삭제 · 내보내기 202), 검증 에러는 `errors[].field`, 소유자 아닌 접근은 404 `NOTES.NOT_FOUND`, 만들기/수정/삭제/내보내기 완료가 받은편지함 + SSE 알림(토픽 `notes`), 내보내기는 잡이 마크다운을 저장소에 올린다. 통합 테스트 29개(진짜 PostgreSQL · 보안 체인, 저장소만 메모리). 파일 단위 설명과 조립 순서: `docs/sample.md`, 에이전트 안내: CLAUDE.md "새 기능의 정본 예시"
- **`scripts/new-project.sh` 는 샘플을 기본으로 넣지 않는다**: `--with-sample` 일 때만 `apps/sample` · `docs/sample.md` · 실행 스크립트 · 안내 문서의 샘플 구역이 남고, 샘플이 쓰는 모듈이 닫힘에 더해진다(PostgreSQL 전용 — `--db mysql` 과 같이 못 쓴다). `test-new-project.sh` 에 `--with-sample` 조합(`--full` 5번째)과 기본 조합의 부재 단언이 늘었다
- **로컬 실행**: `scripts/dev.sh` 가 `APP=sample` 을 받는다 · `scripts/dev-sample.sh`(DB + S3 → 백엔드 → `../react-skeleton/apps/sample`) · `scripts/sample-e2e-backend.sh start|stop`(전용 compose 프로젝트로 깨끗한 DB, `/health` UP 이면 `READY` 출력). compose 의 호스트 포트가 `DB_PORT`(5432) · `S3_PORT`(8333) 로 바뀐다 — 샘플 앱 yml 도 같은 이름을 읽는다
- **`scripts/dev.sh` 는 앱의 `build.gradle.kts` 로 올릴 인프라를 고른다**: 이전에는 `modules/db-mysql` 폴더가 있으면 MySQL 을 올렸는데, 스켈레톤 레포는 두 DB 모듈이 다 있어 PostgreSQL 앱(`apps/api` · `apps/sample`)에도 MySQL 컨테이너를 올렸다. 이제 앱이 `implementation(project(":modules:db-mysql"))` · `…:storage-s3` 를 적었는지로 정한다(주석에 적힌 이름은 세지 않는다). `DEV_DRY_RUN=1` 은 무엇을 올릴지만 찍고 끝낸다 — `test-new-project.sh` 가 그것으로 확인한다
- **`notification-sse`: 받는 사람이 정해진 알림은 그 사람의 연결에만 흐른다 — 동작이 바뀌는 변경.** 이전에는 토픽만 맞으면 모든 연결이 모든 알림(제목 · payload · `recipientIds` 포함)을 받았다. 이제 `recipientIds` 가 비어 있지 않은 이벤트는 연결한 호출자(`Principal.name`)가 거기 있을 때만 전달되고, 받는 사람이 없는 이벤트(전체 공지)는 모두에게 간다. 인증 없는 연결(`public-endpoint=true`)은 후자만 받는다
- **`platform`: 값을 타입으로 바꿀 수 없는 요청은 500 이 아니라 400**: `?status=NOPE` · `?page=abc` 같은 `MethodArgumentTypeMismatchException` 이 `COMMON.PARAMETER_VALIDATION_FAILED` + `errors[{field, code: TypeMismatch}]` 가 된다

### 새 프로젝트 드릴 — 모듈이 받은편지함 · 업로드 HTTP 를 연다 · 한 줄 로컬 실행 (2026-10-05)

`new-project.sh` 로 찍은 풀스택(job-queue-jdbc · notification-jdbc · notification-sse · storage-s3 · scheduler + 프론트 realtime · notifications · storage)을 브라우저에서 눌러 보며 막힌 곳을 고쳤다.

- **받은편지함 엔드포인트가 `modules/notification` 으로 옮겨 왔다** (워크벤치의 `NotificationInboxController` 삭제): `GET /api/v1/notifications` · `PATCH …/{eventId}/read` · `PATCH …/read-all`. 서블릿 웹 앱 + Spring Security 가 있을 때만 `NotificationInboxWebAutoConfiguration` 이 등록한다(`@ConditionalOnMissingBean`, `skeleton.notification.inbox.enabled=false` 로 끔). 호출자는 `Authentication.name`, 남의 알림은 404, 인증 없으면 401. **`notification` 이 이제 `platform` 에 의존한다** (envelope · 에러 · 페이지). 기존 앱이 같은 경로의 자기 컨트롤러를 두었다면 `inbox.enabled=false` 를 준다 — **동작이 바뀌는 변경**
- **업로드 엔드포인트가 `modules/storage` 에 생겼다**: `POST /api/v1/storage/validate` · `/presign` · `/presign-download` · `/multipart/start|part|complete|abort`. `PresignedStorage` 빈(= 버킷 설정)이 있을 때만 등록(`StorageWebAutoConfiguration`), 인증 필수, 키는 서버가 `<key-prefix>/<계정 id>/<uuid>/<파일 이름>` 으로 정하고 남의 접두사 키는 404(`STORAGE.OBJECT_NOT_FOUND`), 검증 거절은 400 `STORAGE.FILE_REJECTED`(`data.errors`). 설정 `skeleton.storage.web.enabled` · `key-prefix`. `storage` 도 `platform` 에 의존한다
- `auth`: `AuthPrincipalAuthentication.getName()` 이 계정 id 를 돌려준다(기본 구현은 `toString()` 이었다) — 다른 모듈이 auth 에 의존하지 않고 호출자를 가리키는 값
- **스타터가 컨트롤러를 쓰는 데 필요한 의존을 가진다**: `apps/api` 에 `spring-boot-starter-validation` · `spring-security-core` · `springdoc-openapi-starter-webmvc-api` — 모듈의 `implementation` 의존은 앱 컴파일에 보이지 않아 `@Valid` · `Authentication` · `@Operation` 이 "Unresolved reference" 였다 (`ControllerAuthoringClasspathTest`)
- **로컬 S3**: compose 에 `s3`(SeaweedFS, profile `s3`)와 `s3-init`(버킷 `app` + 브라우저 직접 PUT 용 CORS) 추가, postgres 에 healthcheck. `new-project.sh --modules storage-s3` 는 `application-local.yml` 에 로컬 S3 설정을 붙인다 (storage-s3 문서는 SeaweedFS 를 권하면서 compose 에는 없었다)
- **`scripts/dev.sh`**: 한 줄 로컬 실행 — DB(+ S3) 컨테이너 → (옆 `../web` 이 있으면 `pnpm dev`) → `bootRun --spring.profiles.active=local`, `down` 으로 내림. 새 프로젝트는 `<작업 폴더>/api` · `<작업 폴더>/web` 으로 나란히 둔다
- `scripts/new-project.sh`: 레포 안에서 `../내-프로젝트` 처럼 상대 경로로 부르면 "target must be outside the skeleton repo" 로 거부되던 것을 고쳤다(경로를 정리한 뒤 비교). 같은 수정이 react-skeleton 에도 있다. compose 에 `name:`(새 이름)이 들어가 컨테이너 · 볼륨이 폴더 이름(`api`)에 기대지 않는다
- 결제(`payment`): 컨트롤러를 모듈로 올리지 않았다 — 금액 검증이 앱의 주문 저장소에 있어서다. 열려면 필요한 계약은 `docs/modules/payment.md` "왜 HTTP 엔드포인트가 없나"

### 모듈 캡슐화 마무리 — 선택 의존 · 모듈별 한 쪽 문서 (2026-10-05)

- **`storage-s3` → `crypto` 가 컴파일 전용(`compileOnly`)이 됐다.** 평범한 S3/R2 앱은 `crypto` 를 런타임에 받지 않는다 (`runtimeClasspath` 에서 사라짐). OPAQUE 공개 URL 은 새 `S3OpaquePublicUrlAutoConfiguration`(`@ConditionalOnClass` 로 crypto 가 있을 때만)이 등록하고, `crypto` 없이 OPAQUE 를 요청하면 `:modules:crypto` 를 짚는 메시지로 시작에 실패한다. OPAQUE 를 쓰는 앱은 `implementation(project(":modules:crypto"))` 한 줄을 더한다 — **OPAQUE 를 쓰던 앱이 받는 동작 변경**. `src/noCryptoTest`(crypto 가 정말 없는 클래스패스) 묶음이 `check` 에 걸린다. `new-project.sh` 는 compileOnly 의존의 소스는 따라오게 하되 앱 런타임에는 넣지 않고 그렇게 안내한다.
- **`persistence-jooq` 의 `main` 은 런타임 부품만.** 예시 DDL(`jooq-probe-*.sql`)과 거기서 생성한 클래스는 test 소스 세트로 옮겼다 (jar 에 더는 안 들어간다). 형제 모듈 마이그레이션을 읽는 입력도 테스트 전용이다. `testImplementation(project(":modules:db-postgresql"))` 를 없애고 PostgreSQL 드라이버만 테스트 런타임에 둔다 — `--db mysql --modules persistence-jooq` 가 더는 `db-postgresql` 을 끌고 오지 않는다. `JooqModuleLayoutTest`(Docker 불필요)가 이를 지킨다.
- **`event-kafka` / `notification-jdbc` → `json` 은 그대로.** 둘 다 `JsonCodec` 을 쓰고, `json` 이 더하는 웹 스택은 없다 (webflux · validation · springdoc 은 `platform` 이 이미 가져오고 두 모듈 모두 `platform` 을 거친다 — `dependencyInsight` 로 확인). 비용은 `platform` 의 것이며 `docs/modules/` 에 적었다.
- **모듈마다 `docs/modules/<module>.md` 한 쪽** + 색인 `docs/modules/README.md`. `modules/platform` `ModuleDocumentationTest` 가 문서와 코드(설정 접두사 · 교체 지점 타입 · 의존성 · 경로 · 색인)의 어긋남을 빌드에서 막는다. `new-project.sh` 는 가지친 모듈의 문서와 색인 행도 지운다. `scripts/test-new-project.sh --full` 에 jOOQ 조합이 늘었다 (네 조합).

### 이식 안내 — 한 줄로 찍는 프로젝트 · 설정 캡슐화 · 인증 안전 기동 (2026-10-05)

하위 앱(rename-skeleton 으로 찍은 레포)이 위에서 아래로 따라 하면 된다. 새 프로젝트는 이제 `scripts/new-project.sh` 한 줄이다 (README "새 프로젝트 시작", `docs/minimal-composition.md` §5).

**A. 인증은 보호 프로필에서 안전하지 않게 뜨지 않는다 (`modules/auth`) — 동작이 바뀌는 변경.**
`skeleton.auth.protected-profiles`(기본 `[prod, staging]`) 중 하나가 활성이면 기동이 실패한다 (메시지가 손볼 속성 · 빈 이름을 적는다):
(a) `skeleton.auth.jwt.secret` 이 비었거나, 내장 기본값(`dev-local-jwt-secret-change-me-32-bytes`)이거나, 32바이트(HS256)보다 짧다 — `JwtTokenService` 가 만들어지기 전에 막는다.
(b) 내장 메모리 `AuthAccountRepository`(시드 `user/password`, `admin/password`)가 쓰인다 — 앱이 자기 `AuthAccountRepository` 빈을 둔다.
`local` · `dev` · `test` · 프로필 없음은 그대로다. 검증은 `ApplicationRunner` 에서 `SmartInitializingSingleton` 으로 옮겨 컨텍스트 refresh 안에서 실패한다 (컨텍스트 러너로 시험된다).
`prod`/`staging` 으로 도는 앱은 `AuthAccountRepository` 빈이 없으면 뜨지 않는다. `apps/workbench` 의 `BreakGlassIntegrationTest`(prod 프로필)는 자기 저장소를 넣도록 고쳤다.

**B1. 앱 yml 은 모듈 기본값과 다른 값만.** `apps/workbench` `application*.yml` 400줄 → 203줄. 기본값을 되풀이하던 `${SKELETON_X:기본값}` 자리표시자는 없앴다 — 느슨한 바인딩이 같은 환경변수 이름을 이미 준다.
달라진 환경변수 이름: `SKELETON_NOTIFICATION_WEBSOCKET_AUTH_ENABLED` → `SKELETON_NOTIFICATION_WEBSOCKET_AUTHENTICATION_ENABLED`, `SKELETON_NOTIFICATION_WEBSOCKET_SOCKJS_ENABLED` → `…_ENDPOINT_SOCK_JS_ENABLED`,
`…_TOPIC_PREFIX` / `…_USER_DESTINATION` / `…_BRIDGE_ENABLED` → `…_BROKER_NOTIFICATION_DESTINATION_PREFIX` / `…_BROKER_USER_NOTIFICATION_DESTINATION` / `…_BROKER_BRIDGE_ENABLED`, `SKELETON_PAYMENT_*_ROUTE_ENABLED` 는 `skeleton.payment.providers.<id>.enabled` 의 느슨한 이름, 벤더 표준 이름(`JWT_SECRET`, `AWS_PROFILE`, `TOSS_PAYMENTS_SECRET_KEY`, `STRIPE_SECRET_KEY`, …)은 그대로 별칭이 남아 있다.
모듈마다 **모든 키 + 기본값 + 한 줄 설명**을 `docs/config/modules/<module>.yml` 에 두었다 (27개) — 필요한 블록만 복사한다. `apps/workbench` `ModuleConfigSnippetsTest` 가 각 파일의 키가 모듈 `@ConfigurationProperties` 에 바인딩되고 값이 기본값과 같은지, 속성이 빠지지 않았는지 본다.

**B2. 모듈을 얹으면 켜진다 — 인프라 · 필수 설정 없이 못 뜨는 것만 예외.** 규칙과 모듈별 "뜨는 데 필요한 것" 표는 `docs/minimal-composition.md` §3. 감사 결과:
- `redis-lock`: 기동 때 Redis 에 붙던 것(Redisson 즉시 시작 + 기본 켜진 시작 점검)을 **지연 연결**로, 시작 점검은 **옵트인**(`skeleton.redis-lock.startup-check.enabled`, 기본 `false` — 운영에서는 켠다). 락을 끄지 않으므로 `@DistributedLock` 이 조용히 무시되지 않는다 (Redis 가 없으면 첫 사용 때 크게 실패). 워크벤치의 `local` · `dev` · `staging` · `prod` yml 은 점검을 켠다.
- `config-aws-ssm`: `dev` · `staging` · `prod` 에서 `paths` 가 비어 있으면 "SSM is enabled but paths is empty" 로 기동이 실패하던 것을, `paths`(또는 `credential-profile`)가 설정돼야 읽도록 바꿨다. 명시적 `enabled=true` + 빈 `paths` 는 그대로 실패. 실패 안내는 더 이상 `./gradlew :apps:api:bootRun` 을 적지 않는다.
- `scheduler`: `skeletonTaskScheduler` 가 아무 `TaskScheduler` 빈이 있으면 물러나서, `notification-websocket`(TaskScheduler 둘)과 함께 얹으면 레지스트라 주입이 모호해져 기동이 실패했다. 이제 이름(`skeletonTaskScheduler`)으로만 물러난다 — 앱이 스케줄러를 바꾸려면 **같은 이름의 빈**을 둔다 (이름 없는 `TaskScheduler` 빈으로는 더 이상 대체되지 않는다).
- 이미 안전하게 degrade 하던 `redis-core` · `redis-cache`(FAIL_OPEN) · `redis-rate-limit`(FAIL_OPEN) · `storage-s3`(버킷이 없으면 저장소 빈 없음) · `notification-websocket` · `event-kafka`(로깅 전송기) · `notification-mail` · `captcha-turnstile` · `payment-*` · `notification-slack` 는 동작을 안 바꿨다. 모듈마다 "모듈 + 선언된 의존만, 설정 없음, 인프라 없음" 컨텍스트가 뜬다는 `*BootWithoutConfigurationTest` 를 더했다. 워크벤치는 `redis-rate-limit`(인메모리 저장소 시험)과 `notification-websocket`(구독자가 늘어난다)만 끈 채 둔다.
- 주의: `notification-websocket` 은 얹으면 켜지고 엔드포인트(`/ws/notifications`, 허용 Origin `*`)는 `authentication.enabled=true` 전까지 열려 있다 — 기본값은 바꾸지 않았다.

**B3. 설정 접두사 표** (`docs/minimal-composition.md` §2) 에 빠져 있던 `skeleton.idempotency` · `skeleton.openapi` · `skeleton.config.aws.ssm` · `skeleton.migration` 을 채웠고, `modules/platform` `ConfigPrefixDocumentationTest` 가 `@ConfigurationProperties` 접두사 + `Binder` 로 읽는 접두사와 표를 비교한다 (표에 있어도 디렉토리가 없는 모듈은 건너뛰므로 모듈을 덜어 낸 프로젝트에서도 통과). 접두사 이름은 하나도 바꾸지 않았다.

**C. `scripts/new-project.sh <target-dir> <root-package> <config-prefix> <ClassPrefix> [--modules a,b,c] [--db postgresql|mysql] [--with-workbench]`.**
복사 → 모듈 닫힘(`project(":modules:x")` 의존) → 안 고른 모듈 · 설정 블록 · settings include · `dbTestModules` · 스타터 테스트의 부재 단언 정리 → `--modules` 의존성 한 줄 + `application.yml` 끝의 주석 설정 블록 → (`--db mysql`) 방언 · URL · compose · Testcontainers · 첫 마이그레이션 → `rename-skeleton.sh`.
검증: `scripts/test-new-project.sh` (`--quick` 은 `./gradlew check` 에 걸려 있고, `--full` 은 세 조합을 찍어 각각 `./gradlew build` — `.github/workflows/new-project.yml`).
`docker-compose.yml` 에 `profiles:` 뒤의 선택 서비스 `redis` · `kafka` · `mail`(Mailpit)을 더했다 (`docker compose up` 만으로는 뜨지 않는다). `.env.example` 은 모듈별 주석 구역으로 다시 짰다.
`./gradlew check` 의 루트 `base` 플러그인 + `newProjectChecks` 작업이 새로 생겼다.

### 이식 안내 — 스타터 / 워크벤치 분리 + 모듈은 스캔되지 않는다 (2026-10-05)

하위 앱(rename-skeleton 으로 찍은 레포)이 위에서 아래로 따라 하면 된다. 경로 · 패키지는 스켈레톤 기준 — 하위 앱은 자기 접두사로 읽는다.

**0. 무엇이 바뀌었나.** `apps/api` 는 이제 **스타터**(최소 조립, 모듈 7개)이고, 이전 `apps/api` 전체(모든 모듈 + 샘플 컨트롤러 + 통합 테스트)는 `apps/workbench` 로 갔다.
앱은 루트의 하위 패키지(`…app.api`, `…app.workbench`)로 옮겨 `@SpringBootApplication` 이 모듈 패키지를 스캔하지 않는다. 모듈은 빈을 AutoConfiguration 으로만 등록한다.
REST 경로 · 응답 모양은 그대로다 (`/api/v1/skeleton/**` — react-skeleton 워크벤치 UI 계약).

**1. 앱 패키지를 루트 하위로.** `@SpringBootApplication` 클래스와 앱 코드를 `dev.sumin.skeleton.app.<앱>` (rename 후 `<root>.app.<앱>`) 아래로 옮긴다.
루트 패키지에 두면 앱이 모듈 패키지까지 스캔한다. 하위 앱 중 `apps/api` 를 그대로 쓰는 쪽은 클래스 이동만 하면 되고, 모듈 쪽 수정은 없다.

```
dev/sumin/skeleton/KotlinSkeletonApplication.kt  →  dev/sumin/skeleton/app/api/ApiApplication.kt   (이름은 자유)
dev/sumin/skeleton/api/*                         →  dev/sumin/skeleton/app/api/*
src/test/.../dev/sumin/skeleton/**                →  src/test/.../dev/sumin/skeleton/app/api/**      (@SpringBootTest 는 테스트 패키지에서 위로 올라가며 @SpringBootApplication 을 찾는다)
```

**2. 스타터와 워크벤치 중 무엇을 따를지.** 기능이 몇 개인 서비스는 `apps/api` 를 출발점으로 두고 필요한 모듈을 한 줄씩 얹는다 (`docs/minimal-composition.md`).
모든 모듈을 계속 얹는 앱(데모)은 이전 `apps/api` 가 `apps/workbench` 로 옮겨졌으니 이름만 바꾼다. `settings.gradle.kts` 에 `include(":apps:workbench")`, Dockerfile · `docker-compose.yml` 은 계속 `:apps:api` (스타터)를 빌드한다.
`./gradlew newMigration` 의 기본 모듈은 계속 `apps/api`.

**3. 모듈 쪽에서 바뀐 것 (복사해 갱신하는 디렉토리 단위).**

| 모듈 | 변경 |
|---|---|
| `platform` | `TraceIdFilter`, `RequestLoggingFilter` 의 `@Component` 제거 — `PlatformWebAutoConfiguration` 의 `@Bean` 으로만 등록. `GlobalExceptionHandler` 는 `@RestControllerAdvice` 유지(Spring MVC 가 애너테이션으로만 찾는다) + 같은 `@Bean`. `ModuleRegistrationRulesTest` 추가(모든 모듈 `main` 소스 검사, `build.gradle.kts` 의 `tasks.test` 블록 포함) |
| `notification-websocket` | `NotificationWebSocketBrokerConfiguration` 의 `@Configuration` 제거 — AutoConfiguration 의 `@Import` 로만 들어온다 |
| `db-postgresql`, `db-mysql` | 중첩 `DataJdbcConversions` 의 `@Configuration` 제거 (`@Bean` 메서드가 있는 중첩 클래스는 AutoConfiguration 이 그대로 처리) |
| `auth`, `notification-sse` | 컨트롤러는 `@RestController` 유지(MVC 핸들러 표지는 대체할 수 없다 — 클래스 레벨 `@RequestMapping` 만으로는 404). 이미 AutoConfiguration 의 `@Bean` 으로 등록돼 있고, 테스트가 그것을 강제한다 |

**4. 어댑터 모듈이 계약 모듈을 `api` 로 노출한다.** 의존성 한 줄이면 된다. 앱 `build.gradle.kts` 에서 중복된 줄을 지워도 컴파일된다 (남겨도 무해).
`payment-toss`/`-stripe` → `payment`, `notification-jdbc`/`-sse`/`-slack`/`-websocket` → `notification`, `storage-s3` → `storage`, `auth-social` → `auth`,
`auth-social-google`/`-kakao`/`-naver` → `auth-social`, `redis-lock`/`-cache`/`-rate-limit` → `redis-core`.

**5. 확인.** `./gradlew build` 와 `scripts/rename-skeleton.sh com.acme.shop acme Acme` 후 `./gradlew build` 를 복사본에서 돌려 통과를 확인했다.
`skeleton.notification.sse.enabled=false` 처럼 모듈을 끄면 이제 기동이 깨지지 않는다 (`apps/workbench` `ModuleDisabledIntegrationTest`).

### 이식 안내 — PostgreSQL 기본 + 방언 조립식 + Flyway 충돌 방지 (2026-10-01)

하위 앱(rename-skeleton 으로 찍은 레포)이 위에서 아래로 따라 하면 된다. 설계: `docs/superpowers/specs/2026-10-01-postgresql-flyway-design.md`.

**0. 기준.** 마지막 MySQL 전용 커밋은 `5cf377b`. MySQL 로 남을 앱은 1 단계에서 `db-mysql` 을 끼우면 동작이 같다.
아래 경로 · 이름은 스켈레톤 기준(`dev.sumin.skeleton`, `skeleton.*`) — 하위 앱은 자기 접두사로 읽는다.

**1. 모듈 조립 (`apps/<app>/build.gradle.kts`).**

```kotlin
implementation(project(":modules:db-postgresql"))     // 또는 :modules:db-mysql — 정확히 하나
implementation(project(":modules:migration-flyway"))   // 공통 :modules:migration 을 api 로 끌고 온다
implementation("org.springframework.boot:spring-boot-starter-flyway")
// 삭제: implementation("org.flywaydb:flyway-mysql"), runtimeOnly("com.mysql:mysql-connector-j")  — 방언 모듈이 가져온다
// 테스트: testcontainers-mysql → testImplementation("org.testcontainers:testcontainers-postgresql")
```

`settings.gradle.kts` 에 `include(":modules:db-postgresql")`, `include(":modules:db-mysql")`, `include(":modules:migration")`, `include(":modules:migration-flyway")`.
방언 모듈이 없거나 둘이거나 연결된 DB 와 다르면 `SqlDialectVerifier` 가 원인을 적고 기동을 실패시킨다.

**2. 새 파일 · 옮긴 파일 · 지운 파일.**

| 모듈 | 파일 | 비고 |
|---|---|---|
| persistence-jdbc | `SqlDialect.kt`, `SqlDialectVerifier.kt`, `SqlDialectAutoConfiguration.kt` | 새 파일. imports 에 `SqlDialectAutoConfiguration` |
| persistence-jdbc | `JdbcUtcAutoConfiguration.kt`, `META-INF/spring.factories` | **삭제** (MySQL 전용 → db-mysql) |
| db-postgresql (새 모듈) | `PostgresSqlDialect.kt`, `PostgresTimeConversions.kt`, `PostgresDialectAutoConfiguration.kt`, imports | 패키지 `…persistence.postgresql` |
| db-mysql (새 모듈) | `MySqlSqlDialect.kt`, `MySqlDialectAutoConfiguration.kt`, imports, `spring.factories` | 패키지 `…persistence.mysql` |
| db-mysql | `MySqlTimeConversions.kt` ← persistence-jdbc `UtcInstantConversions.kt` | object 이름만 바뀜 |
| db-mysql | `MySqlTimeZoneEnvironmentPostProcessor.kt` ← persistence-jdbc `JdbcTimeZoneEnvironmentPostProcessor.kt` | property source `skeleton-db-mysql-defaults` |
| persistence-jooq | `JooqTimeZoneEnvironmentPostProcessor.kt`, `META-INF/spring.factories` | **삭제** (같은 MySQL 세션 강제 — db-mysql 이 한다) |
| persistence-jooq | `db/skeleton-jooq-schema.sql` → `db/jooq-probe-mysql.sql`, 새 `db/jooq-probe-postgresql.sql` | 예시 DDL |
| migration (새 모듈, 공통) | `MigrationProperties`(`skeleton.migration`), `MigrationCleanGuardEnvironmentPostProcessor` (Flyway clean · Liquibase drop-first 포함 가드) | 패키지 `…migration` |
| migration-flyway (새 모듈, Flyway 구현) | `CleanOnValidationErrorMigrationStrategy`, `MigrationFlywayAutoConfiguration`, `MigrationFileRules` + `RepositoryMigrationsTest` | 패키지 `…migration.flyway`, `api(project(":modules:migration"))` |
| job-queue-jdbc | `JdbcJobRepository(jdbc, transactions, dialect: SqlDialect)` | 생성자 인자 추가, 생성 키는 `update(keys, "id")` |
| notification-jdbc | `JdbcNotificationInboxRepository(jdbc, jsonCodec, dialect: SqlDialect)` | 중복 삽입 = `SqlDialect.insertIgnore` |
| 루트 `build.gradle.kts` | `dbTestModules` 묶음 등록, `newMigration` 작업 | §6 · §7 |

경계: `migration` 에는 도구와 무관한 것만 둔다 (설정 `skeleton.migration`, DB 를 지우는 설정의 프로필 가드). 파일 규칙 검사(`MigrationFileRules` — 위치 · 방언 폴더 짝 · 중복 · 타임스탬프)와 `newMigration` 도 개념상 공통이지만 지금은 Flyway 하나뿐이라 `migration-flyway` · 루트 Gradle 에 두고, `migration-liquibase` 가 생길 때 공통으로 끌어올린다. outOfOrder · baseline · repair 는 Flyway 전용.

**3. 설정 · 속성.**

| 키 | 값 | 어디서 |
|---|---|---|
| `spring.datasource.url` | `jdbc:postgresql://localhost:5432/app` (쿼리 파라미터 없음) | 앱 yml, `.env.example` |
| `spring.flyway.locations` | `classpath:db/migration/{vendor}` | 앱 yml — **필수** (모듈이 방언별 폴더를 씀) |
| `spring.flyway.out-of-order` | `true` | 앱 yml — 선택 (apps/api 의 취향. 스켈레톤 모듈은 Flyway 기본값을 바꾸지 않는다) |
| `spring.flyway.validate-migration-naming` | `true` | 앱 yml — 선택 |
| `skeleton.migration.clean-on-validation-error` | 기본 `false`, `application-local.yml` 에서 `true` | 새 속성 |
| `skeleton.migration.clean-allowed-profiles` | 기본 `[local]` | 새 속성 |
| Gradle `-Pskeleton.jooq.dialect` | `postgresql`(기본) \| `mysql` | persistence-jooq 코드 생성 |
| (삭제) Hikari `connectionTimeZone`, `forceConnectionTimeZoneToSession`, `preserveInstants` | — | db-mysql 을 끼울 때만 자동으로 들어간다 |

docker-compose: `postgres:18` 서비스(`127.0.0.1:5432`, 볼륨 `/var/lib/postgresql`), `mysql:8.4` 는 `profiles: [mysql]`.

**4. 새 시간 규칙.** "SQL 파라미터는 `Instant` 대신 UTC `LocalDateTime`" 은 **폐기**. 두 DB 에 공통으로 맞는 바인딩 타입이 없다
(실측 2026-10-01, JVM 서울, `2026-03-01T00:30:00Z`):

| 바인딩 | PG `timestamptz` | MySQL `datetime(6)` |
|---|---|---|
| UTC `OffsetDateTime` / `Timestamp.from` | 정확 | JVM 벽시계(09:30)로 저장 |
| `Instant` | 드라이버 거부 | — |
| UTC `LocalDateTime` | **−9h** | 정확 |

- JdbcClient / NamedParameterJdbcTemplate: 쓰기 `dialect.instantParam(instant)`, 읽기 `dialect.readInstant(rs, "col")`. `Instant` · `Timestamp` · `LocalDateTime` 을 직접 바인딩하지 않는다.
- Spring Data JDBC: 방언 모듈이 `JdbcCustomConversions` 를 등록 (자체 빈을 만들면 `PostgresTimeConversions.all` / `MySqlTimeConversions.all` 포함).
- 칼럼: 시점 `timestamptz`, 달력 날짜 `date`, 벽시계(`ZonedMoment.local`) `timestamp`. `docs/time.md`.

**5. jOOQ 코드 생성 (`apps/<app>/build.gradle.kts`, PG).** `docs/persistence-jooq.md` 전문.

```kotlin
database {
    name = "org.jooq.meta.extensions.ddl.DDLDatabase"
    properties {
        property { key = "scripts"; value = "src/main/resources/db/migration/postgresql" }
        property { key = "sort"; value = "flyway" }
        property { key = "unqualifiedSchema"; value = "none" }
        property { key = "defaultNameCase"; value = "lower" }
    }
    forcedTypes {
        forcedType { name = "INSTANT"; includeExpression = "(?i:.*_at)"; includeTypes = "(?i:timestamp.*with.*time.*zone)" }
    }
}
```

`UtcInstantConverter` · `parseIgnoreComments` 는 MySQL 경로용 (`parseIgnoreComments` 는 PG 에 켜 둬도 무해 — persistence-jooq 는 방언과 무관하게 켠다). `jsonb` 는 jOOQ 에서 `JSON` 으로 생성된다.
여러 폴더를 합칠 땐 `scripts` 에 쉼표 목록이 안 되므로 `Sync` 작업으로 한 디렉토리에 모은다 (persistence-jooq `collectModuleDdl`).

**6. Flyway — 버전 · outOfOrder · clean · 가드.** `docs/schema-management.md` 전문.

- 위치 · 이름: `src/main/resources/db/migration/<vendor>/V<UTC yyyyMMddHHmmss>__<snake_case>.sql`. 만들기: `./gradlew newMigration -Pname=add_x [-Pmodule=apps/api] [-Pvendor=postgresql]`.
- 검사: `modules/migration-flyway` `RepositoryMigrationsTest` 가 `./gradlew build` 에서 형식 · vendor 폴더 · 레포 전체 중복 버전 · 두 vendor 짝 불일치를 막는다 (`tasks.test { systemProperty("skeleton.repoRoot", rootDir.absolutePath) }`).
- outOfOrder 는 앱의 선택 — apps/api 는 모든 환경 `true` 로 yml 에 적는다 (모듈은 기본값을 안 바꿈). 켠다면 규칙: **마이그레이션은 서로 독립 — 다른 브랜치의 미적용 마이그레이션에 기대지 않는다.**
- 로컬 clean: `local` 프로필에서 `skeleton.migration.clean-on-validation-error=true` 면 체크섬 불일치 · 적용 파일 사라짐(최신 적용분보다 이른 것)일 때 clean 후 재적용. 미적용(pending) 파일, 앱의 `ignore-migration-patterns`(기본 `*:future` — 다른 브랜치가 적용한 더 늦은 파일)에 걸리는 것은 밀지 않는다. 앱이 `out-of-order=true` 로 돈다는 전제 (Flyway 12.4 에 `cleanOnValidationError` 가 없어 `FlywayMigrationStrategy` 로 구현).
- 가드 (`migration` 공통 모듈): 허용 프로필 밖에서 위 옵션, `spring.flyway.clean-disabled=false`, `spring.liquibase.drop-first=true` 중 하나라도 켜지면 기동 실패 (활성 프로필 없음 = `default`, 허용 안 됨).
- **재명명** (이미 MySQL 에 적용된 DB 는 이력과 어긋난다 → 새 DB 로 시작하거나 `flyway_schema_history` 를 손으로 맞춘다):

| 전 | 후 |
|---|---|
| job-queue `db/migration/V2026091001__skeleton_jobs.sql` | `db/migration/{postgresql,mysql}/V20260910010000__skeleton_jobs.sql` |
| notification `db/migration/V2026061701__notification_inbox.sql` | `db/migration/{postgresql,mysql}/V20260617010000__skeleton_notification_inbox.sql` |
| 앱 `db/migration/V1__init.sql` (주석뿐) | 삭제 |
| 앱 테스트 `db/migration/V9000__utc_probe.sql` | `db/migration/postgresql/V20260101000000__utc_probe.sql` |

**7. Testcontainers.** `org.testcontainers.postgresql.PostgreSQLContainer(DockerImageName.parse("postgres:18"))`, 의존성 `testcontainers-postgresql`.
방언을 타는 모듈(job-queue-jdbc, notification-jdbc)은 루트 `dbTestModules` 로 `postgresTest` · `mysqlTest` 두 묶음을 갖는다 —
공통 소스 `src/dbTest/{kotlin,resources}`, 묶음별 `src/<suite>/kotlin` (컨테이너 정의), 둘 다 `check` 에 걸림. 한 묶음엔 방언 모듈 하나만.

**8. MySQL → PostgreSQL SQL 차이 (하위 앱이 다시 써야 할 것).**

| MySQL | PostgreSQL |
|---|---|
| `insert … on duplicate key update c = values(c)` | `insert … on conflict (key) do update set c = excluded.c` |
| 중복 무시 (`insert ignore`, 예외 잡아 삼키기) | `on conflict (key) do nothing` = `SqlDialect.insertIgnore`. **예외 삼키기 금지** — PG 는 실패한 문장이 트랜잭션 전체를 abort |
| `LAST_INSERT_ID()`, `GeneratedKeyHolder` 그대로 | `returning id` 또는 `update(keys, "id")` (키 칼럼 지정 안 하면 모든 칼럼이 키로 온다) |
| `datetime(6)` | 시점 `timestamptz`, 벽시계 `timestamp` |
| `bigint auto_increment` | `bigint generated by default as identity` |
| `engine=`, `charset=`, `collate` | 삭제 |
| `create table (…, index idx (a, b))` | `create index if not exists idx on t (a, b)` |
| `bigint unsigned` | `bigint` (+ 필요하면 `check (x >= 0)`) |
| 식별자 대소문자 | 따옴표 없으면 소문자로 접힘 — 대문자 이름은 `"Name"` 으로만 |
| `update/delete … limit n` | `where id in (select id … limit n)` |
| `json` | `jsonb` (jOOQ 생성 타입은 `JSON`) |
| `tinyint(1)` | `boolean` |
| `ifnull(a, b)` | `coalesce(a, b)` |
| `concat(a, b)` | 되지만 `a || b` 권장 (null 이면 결과 null 주의) |
| `@@session.time_zone`, `database()` | `show timezone`, `current_schema()` |
| `information_schema.statistics` (인덱스) | `pg_indexes` |

**9. 동작 수정.** notification-jdbc 가 같은 알림을 같은 트랜잭션에서 두 번 저장하면 PG 에서 트랜잭션이 깨지던 문제
(`DuplicateKeyException` 삼키기) → `insertIgnore`. 두 DB 테스트(`saving the same event twice inside one transaction…`)로 고정.

### 이식 안내 — 마이그레이션 규칙 검사 범위 · 앱 기동 규칙 순서 (2026-10-01, 실사용 프로젝트이식에서 발견)

`9593d55` 를 이미 옮긴 앱이 따라 하면 된다. 아래 두 가지 모두 실사용 프로젝트(`7161171` · `0440714`)에서 먼저 고치고 확인한 것.

**1. `MigrationFileRules` 가 레포 안 워크트리 · 레포 · `node_modules` 를 훑지 않게.** `9593d55` 는 `Files.walk` 로 루트 아래를 다
훑고 나서 경로에 `build` 등이 있는지 걸렀다. 그래서 (가) 레포 안에 다른 git 워크트리가 있으면 — Claude Code 가 만드는
`.claude/worktrees/<이름>/` 등 — 그 안의 마이그레이션 사본이 「duplicate version」으로 `./gradlew build` 를 깨고,
(나) `node_modules` 안에 읽을 수 없는 폴더가 있으면 `AccessDeniedException` 으로 깨진다.

| 파일 | 바꿀 것 |
|---|---|
| `modules/migration-flyway/…/MigrationFileRules.kt` | `Files.walk` → `Files.walkFileTree` (`sqlFiles(root)`). `preVisitDirectory` 에서 루트가 아니고 (`SKIP_DIRS` 에 있거나 `dir/.git` 이 있으면) `SKIP_SUBTREE` — 들어가지도 않는다. `SKIP_DIRS` 에 `.claude` 추가 |
| `modules/migration-flyway/build.gradle.kts` | `tasks.test` 입력 `fileTree` 의 `exclude` 에 주요 건너뛸 곳을: `"**/build/**", "**/node_modules/**", ".claude/**", "**/.git/**"` |
| `MigrationFileRulesTest` | 테스트 셋 추가: 중첩 `.git` 이 있는 폴더 · `.claude/worktrees` 는 훑지 않음, `node_modules` 안 읽기 금지 폴더로 들어가지 않음 |

**2. 앱이 따로 둔 기동 규칙은 Flyway 빈보다 먼저.** 스켈레톤 가드(`MigrationCleanGuardEnvironmentPostProcessor`)는
`EnvironmentPostProcessor` 라 빈보다 먼저 돈다 — 코드 변경 없음. 하지만 앱이 그 위에 **보통 빈**으로 기동 규칙을 더하면
(예: 실사용 프로젝트의 `DeployGuards` — stage · prod 에선 허용 프로필과 무관하게 clean 설정 거부) Spring 이 Flyway 빈을 먼저 만들 수
있고, 그러면 Flyway 빈을 받는 `FlywayMigrationInitializer` 의 `migrate()`(로컬 clean 전략 포함)가 DB 를 지운 **뒤에야** 규칙이 기동을 막는다
(실사용 프로젝트 실측: jOOQ → Flyway 가 먼저 생성). 둘 중 하나:

- 규칙이 `Environment` 만 읽으면 `EnvironmentPostProcessor` 로 만든다 (`META-INF/spring.factories`).
- 빈으로 두려면 static `BeanFactoryPostProcessor` 로 모든 `Flyway` 빈이 규칙 빈에 기대게 한다 (실사용 프로젝트 방식,
  `ApplicationContextRunner` 에 Flyway 설정을 먼저 등록하고 「규칙으로 기동 실패 + Flyway 빈 미생성」을 확인하는 테스트로 고정):

```kotlin
companion object {
    @JvmStatic
    @Bean
    fun flywayAfterDeployGuards(): BeanFactoryPostProcessor = FlywayAfterDeployGuards()
}
private class FlywayAfterDeployGuards :
    AbstractDependsOnBeanFactoryPostProcessor(Flyway::class.java, "deployGuardsChecked")   // 규칙 빈 이름 = @Bean 메서드 이름
```

규칙 빈에 `@DependsOn` 을 붙이는 건 반대 방향이라 소용없고, 자체 `FlywayMigrationStrategy` 에 넣으면 스켈레톤 로컬 clean
전략(`@ConditionalOnMissingBean`)을 대체해 버린다. `docs/schema-management.md` 「Guard」 절.


### Changed
- Spring Boot 4.0.5 → **4.1.1**, Kotlin 2.2.21 → **2.3.21** (Boot-managed: jOOQ 3.21.7, MySQL Connector/J 9.7.0, Testcontainers 2.0.5, Spring Security 7.1.1). One source change: `JwtTokenService` treats a missing `sub` claim as authentication failure (subject is nullable in Spring Security 7.1)
- `storage-s3`: static key-pair credentials (`credentials.access-key-id` / `secret-access-key`) for R2/MinIO with fail-fast on half-specified pairs; `region: auto` supported; `UploadObjectRequest.cacheControl` / `contentDisposition` passed to `PutObject`; `StorageService.deleteAll` (S3: `DeleteObjects` in batches of 1000). `docs/storage-s3.md` R2 section

### Added
- `storage-s3`: `skeleton.storage-s3.presign.endpoint-override` — a separate endpoint for presigned URLs (browser-facing) when the server reaches S3 through a compose service name such as `http://s3:8333`; unset keeps the shared `endpoint-override`. Requested from a real project's local SeaweedFS setup. `docs/storage-s3.md` "Local container"
- `modules/persistence-jooq`: jOOQ with code generation from a DDL file (`DDLDatabase`, no DB at build), `UtcInstantConverter` (`*_at` → `Instant`, UTC-fixed), `JooqAuditRecordListener`, UTC session defaults; Testcontainers MySQL test with JVM zone forced to Seoul. `docs/persistence-jooq.md`
- `modules/job-queue-jdbc`: MySQL table retry queue — `JobQueue.enqueue`, `JobHandler` by type, `FOR UPDATE SKIP LOCKED` claiming, exponential backoff, `max-attempts` → DEAD, `PermanentJobFailureException`, stale RUNNING recovery, no Redis; 6 Testcontainers tests. `docs/job-queue-jdbc.md`
- `modules/notification-mail`: SMTP `MailSender` on top of `spring.mail.*`, off by default. `docs/notification-mail.md`
- `modules/captcha-turnstile`: `TurnstileVerifier` via platform outbound HTTP, hostname/action checks, off by default. `docs/captcha-turnstile.md`
- Schema without Flyway: `spring.flyway.enabled=false` + `spring.sql.init.mode=always` + `schema.sql`, proven by `SchemaSqlInitIntegrationTest`; migration path back to Flyway in `docs/schema-management.md`
- HTML pages next to the API: `apps/api` `PagesController` + page-scoped `HtmlPageErrorAdvice` + `PublicEndpointContributor`, proven by `HtmlPageCoexistenceIntegrationTest` (public `text/html`, HTML errors instead of JSON envelope, `/api/**` still protected)
- `scripts/rename-skeleton.sh`: rewrites root package, `skeleton.*` config prefix, `SKELETON_*` env placeholders and `Skeleton*` class/file names; `docs/minimal-composition.md` with a generated module → config-prefix table and the no-Redis defaults (rate limit, idempotency, scheduler lock)
- `modules/time`: global-time capability — `TimeContext` (account preference → `X-Time-Zone`/`Accept-Language` → `skeleton.time.default-*`), `ZonedMoment` (local time + IANA zone as source of truth, derived `at`; DST gap/overlap policy documented and tested), `TimeFormatter.dual` (event zone + viewer zone, `GMT+9`-style labels), `CountryTimeZones` generated from tzdata `zone.tab` with representative defaults for multi-zone countries, `UserTimePreferences` SPI. 12 tests
- `modules/persistence-jdbc`: `JdbcTimeZoneEnvironmentPostProcessor` forces the MySQL session to UTC via Hikari driver properties (`connectionTimeZone`, `forceConnectionTimeZoneToSession`), and `UtcInstantConversions` writes `Instant`/`LocalDate`/`LocalDateTime` as `JdbcValue` literals and reads `LocalDateTime` as UTC — measured against Connector/J: it converts `Timestamp`/`Date` parameters by the JVM zone but returns `DATETIME` as a wall-clock `LocalDateTime`, so a non-UTC JVM shifted instants by hours and moved `LocalDate` by a day. `apps/api` proves the round trip with the JVM default zone set to `Asia/Seoul`
- `docs/time.md`: the three temporal kinds and how to store/format each

### Changed
- `apps/api` datasource URL no longer needs `connectionTimeZone`/`forceConnectionTimeZoneToSession` parameters
- Testcontainers MySQL pinned to `mysql:8.4` (was `mysql:latest`, i.e. 9.x) to match `docker-compose.yml`
- Dockerfile builder image `gradle:8.11` → `eclipse-temurin:21-jdk` (the wrapper downloads Gradle anyway; the image tag was misleading); `.dockerignore` added
- Springdoc OpenAPI UI: `/api/v1/docs`, `/api/v1/docs/ui`
- `HelloControllerIntegrationTest`: `X-Request-Id` → `X-Trace-Id` 전파, 표준 `ApiError`, 요청 로그 traceId 흐름 검증
- W3C `traceparent` 기반 trace context: traceId는 전체 플로우로 승계, 각 BE 요청은 새 spanId 생성
- 로그 correlation 패턴에 `traceId`, `spanId`, `parentSpanId` 모두 출력
- 에러 응답과 응답 헤더에 `spanId` 포함
- Standard success response envelopes: single `{value, meta}`, list `{values, meta}`, page `{values, pagination, meta}`
- `Response` helper and envelope DTOs: `BasicResponse`, `DataResponse`, `ListResponse`, `PageResponse`, and `CursorResponse`
- Standard REST operation contracts: `201 Created` with `Location`, `202 Accepted`, `204 No Content`, and reusable `PageQuery`
- Web platform capability: public endpoint registry for `permitAll`, forwarded/security headers, CORS scaffold, rate-limit scaffold, and WebClient-based outbound HTTP facade
- Module-composed OpenAPI docs: platform contributes standard schemas/trace/error responses, auth contributes bearer JWT security, and auth-social contributes its functional route docs
- Standard request validation errors via Jakarta Bean Validation and `ApiError.errors[]`
- `modules/auth` stateless auth capability:
  - `POST /api/v1/auth/login` password login and `GET /api/v1/auth/me`
  - HS256 JWT issue/authenticate with `CurrentPrincipal`
  - local/dev header login via `X-Dev-Account-Id`, `X-Dev-Username`, `X-Dev-Email`
  - production break-glass access via secret, reason, and account allowlist
  - overridable Spring Boot auth auto-configuration defaults for app-specific repositories and security chains
- `modules/auth-social` optional social-login capability with provider-neutral OAuth contracts, account-link resolution, fake-provider integration tests, and `/api/v1/auth/social/{provider}/login`
- Optional social OAuth provider client modules: `modules/auth-social-google`, `modules/auth-social-kakao`, and `modules/auth-social-naver`
- `modules/idempotency` optional command endpoint protection with `@IdempotentOperation`, required `Idempotency-Key`, request fingerprinting, replay headers, and replaceable `IdempotencyStore`
- `ExternalHttpClient.postForm(...)` and per-call `baseUrl(...)` overrides for OAuth/payment-style external APIs
- `modules/notification` optional notification contracts with a replaceable in-memory broker
- `modules/notification-sse` optional Spring MVC SSE delivery through `GET /api/v1/notifications/sse`
- Persistence audit timestamp modules:
  - platform `TimeProvider` auto-configuration and `BaseAuditTimestamps` for UTC `Instant` + MySQL `DATETIME(6)` precision
  - optional `modules/persistence-jpa` with JPA `AuditTimestamps` and `BaseJpaEntity`
  - optional `modules/persistence-jdbc` with JDBC `AuditTimestamps`, `JdbcAuditable`, and audit callback auto-configuration

### Fixed
- 방언 모듈을 안 끼운 앱이 `NoSuchBeanDefinitionException: SqlDialect` 만 보던 경우에도 "db-postgresql 또는 db-mysql 을 끼워라" 안내가 나온다 (`SqlDialectFailureAnalyzer`, persistence-jdbc `spring.factories`). `db-postgresql` / `db-mysql` 자동설정은 Boot 의 Data JDBC 자동설정보다 먼저 돌도록 `beforeName` 으로 명시 (이름 순서에 기대지 않음). `newMigration` 작업 그룹 이름을 `migration` 으로 (rename 후 `skeleton` 이 남던 것)
- Copying a module migration into `schema.sql` broke jOOQ codegen (reported from a real project): `DDLDatabase` cannot parse MySQL inline `index` clauses, and a separate `create index` is not idempotent on MySQL 8.4. `job-queue-jdbc` and `notification-jdbc` migrations now wrap their index clauses in `/* [jooq ignore start] */ … /* [jooq ignore stop] */` (comma inside the span), `persistence-jooq` sets `parseIgnoreComments=true` and generates code from those migrations on every build, and `SchemaSqlInitIntegrationTest` runs a `schema.sql` containing the `skeleton_jobs` DDL twice and checks the indexes. `docs/persistence-jooq.md` documents the pattern
- `scripts/rename-skeleton.sh` (reported from a project rename): the YAML root key `skeleton:` was left as is, so every `<prefix>.*` block in `application*.yml` was silently ignored after a rename (e.g. `storage-s3.enabled=false` lost, module booted enabled); `.env.example` kept `SKELETON_*` while the yml switched to the new prefix; visible defaults kept the skeleton name (OpenAPI title/description, `skeleton-job-queue` thread, `skeleton-code-enum` Jackson module, `skeleton-async-`/`skeleton-scheduler-` prefixes, Kafka headers, Redis key prefix, JWT issuer, SSM paths, `skeleton-jooq-schema.sql`). `CountryTimeZones` looked up its TSV by the absolute path `/dev/sumin/skeleton/time/…` while the resource directory moved with the package (3 `modules:time` tests failed after a rename) — it now loads the resource relative to its own class. The script rewrites all of the above (plus the slash-form `dev/sumin/skeleton` in `.py`/`.sh`) and ends with a leftover scan that fails the run if any `skeleton` trace remains
- Modules no longer depend on the app component-scanning `dev.sumin.skeleton`: `platform` registers `TraceIdFilter`, `RequestLoggingFilter` and `GlobalExceptionHandler` via `PlatformWebAutoConfiguration`, `auth` registers `AuthController` in `AuthAutoConfiguration` (all `@ConditionalOnMissingBean`, so scanning apps keep their beans). Found by assembling a monorepo app in `dev.sumin.app1`: auth endpoints were 404 and responses had no trace id. Guarded by `ModuleSelfRegistrationIntegrationTest`, which boots a root configuration that scans nothing. `CodeEnumOpenApiCustomizer` no longer filters DTOs by the `dev.sumin.skeleton` package prefix (it skips JDK/Kotlin/Spring/Jackson types instead), so code-enum descriptions appear for DTOs in any package
- 매핑되지 않은 API 경로를 `500`이 아니라 표준 `404 ApiError`로 응답
- break-glass/dev-login authentication is no longer overwritten by a later bearer-token filter when both headers are present

## v1.2.0 - Multi-module foundation

- Converted the backend skeleton to a coarse-grained Gradle multi-module layout.
- Added `apps/api` as the executable Spring Boot application.
- Added `modules/platform` for shared web/error/observability infrastructure.
- Added `modules/auth` as the authentication capability module foundation.
- Kept the existing trace-aware `/api/v1/hello` behavior and integration tests.

### 기능 카탈로그 — LLM 이 읽는 「이미 준비된 것」 목록 (2026-10-06)

새 프로젝트를 시킬 때 에이전트가 무엇이 준비됐는지 찾아 알맞은 모듈 · 조각을 고르게 한다. react-skeleton 의 카탈로그와 모듈 이름 · 패키지 이름 · 항목 id 로 만난다.

- **`capabilities.json`**(정본, 스키마 `docs/capabilities.schema.json`) — 모듈 43 · 앱 3 · 스크립트 8 항목: 요약 · 상태 · `newProjectFlag` · 자동으로 따라오는 모듈(`autoIncludes`, Gradle 의존에서 계산) · `needs` · 설정 접두사와 `docs/config/modules/*.yml` · HTTP 경로 · 비밀(`docs/deploy.md` §7 의 이름과 빠졌을 때의 동작) · 문서 · 짝 프런트(`frontend.capabilities` ↔ react 항목 id, `packages` ↔ react 패키지) · 쓰지 않는 경우 · 한국어/영어 키워드. 맨 위에 `starterModules` · `newProject` 인터페이스 · 결정표 `decisions` · 작업 예 `examples`.
- **생성물**: `docs/capabilities.md`(결정표 + 전체 목록 + 항목 상세) · 루트 `llms.txt` — `perl scripts/build-capabilities.pl`(`--check` 는 검사만; perl core 모듈뿐, `new-project.sh` 와 같은 전제). `./gradlew check` 의 `CapabilitiesCatalogTest` 와 CI 가 최신 여부를 본다.
- **가드**(`modules/platform` · `Capabilities*Test`): 모듈 · 앱 · 스크립트 ↔ 항목 양방향(**없으면 붙일 객체를 그대로 출력**), 스키마, `newProjectFlag` 를 `new-project.sh --dry-run` 이 받아들이는지 · `autoIncludes` 가 실제 의존 닫힘과 같은지, `config.prefixes` ↔ `@ConfigurationProperties`, `basePaths` ↔ 컨트롤러 · 함수형 라우트 매핑, 문서 경로 · 모듈 문서의 「프론트 짝」, `secrets` ↔ `docs/deploy.md` §7, 키워드(한/영) · `TODO` 잔여, 결정표 · 레시피 명령, 형제 react-skeleton 이 옆에 있으면 패키지 · 항목 id · 그쪽이 말하는 백엔드 모듈이 여기 있는지. 가드가 정말 무는지는 일부러 틀린 카탈로그를 먹이는 `CapabilitiesGuardsTest`.
- **`docs/new-project-recipe.md`**: 제품 한 문단 → 고를 것 → 명령 → 설정 · 비밀 → `scripts/dev.sh` → 검증 → `deploy/app.yaml`, 작업 예 3개(커뮤니티 · 유료 SaaS(`--db mysql`) · 콘텐츠 SSR). 예의 명령은 카탈로그의 `examples` 에서 계산한 것이고 `scripts/test-new-project.sh` 가 `--dry-run` 으로 받아들이는지(빠른 검사), `--full` 이 실제로 찍어 `./gradlew build` 한다(조합 8~10). react-skeleton 의 레시피와 서로 링크한다.
- **`scripts/new-project.sh`**: `--dry-run`(고른 모듈과 따라온 이유만 보이고 아무것도 쓰지 않는다). 찍은 프로젝트에는 `capabilities.json` 을 고른 모듈 · 앱만 남긴 stamped 모드로 걸러 쓰고(빠진 것은 `stampedFrom.omitted` 로 스켈레톤을 가리킨다) 생성물을 새 이름으로 다시 만든다. `rename-skeleton.sh` 는 끝에서 생성물을 다시 만든다.
- **문서 어긋남 수정**: `docs/modules/payment*.md` · `captcha-turnstile.md` 가 「프론트 짝: 없음」 이라 했지만 `@skeleton/payment` · `@skeleton/captcha-turnstile` 이 있다 — 고쳤고 이제 모듈 문서의 「프론트 짝」 과 카탈로그가 어긋나면 빌드가 실패한다. `ModuleDocumentationTest` 의 알려진 패키지 목록도 갱신.
- CLAUDE.md: 만들기 전에 `llms.txt` 부터 읽는다. README: 「고른다」 단계에 포인터.

## [1.1.1] - 2026-04-20

### Added
- `RequestLoggingFilter`: 요청 시작/종료를 `→` `←` pair 로그로 출력 (같은 traceId로 묶임)
- `application.yml` `connectionTimeZone=UTC` — DB 타임존 JVM과 무관하게 UTC 고정
- `application.yml` Flyway MySQL 버전 경고 억제 (ERROR 레벨)

### Changed
- traceId 관리는 `TraceIdFilter` (커스텀) 유지 결정 — Spring Boot 4 + Micrometer Brave autoconfig 가 우리 환경에서 안정적으로 붙지 않아서. 단일 서비스 PoC 에선 차이 없고, 멀티 언어(Python/JS) 환경에서 오히려 단순 (X-Request-Id 는 누구나 다룸)
- 로그 correlation 패턴은 `[traceId]` 만 출력 (app 이름은 기본 APPLICATION_NAME 자리에서 한 번만)

## [1.1.0] - 2026-04-20

### Added
- **traceId 기반 관찰가능성**: `TraceIdFilter`가 요청마다 MDC `traceId` 심고 응답 헤더 `X-Trace-Id`로 반환. 클라이언트 `X-Request-Id` 헤더 오면 승계
- **표준 에러 응답**: `ApiError` (RFC 7807 Problem Details 변형 + traceId + timestamp), `GlobalExceptionHandler` 가 전역 예외 캐치
- **도메인 예외 베이스**: `ApplicationException` — 상속해서 throw하면 HTTP status + title이 자동 매핑
- **로깅 패턴**: 모든 로그 라인에 `[appName,traceId]` 프리픽스 출력
- **패키지 구조 정립**: `api/`, `domain/`, `infra/`, `common/`, `config/` 경계와 책임 CLAUDE.md에 명시
- **샘플 `HelloController`** (`/api/v1/hello`) — 컨벤션 시연용

## [1.0.0] - 2026-04-20

### Added
- Spring Boot 4.0 + Kotlin 2.2 + JDK 21 기본 구성
- MySQL 드라이버, Flyway, Spring Data JDBC
- Spring Boot Actuator (`/health` 노출)
- Testcontainers 테스트 지원
- 멀티 스테이지 Dockerfile
- `docker-compose.yml` 로컬 dev 환경 (app + MySQL)
- GitHub Actions CI 워크플로
