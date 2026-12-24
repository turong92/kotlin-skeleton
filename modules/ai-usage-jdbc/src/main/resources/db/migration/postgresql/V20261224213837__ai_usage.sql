-- modules:ai-usage-jdbc — AI 사용량과 하루 한도 (PostgreSQL)
-- 프롬프트 · 답 · 사용자 id 는 두지 않는다. 하루 줄 수가 용도 × 회사 × 모델뿐이라 오래된 줄을 지우는 작업도 두지 않는다.

-- 하루 한도 계산용: 범위(전체 '*' 또는 용도)마다 한 줄. 보내기 전에 calls 를 올린다.
create table if not exists ai_usage_limits (
    day     date        not null,
    scope   varchar(64) not null,
    calls   bigint      not null,
    tokens  bigint      not null,
    primary key (day, scope)
);

-- 사람이 읽는 사용량. unknown_token_calls 는 calls 중 토큰을 모르는 횟수.
create table if not exists ai_usage_daily (
    day                  date         not null,
    purpose              varchar(64)  not null,
    provider             varchar(64)  not null,
    model                varchar(128) not null,
    calls                bigint       not null,
    unknown_token_calls  bigint       not null,
    input_tokens         bigint       not null,
    output_tokens        bigint       not null,
    primary key (day, purpose, provider, model)
);
