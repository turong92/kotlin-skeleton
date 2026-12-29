-- modules:follow-jdbc — 대상 팔로우 (PostgreSQL)
-- 계정 표 · 대상 표로 가는 FK 는 없다 - 탈퇴는 AccountErasureListener 가, 대상을 지울 때는 앱이 Follows.removeTarget 으로 지운다.
create table if not exists follows (
    account_id  varchar(128) not null,
    kind        varchar(64)  not null,
    target_id   varchar(128) not null,
    alert_on    boolean      not null,
    created_at  timestamptz  not null,
    primary key (account_id, kind, target_id)
);
-- 알림 받을 사람 · 팔로우한 사람 수
create index if not exists idx_follows_target on follows (kind, target_id, alert_on, account_id);
-- 내 목록 (최근 순)
create index if not exists idx_follows_recent on follows (account_id, kind, created_at, target_id);
