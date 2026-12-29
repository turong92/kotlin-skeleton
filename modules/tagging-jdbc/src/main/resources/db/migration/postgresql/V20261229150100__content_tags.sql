-- modules:tagging-jdbc — 정해 둔 목록의 태그 (PostgreSQL)
-- 대상 표로 가는 FK 는 없다 - 대상은 앱의 것이라 지울 때 앱이 ContentTags.remove 를 부른다.
create table if not exists content_tags (
    kind        varchar(64)  not null,
    target_id   varchar(128) not null,
    tag         varchar(40)  not null,
    created_at  timestamptz  not null,
    primary key (kind, target_id, tag)
);
create index if not exists idx_content_tags_tag on content_tags (kind, tag, target_id);

-- 같은 대상을 동시에 바꾸는 요청을 한 줄로 세우는 잠금 줄. 지우지 않는다.
create table if not exists content_tag_targets (
    kind       varchar(64)  not null,
    target_id  varchar(128) not null,
    primary key (kind, target_id)
);
