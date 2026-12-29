-- modules:tagging-jdbc — 정해 둔 목록의 태그 (MySQL). PostgreSQL 판과 같은 뜻.
-- id 는 대소문자를 구분한다(utf8mb4_bin) - 기본 정렬(_0900_ai_ci)이면 "Ab" 와 "ab" 가 같은 대상이 된다.
create table if not exists content_tags (
    kind        varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    target_id   varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    tag         varchar(40) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    created_at  datetime(6)  not null,
    primary key (kind, target_id, tag)
    /* [jooq ignore start] */,
    index idx_content_tags_tag (kind, tag, target_id)
    /* [jooq ignore stop] */
);

-- 같은 대상을 동시에 바꾸는 요청을 한 줄로 세우는 잠금 줄. 지우지 않는다.
create table if not exists content_tag_targets (
    kind       varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    target_id  varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    primary key (kind, target_id)
);
