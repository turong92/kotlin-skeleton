# job-queue-jdbc

`jobs` 테이블 기반 재시도 큐다: `JobQueue` · `JobHandler`, `FOR UPDATE SKIP LOCKED`, 백오프, DEAD 처리. 여러 인스턴스에서 안전하다.
핸들러는 멱등이어야 한다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:job-queue-jdbc"))` |
| 함께 오는 모듈 | `platform`, `persistence-jdbc` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.job-queue` — [docs/config/modules/job-queue-jdbc.yml](../config/modules/job-queue-jdbc.yml) |
| 기본 동작 | 켜짐. 워커 id(`locked_by`)는 정하지 않으면 **시작할 때마다** 새로 만든다(CRaC 복원한 인스턴스끼리 같은 값을 쓰지 않게). |
| 부팅에 필요한 것 | `DataSource` 와 `db-*` 모듈 하나, 그리고 이 모듈의 마이그레이션이 적용된 스키마. |
| 교체 지점 | `JobQueue`, `JdbcJobAdminReader`, `JobAdminService`, `JobLanes`(차선 - 기본 없음), `JobWake`(platform 의 포트 - 있으면 커밋 뒤 · drain 끝에 깨우기를 예약, 기본 없음) |
| 마이그레이션 | `modules/job-queue-jdbc/src/main/resources/db/migration/postgresql`, `modules/job-queue-jdbc/src/main/resources/db/migration/mysql` |
| 프론트 짝 | 없음 |
| 테스트 | `modules/job-queue-jdbc/src/dbTest` (PostgreSQL · MySQL 컨테이너로 두 번 돈다 (`postgresTest`, `mysqlTest`)) |

**간격 둘** — 집기는 `poll-interval`(2초), 정리(지난 잠금 복구 · 미처리 종류 확인 · 보관 정리)는 `maintenance-interval`(30초)마다 돈다. 죽은 워커의 잡은 `stale-lock-timeout` 이 지난 뒤 최대 `maintenance-interval` 만큼 더 늦게 돌아온다.
보관 정리와 상태를 고른 관리 목록은 `(status, updated_at, id)` 색인(마이그레이션 `V20261224165000__jobs_updated_index` - 줄이 많은 표는 한가한 때 배포)을 탄다.

**종료** — 신호를 받으면 집었지만 시작하지 않은 잡은 도는 잡을 기다리지 않고 바로 `PENDING` 으로 돌아간다(시도를 쓰지 않는다, 요청 구동도 같다). 요청 구동에서 **도는** 잡은 웹 서버의 정상 종료가 기다리고, 그 안에 못 끝내 프로세스가 내려가면 시도 1회를 쓴 채 스테일 복구로 돌아온다.

**관리용 읽기와 다시 시도** — 통합 어드민 같은 다른 프로세스가 앱 DB 를 직접 읽을 때 쓴다(경로는 이 모듈이 만들지 않는다 — 앱이 api 로 감싼다).
- `JdbcJobAdminReader`(select 만 — 읽기 전용 DB 계정으로도 돈다): `page(JobFilter(status, type), page, size)` 는 `updated_at desc, id desc` 순에 전체 수를 같이 주고(`size` 1~200), `get(id)`, `counts()` 는 종류 × 상태별 줄 수(DONE 제외). 줄에 `payloadJson` 원문이 있어 개인정보가 섞일 수 있다 — 읽기 기록은 부르는 쪽이 남긴다.
- `JobAdminService.retry(id)`: **DEAD 인 잡만** 대기(PENDING)로 되돌린다(시도 횟수 0, 지금 집힐 수 있게, 임대 비움 — 마지막 오류는 다음 시도가 덮어쓸 때까지 남는다). DEAD 가 아니면 409 `JOB.NOT_RETRYABLE`, 없으면 404 `JOB.NOT_FOUND`(`ApplicationException` 이라 앱의 오류 처리가 그대로 응답으로 바꾼다). 성공하면 잡을 넣을 때와 같이 **바깥 트랜잭션이 커밋된 뒤**(없으면 바로) 같은 프로세스의 일꾼을 깨우고 `JobWake` 가 있으면 깨우기를 예약한다(롤백이면 부르지 않는다). 핸들러가 멱등이어야 한다는 전제가 다시 시도에도 그대로다.

`skeleton.web.client-ip.mode=edge-secret` 이면 깨우기 주소(`skeleton.job-queue.wake.path`, POST)는 원점 비밀(`X-Origin-Auth`) 관문의 면제 경로다 — 이 모듈이 `EdgeSecretExemptPaths` 로 알린다. 자기 인증은 `X-Wake-Secret` 이 한다([클라이언트 IP](../client-ip.md)).

자세히: [재시도 큐 상세](../job-queue-jdbc.md) · [스키마 관리](../schema-management.md)

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
