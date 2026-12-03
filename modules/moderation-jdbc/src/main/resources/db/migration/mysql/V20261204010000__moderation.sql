-- modules:moderation-jdbc — 신고 · 가림 상태 (MySQL). PostgreSQL 판과 같은 뜻.
create table if not exists moderation_targets (
    target_kind  varchar(64)  not null,
    target_id    varchar(128) not null,
    status       varchar(16)  not null,
    hidden_by    varchar(16)  null,
    restorable   boolean      not null default true,
    count_since  datetime(6)  null,
    updated_at   datetime(6)  not null,
    updated_by   varchar(128) null,
    primary key (target_kind, target_id),
    index idx_moderation_targets_status (status, target_kind, target_id)
);

create table if not exists moderation_reports (
    id           bigint       not null auto_increment primary key,
    target_kind  varchar(64)  not null,
    target_id    varchar(128) not null,
    reporter_id  varchar(128) not null,
    reason       varchar(64)  not null,
    counted      boolean      not null,
    snapshot     text         null,
    resolution   varchar(16)  null,
    resolved_by  varchar(128) null,
    resolved_at  datetime(6)  null,
    created_at   datetime(6)  not null,
    unique key uq_moderation_reports_reporter (target_kind, target_id, reporter_id),
    -- 부분 인덱스가 없다 - 열린 신고(resolution is null)가 맨 앞이라 같은 범위만 읽는다
    index idx_moderation_reports_open (resolution, target_kind, target_id)
);
