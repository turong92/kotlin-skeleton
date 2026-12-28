-- modules:payment-jdbc — 같은 품목의 열린 주문은 하나 (postgresql). 동결된 V20261009124513__payment_ledger.sql 을 고치지 않고 더한다.
-- open_item_key = sha256(계정 id \n itemType \n itemRef \n 수량). 결제창 주문에 한 번 쓰고 닫혀도 지우지 않는다.
-- 유니크는 열린 상태(PENDING · CONFIRMING)의 줄에만 건다(부분 인덱스) - "열렸는가"는 상태로 정해지므로, 이 열을 모르는 쓰기(롤링 · 롤백 중의 옛 판)가 닫은 줄도 새 주문을 막지 않는다.
-- 키가 다른 연타 · 확인 중 재결제가 두 번째 주문이 되지 않게 한다. 옛 줄은 NULL 이라 막지 않는다(채워 넣지 않는다).
alter table payment_orders add column open_item_key varchar(64);
create unique index if not exists uq_payment_orders_open_item on payment_orders (open_item_key) where status in ('PENDING', 'CONFIRMING');   -- NULL 은 서로 겹치지 않는다
