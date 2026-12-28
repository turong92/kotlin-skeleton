-- modules:payment-jdbc — 같은 품목의 열린 주문은 하나 (mysql). PostgreSQL 판과 같은 뜻.
alter table payment_orders add column open_item_key varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */;
create unique index uq_payment_orders_open_item on payment_orders (open_item_key);
