-- modules:user-block-jdbc — 사용자 차단 (PostgreSQL)
-- 차단은 공개 작성자 id(blocked_author_id)에 건다. blocked_account_id 는 그 계정이 탈퇴할 때 지우려고만 둔다 - 응답에 싣지 않는다.
create table if not exists user_blocks (
    id                  varchar(40)  not null primary key,
    blocker_id          varchar(128) not null,
    blocked_account_id  varchar(128) not null,
    blocked_author_id   varchar(128) not null,
    created_at          timestamptz  not null,
    constraint uq_user_blocks_blocker_author unique (blocker_id, blocked_author_id)
);
create index if not exists idx_user_blocks_blocked_account on user_blocks (blocked_account_id);
