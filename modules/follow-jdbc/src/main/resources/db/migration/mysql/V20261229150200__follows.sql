-- modules:follow-jdbc — 대상 팔로우 (MySQL). PostgreSQL 판과 같은 뜻.
-- id 는 대소문자를 구분한다(utf8mb4_bin) - 기본 정렬(_0900_ai_ci)이면 "Ab" 와 "ab" 가 같은 대상이 된다.
-- 색인은 가장 긴 것이 (128 + 64 + 128) × 4 + 8 = 1288 바이트로 한도 3072 안이다.
create table if not exists follows (
    account_id  varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    kind        varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    target_id   varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    alert_on    boolean      not null,
    created_at  datetime(6)  not null,
    primary key (account_id, kind, target_id)
    /* [jooq ignore start] */,
    index idx_follows_target (kind, target_id, alert_on, account_id),
    index idx_follows_recent (account_id, kind, created_at, target_id)
    /* [jooq ignore stop] */
);
