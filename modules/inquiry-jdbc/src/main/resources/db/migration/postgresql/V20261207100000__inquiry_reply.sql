-- modules:inquiry-jdbc — 운영자의 답 (PostgreSQL). 더하기만 한다(expand) - 기존 행은 답 없음(null)으로 남는다.
-- reply_body 가 null 이 아니면 답한 문의. 본문은 개인정보가 섞일 수 있어 로그 · 경보에 싣지 않는다. replied_by 는 앱이 정한 운영자 표시.
alter table inquiries add column if not exists reply_body text;
alter table inquiries add column if not exists replied_at timestamptz;
alter table inquiries add column if not exists replied_by varchar(64);
