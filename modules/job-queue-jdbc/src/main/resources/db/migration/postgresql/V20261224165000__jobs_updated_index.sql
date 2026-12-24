-- modules:job-queue-jdbc — 보관 정리와 상태를 고른 관리 목록의 색인(status, updated_at). 상태를 고르지 않은 목록은 전체 수를 세느라 어차피 표를 훑어서 따로 두지 않는다 - 잡마다 쓰기만 는다. 데이터는 옮기지 않는다.
-- 줄이 아주 많은 표에서는 색인 만들기가 표 크기에 비례해 오래 걸리고 그동안 쓰기가 느려지거나 막힐 수 있다 - 한가한 시간에 배포한다
create index if not exists idx_jobs_status_updated on jobs (status, updated_at, id);
