-- modules:dashboard-jdbc — 타일 목표(하루 목표) (postgresql). 설계: docs/modules/dashboard-jdbc.md
-- 다른 브랜치의 미적용 마이그레이션에 기대지 않는다 (docs/schema-management.md)
-- 모두의 값 — 타일마다 한 줄. 기간 목표는 하루 목표 × 기간 일수로 서버가 계산한다. 돈 타일만 통화가 있다.
create table if not exists dashboard_targets (
    metric_key varchar(128)  primary key,              -- DashboardMetric.key
    per_day    bigint        not null check (per_day > 0),
    currency   char(3),                                 -- 돈 타일의 ISO 4217 통화, 그 밖은 null
    updated_by varchar(128)  not null,                  -- 마지막으로 바꾼 운영자 계정 id
    updated_at timestamptz   not null
);
