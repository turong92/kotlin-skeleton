-- account_signup_sources (mysql). 다른 브랜치의 미적용 마이그레이션에 기대지 않는다 (docs/schema-management.md)
-- modules:account-jdbc — 계정의 가입 출처(첫 접촉 UTM · 유입 호스트). skeleton.account.signup-source.enabled=true 일 때만 줄이 생긴다.
-- 계정당 한 줄 · 처음 값 유지. 계정을 지우면(ERASED) 지우기 고리가 지우고, 계정 줄이 지워지면 함께 지워진다. 새 표라서 옛 버전은 이 표를 모르고 그대로 돈다(expand).
-- 전체 유입 주소 · 쿼리 · 클릭 id 는 담지 않는다 — 값은 서버가 거른 소문자 `a-z 0-9 - _ .` 100자 이하.
create table if not exists account_signup_sources (
    account_id    varchar(40)  not null primary key,   -- accounts.id 와 같은 기본 정렬(외래 키가 맞는다)
    source        varchar(100) not null,               -- utm_source, 없으면 유입 호스트, 둘 다 없으면 (direct)
    medium        varchar(100),
    campaign      varchar(100),
    referrer_host varchar(100),
    created_at    datetime(6)  not null
    /* [jooq ignore start] */,
    foreign key (account_id) references accounts (id) on delete cascade
    /* [jooq ignore stop] */
);
