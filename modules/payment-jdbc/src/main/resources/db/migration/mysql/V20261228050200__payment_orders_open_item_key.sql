-- modules:payment-jdbc — 같은 품목의 열린 주문은 하나 (mysql). PostgreSQL 판과 같은 뜻.
-- MySQL 에는 부분 인덱스가 없어 유니크를 가상 생성 열 open_item_slot 에 건다: 열린 상태(PENDING · CONFIRMING)일 때만 open_item_key, 그 밖에는 NULL.
-- 상태로 정해지므로 이 열을 모르는 쓰기(옛 판)가 닫은 줄도 새 주문을 막지 않는다. 가상 열이라 테이블을 다시 쓰지 않는다.
-- allow-destructive: open_item_slot 은 같은 파일에서 더한 open_item_key 에서만 값을 얻는다 - 옛 판은 open_item_key 를 쓰지 않으므로 옛 쓰기의 줄은 늘 NULL 이라 유니크를 어길 수 없다
alter table payment_orders add column open_item_key varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */;
alter table payment_orders add column open_item_slot varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin
    generated always as (case when status in ('PENDING', 'CONFIRMING') then open_item_key end) virtual /* [jooq ignore stop] */;
create unique index uq_payment_orders_open_item on payment_orders (open_item_slot);
