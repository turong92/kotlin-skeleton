-- modules:payment-jdbc — 결제사가 말한 수수료 (postgresql). 결제사 정산 한 줄 = 한 줄: 기본 키 (provider, line_key) — 같은 줄을 다시 받으면 덮는다(멱등).
-- 장부 주문 줄은 고치지 않는다 — 사실을 더할 뿐. 계정 id 를 담지 않는다(주문 id 로 잇는다). fee 는 부호 그대로(되돌린 수수료는 음수).
create table if not exists payment_fee_lines (
    provider     varchar(40)  not null,
    line_key     varchar(200) not null,  -- 토스: 결제 paymentKey / 취소 transactionKey
    order_id     varchar(40)  not null,
    refund_id    varchar(40),            -- 환불(취소 · 조정) 줄만
    kind         varchar(16)  not null,  -- PAYMENT | REFUND
    currency     char(3)      not null,
    amount       bigint       not null,
    fee          bigint       not null,
    withheld_tax bigint       not null,  -- 결제사가 대신 낸 세금(판매 대행만, 토스 0)
    payout       bigint       not null,  -- 결제사가 말한 지급액
    payout_date  date,
    recorded_at  timestamptz  not null,
    primary key (provider, line_key)
);

create index if not exists idx_payment_fee_lines_order on payment_fee_lines (order_id);
create index if not exists idx_payment_fee_lines_refund on payment_fee_lines (refund_id);
