-- modules:payment-jdbc — 정산 대사 자리 (postgresql). 결제사 · 정산 날짜마다 한 줄: 기본 키가 「서버가 여럿이어도 그 날짜의 대사 작업은 하나」를 가른다.
-- 장부를 고치지 않는다 — 맞춰 본 결과(불일치 줄 수 · 시각)만 남긴다. 세부는 로그와 운영자 경보.
create table if not exists payment_settlement_runs (
    provider    varchar(40) not null,
    settle_date date        not null,
    mismatches  integer,
    checked_at  timestamptz,
    created_at  timestamptz not null,
    primary key (provider, settle_date)
);
