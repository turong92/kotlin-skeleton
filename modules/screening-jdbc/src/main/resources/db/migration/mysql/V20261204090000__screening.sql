-- modules:screening-jdbc — 말 걸러내기: 사전 · 일별 통계 · 거절 기록 (MySQL). PostgreSQL 판과 같은 뜻.
-- 사전어는 대소문자 · 글자 모양까지 그대로 비교한다 (utf8mb4_bin).
create table if not exists screening_terms (
    kind        varchar(40)  /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    normalized  varchar(100) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    term        varchar(200) not null,
    primary key (kind, normalized)
);

create table if not exists screening_stats (
    stat_day  date         not null,
    kind      varchar(40)  /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    term      varchar(100) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    hits      integer      not null default 0,
    primary key (stat_day, kind, term)
);

create table if not exists screening_rejections (
    id          bigint       not null auto_increment primary key,
    ref         varchar(128) null,
    terms       varchar(500) not null,
    created_at  datetime(6)  not null
    /* [jooq ignore start] */,
    index screening_rejections_recent (created_at desc, id desc)
    /* [jooq ignore stop] */
);
