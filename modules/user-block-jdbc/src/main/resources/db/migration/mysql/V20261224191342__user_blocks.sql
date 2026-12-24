-- modules:user-block-jdbc — 사용자 차단 (MySQL). PostgreSQL 판과 같은 뜻.
-- id 는 대소문자를 구분한다(utf8mb4_bin) - 기본 정렬(_0900_ai_ci)이면 "Ab" 와 "ab" 가 같은 사람이 된다.
create table if not exists user_blocks (
    id                  varchar(40) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null primary key,
    blocker_id          varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    blocked_account_id  varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    blocked_author_id   varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    created_at          datetime(6)  not null
    /* [jooq ignore start] */,
    unique key uq_user_blocks_blocker_author (blocker_id, blocked_author_id),
    index idx_user_blocks_blocked_account (blocked_account_id)
    /* [jooq ignore stop] */
);
