-- modules:dashboard-jdbc — 타일 목표(하루 목표) (mysql). PostgreSQL 판과 같은 뜻.
-- 타일 키는 이진 정렬이다 — MySQL 기본 정렬은 대소문자를 같게 본다. collate 는 jOOQ DDLDatabase 가 못 읽는 절이라 마커로 가린다 (docs/persistence-jooq.md).
create table if not exists dashboard_targets (
    metric_key varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ primary key,
    per_day    bigint        not null check (per_day > 0),
    currency   char(3)       null,
    updated_by varchar(128)  not null,
    updated_at datetime(6)   not null
);
