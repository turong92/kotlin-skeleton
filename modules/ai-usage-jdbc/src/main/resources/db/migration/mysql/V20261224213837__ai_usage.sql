-- modules:ai-usage-jdbc — AI 사용량과 하루 한도 (MySQL). PostgreSQL 판과 같은 뜻.
-- 이름은 대소문자를 구분한다(utf8mb4_bin) - 기본 정렬(_0900_ai_ci)이면 다른 모델이 한 줄로 합쳐진다.

-- 하루 한도 계산용: 범위(전체 '*' 또는 용도)마다 한 줄. 보내기 전에 calls 를 올린다.
create table if not exists ai_usage_limits (
    day     date        not null,
    scope   varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    calls   bigint      not null,
    tokens  bigint      not null,
    primary key (day, scope)
);

-- 사람이 읽는 사용량. unknown_token_calls 는 calls 중 토큰을 모르는 횟수.
create table if not exists ai_usage_daily (
    day                  date         not null,
    purpose              varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    provider             varchar(64) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    model                varchar(128) /* [jooq ignore start] */ character set utf8mb4 collate utf8mb4_bin /* [jooq ignore stop] */ not null,
    calls                bigint       not null,
    unknown_token_calls  bigint       not null,
    input_tokens         bigint       not null,
    output_tokens        bigint       not null,
    primary key (day, purpose, provider, model)
);
