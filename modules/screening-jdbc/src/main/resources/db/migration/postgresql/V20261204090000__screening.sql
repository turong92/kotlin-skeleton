-- modules:screening-jdbc — 말 걸러내기: 사전 · 일별 통계 · 거절 기록 (PostgreSQL). 설계: docs/modules/screening.md
-- 사전은 3열만이라 표에 직접 넣어도 된다 (normalized 는 앱이 다듬는 꼴 — 직접 넣었으면 reload 전엔 안 보인다).
create table if not exists screening_terms (
    kind        varchar(40)  not null,
    normalized  varchar(100) not null,
    term        varchar(200) not null,
    primary key (kind, normalized)
);

-- 하루 · 종류 · 말(없으면 빈 문자열) 하나의 횟수
create table if not exists screening_stats (
    stat_day  date         not null,
    kind      varchar(40)  not null,
    term      varchar(100) not null,
    hits      integer      not null default 0,
    primary key (stat_day, kind, term)
);

-- 거절 기록 — 글 본문은 담지 않는다. 목록은 (created_at DESC, id DESC) 키셋
create table if not exists screening_rejections (
    id          bigint generated always as identity primary key,
    ref         varchar(128),
    terms       varchar(500) not null,
    created_at  timestamptz  not null
);
create index if not exists screening_rejections_recent on screening_rejections (created_at desc, id desc);
