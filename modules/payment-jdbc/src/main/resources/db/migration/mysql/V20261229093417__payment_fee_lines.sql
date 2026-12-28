-- modules:payment-jdbc — 결제사가 말한 수수료 (mysql). 결제사 정산 한 줄 = 한 줄: 기본 키 (provider, line_key) — 같은 줄을 다시 받으면 덮는다(멱등).
-- 장부 주문 줄은 고치지 않는다 — 사실을 더할 뿐. 계정 id 를 담지 않는다(주문 id 로 잇는다). fee 는 부호 그대로(되돌린 수수료는 음수).
-- 결제사 키 · 우리 id 열은 이진 정렬(utf8mb4_bin) — 대소문자만 다른 두 결제 키가 한 줄로 합쳐지지 않게, 장부 표의 order_id · id 와 조인되게(V20261009124513 머리말).
-- 인덱스는 인라인(MySQL 8.4 엔 `create index if not exists` 가 없다) · collate 와 함께 jOOQ 마커 안.
create table if not exists payment_fee_lines (
    provider     varchar(40)  not null,
    line_key     varchar(200) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,  -- 토스: 결제 paymentKey / 취소 transactionKey
    order_id     varchar(40)  /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    refund_id    varchar(40)  /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */,           -- 환불(취소 · 조정) 줄만
    kind         varchar(16)  not null,  -- PAYMENT | REFUND
    currency     char(3)      not null,
    amount       bigint       not null,
    fee          bigint       not null,
    withheld_tax bigint       not null,  -- 결제사가 대신 낸 세금(판매 대행만, 토스 0)
    payout       bigint       not null,  -- 결제사가 말한 지급액
    payout_date  date,
    recorded_at  datetime(6)  not null,
    primary key (provider, line_key)
    /* [jooq ignore start] */,
    index idx_payment_fee_lines_order (order_id),
    index idx_payment_fee_lines_refund (refund_id)
    /* [jooq ignore stop] */
);
