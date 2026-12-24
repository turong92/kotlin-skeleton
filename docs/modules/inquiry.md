# inquiry

문의 · 의견 받기 — 사람이 질문 · 기능 제안 · 오류 신고 · 기타를 한 줄 폼으로 보낸다. 로그인 없이도 되고(사람 확인 필요), 로그인한 호출은 계정이 붙고 사람 확인을 건너뛴다.
저장은 포트(`InquiryRepository`)이고 기본은 인메모리다 — DB 는 `inquiry-jdbc` 가 붙인다.

**공개 경로**(서블릿 웹 앱 + Spring Security 가 있을 때, 기본 켜짐 `skeleton.inquiry.enabled`): `POST /api/v1/inquiries` → 202 `{value: {status: "RECEIVED"}}`(`Cache-Control: no-store`).
본문 `{kind: QUESTION|FEATURE|BUG|OTHER, body(10~2000자), replyEmail?, context?(≤100자 선택 문자열 — 앱이 뜻을 정한다, 예: 어느 화면에서 왔는지), lang?(ko|en|ja), captchaToken?}`.
오류: 400 `INQUIRY.INVALID`(`data.violations` — 어긴 칸을 한꺼번에) · 400 `INQUIRY.CAPTCHA_FAILED` · 429 `INQUIRY.TOO_MANY`(`data.retryAfterSeconds`).
이 경로는 모듈이 공개로 풀어 준다(`PublicEndpointContributor`). 유효한 액세스 토큰이 오면 `Authentication.name`(auth 모듈에서는 계정 id)이 계정으로 붙는다 — 잘못된 토큰은 보안 필터가 401 로 먼저 막는다.

**접수 순서**: 값 검사 → 한도 → (로그인하지 않았으면) 사람 확인 → 저장 → 리스너. 한도를 사람 확인보다 앞에 둬 1회용 토큰을 헛쓰지 않는다. 한도는 로그인하지 않은 호출은 클라이언트 키(`ClientIps.limitKey`)별 `per-client`, 로그인한 호출은 계정별 `per-account` 를 `window` 동안.
한도 저장소는 `RateLimitStore` 빈이 있으면 그것(`redis-rate-limit` 이면 여러 대가 공유), 없으면 메모리(서버 한 대 기준, 다시 켜면 빈다).
본문 · 답장 이메일은 로그에 싣지 않는다(`InquiryRequest.toString` 이 가린다).

**사람 확인** `InquiryHumanCheck` — 기본은 **항상 통과**다. 공개 서비스는 하나를 켠다: `captcha-turnstile` 이 있으면 검증기를 자동으로 잇고(`InquiryTurnstileAutoConfiguration`, 앱이 `InquiryHumanCheck` 빈을 두면 그쪽이 이긴다), 아니면 앱이 직접 구현한다. 사람 확인 없이 열면 한도(`per-client`)만 남는다.
**접수 경보** `InquiryListener` — 저장 뒤 불린다(여럿 가능, 던져도 접수는 이미 끝났으니 삼킨다). `alert` 모듈이 있으면 `OwnerAlerts` 로 「문의 #번호 (종류)」 한 줄을 알린다(`InquiryAlertAutoConfiguration` — 본문 · 이메일은 싣지 않는다). `inquiryOwnerAlert` 빈을 두면 바꿀 수 있다. 경보 키는 **문의마다가 아니라 고정 하나**이고 최소 간격은 종류 `INQUIRY_RECEIVED` 의 기본 10분이다 - 도배가 와도 간격 안에서는 한 줄로 접히고(접은 수가 다음 경보에 실린다) 주인에게 경보가 쏟아지지 않는다. 간격은 `alert` 의 `skeleton.alert.intervals.INQUIRY_RECEIVED` 로 덮어쓴다.
**입력 검사** 본문 · 답장 이메일에 NUL 글자(U+0000)가 있으면 DB 에 닿기 전에 400 `INQUIRY.INVALID` 이다(PostgreSQL `text` 가 NUL 을 거부해 500 이 되던 것).
**보관 기한** `skeleton.inquiry.retention`(예 `365d`)을 정하면 처리 완료(DONE) 뒤 그만큼 지난 문의를 매일 04:50 에 지운다 - **기본은 비어 있어 지우지 않는다**(앱이 켠다), 정했는데 0 이하면 기동 실패(값을 비운 `retention:` 은 꺼짐). **돌릴 길이 있어야 한다** - `scheduler` 모듈이 없고 요청 구동 모드(`skeleton.job-queue.mode=on-request`)도 아니면 조용히 안 지우는 대신 기동 실패다. 미처리(NEW) · 처리 표시를 되돌린 문의는 남기고, 로그에는 지운 건수만 싣는다(본문 · 이메일 없음). `scheduler` 모듈이 있으면 그 타이머(`inquiry.retention`)로 돌고, 요청 구동 모드(인스턴스 0대 배포)는 깨우기가 `OnRequestTask` `inquiry-retention` 을 부른다. 지우기가 멱등이라 여러 인스턴스가 겹쳐 돌려도 안전하다. 저장소 포트에 `deleteHandledBefore(cutoff)` 가 늘었다(직접 구현한 `InquiryRepository` 는 이 메서드를 더한다).

**운영자 경로**(`skeleton.inquiry.admin.enabled=true` 일 때만 — 모듈 기본 꺼짐, 꺼져 있으면 경로가 없어 404; 익명 401 · 권한 없음 403):

| 메서드 · 경로 | 권한 | 하는 일 |
|---|---|---|
| `GET /api/v1/admin/inquiries?status&limit` | `inquiry.read` | 최신순 목록(`limit` 기본 100 · 최대 200, `status` = `NEW`·`DONE`, 모르는 값은 400). 줄 `{id, kind, body, replyEmail, signedIn, context, lang, status, createdAt, handledAt}` — 계정 id 는 없다(로그인해서 보냈는지만). 본문 · 이메일 원문이 드니 꼭 필요한 운영자에게만 |
| `PUT /api/v1/admin/inquiries/{id}/status {status}` | `inquiry.handle` | `DONE`(처리 시각을 적는다) · `NEW`(되돌리면 비운다). 없는 번호 404 `INQUIRY.NOT_FOUND` |

| `POST /api/v1/admin/inquiries/{id}/reply {body}` | `inquiry.handle` | 운영자의 답을 적는다(1~2000자, NUL 불가 — 아니면 400 `INQUIRY.INVALID`). 저장하면 `DONE` 이 되고 처리 시각 = 답 시각. **문의마다 한 번** — 둘째는 409 `INQUIRY.ALREADY_REPLIED`. 목록 · 응답 줄에 `reply {body, at}` 가 붙는다(쓴 운영자 표시는 싣지 않는다) |

권한은 기본 역할이 없어 전권(`ADMIN`)만 가진다 — 역할 관리에서 나눠 준다. 처리 표시는 `OperatorAuditLog` 에 `inquiry.status.changed`(대상 = 문의 번호, 상태만), 답은 `inquiry.replied`(본문 없음)를 남긴다.
**답이 문의한 사람에게 가는 길**은 앱이 정한다 — `InquiryReplyListener`(여럿 가능)를 빈으로 두면 답을 저장한 뒤 불린다(메일 · 알림함). **던지면 답 쓰기가 실패해 그대로 올라간다** — `InquiryAdminService.reply`(저장 · 상태 변경 · 리스너)는 `TransactionOperations` 빈이 있으면 한 트랜잭션이고(없으면 트랜잭션 없이 돈다), 운영자 경로는 감사 기록(`inquiry.replied`)까지 한 트랜잭션으로 묶는다. 그래서 리스너나 감사가 던지면 답까지 되돌아가 운영자가 다시 보낼 수 있다(리스너가 없으면 답은 기록만 된다). 저장소 포트에 `reply(id, reply)` 가 늘었다(직접 구현한 `InquiryRepository` 는 이 메서드를 더한다 — 이미 답이 있으면 null).
**답장 메일** `skeleton.inquiry.reply-mail.enabled=true`(기본 꺼짐) — `notification-mail`(켠 상태)과 `job-queue-jdbc` 가 있으면 답을 문의한 사람의 답장 이메일로 보낸다(`InquiryReplyMailAutoConfiguration`). 켰는데 하나라도 없으면 **기동 실패**다(답은 문의마다 한 번뿐이라 조용히 저장만 하면 나중에 보낼 길이 없다).
답 저장과 같은 트랜잭션에서 작업 `inquiry-reply-mail` 을 넣는다: 답이 되돌아가면 나가지 않고, 답이 남으면 서버가 죽어도 나중에 나간다(실패는 작업 큐가 다시 시도한다 — 끝내 못 보낸 것은 `alert` 의 `JOB_DEAD` 경보나 `jobs` 표에서 본다. 문의 목록에는 안 보인다). 같은 트랜잭션이 되려면 저장소가 `inquiry-jdbc` 여야 한다. 작업에는 문의 번호만 싣고 보낼 때 다시 읽으므로, 보관 기한으로 지워졌거나 탈퇴해 답장 주소가 비워진 문의는 보내지 않는다. 멱등 키는 문의 번호 + 답 시각이다 — 메일 서버가 받은 직후 완료를 적기 전에 죽으면 한 번 더 나갈 수 있고, 그때 `Message-ID` 가 같다.
켰든 아니든 **탈퇴 때 답장 이메일을 비운다**(이 버전 전에 탈퇴한 계정의 문의는 연결이 끊겨 있어 가려낼 수 없다). 문의 원문은 로그인해서 보낸 문의에만 싣는다 — 로그인 없이 남의 주소를 적어 아무 글이나 이 서비스 메일로 보내는 것을 막는다. 문구는 ko · en 내장이고(문의의 `lang`, 그 밖은 `default-locale`) `InquiryReplyMails` 빈으로 바꾼다 — html 은 값을 이스케이프하고, 제목에 사용자 글을 넣지 않는다. 이미 `InquiryReplyListener` 로 메일을 보내던 앱은 켜면 두 통이 나가니 하나만 둔다. 저장소 포트에 `forgetReplyEmail(accountId)` 가 늘었다(직접 구현한 `InquiryRepository` 는 이 메서드를 더한다).
**읽기 포트** `InquiryAdminReader`(`page(InquiryFilter(status, kind, replied), page, size)` · `get(id)`) — 다른 프로세스(통합 어드민)가 앱 DB 를 **직접 읽을** 때 쓰는 select 전용 포트다. `inquiry-read` 가 JDBC 구현을 자동으로 등록한다(`@ConditionalOnMissingBean`). 최신순, `size` 최대 200, 거름 조건에 맞는 전체 수를 같이 준다. 쓰기(답 · 처리 표시)는 읽기 포트가 아니라 앱 api(위 경로)를 거친다.
이 모듈이 주는 운영 쪽은 목록 · 처리 표시 · 답까지다 — 운영 화면은 앱이 만든다(`InquiryAdminService` 빈을 써도 된다).

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:inquiry"))` |
| 함께 오는 모듈 | `inquiry-read`, `platform` |
| 컴파일 전용 | `alert`, `captcha-turnstile`, `job-queue-jdbc`, `notification-mail`, `scheduler` |
| 설정 접두사 | `skeleton.inquiry` — [docs/config/modules/inquiry.yml](../config/modules/inquiry.yml) |
| 기본 동작 | 켜짐. 저장은 인메모리, 사람 확인은 항상 통과, 서블릿 앱이면 `POST /api/v1/inquiries` 도 켜진다. 운영자 경로는 꺼짐(404). |
| 부팅에 필요한 것 | `TimeProvider` 빈(platform). 운영에는 `inquiry-jdbc`(저장)와 사람 확인이 필요하다. |
| 교체 지점 | `InquiryRepository`, `InquiryHumanCheck`(사람 확인), `InquiryListener`(접수 뒤 — 여럿 가능), `InquiryReplyListener`(답 뒤 — 여럿 가능), `InquiryAdminReader`, `InquiryController`, `InquiryAdminController`, `inquiryPermissionDeclaration`, `inquiryOwnerAlert`, `InquiryReplyMails`(답장 메일 문구), `inquiryReplyMailListener`, `inquiryReplyMailJobHandler`, `inquiryErasureListener` |
| 마이그레이션 | 없음 (`inquiry-jdbc` 가 가진다) |
| 프론트 짝 | `@skeleton/inquiry` |
| 테스트 | `modules/inquiry/src/test` |

계정이 지워질 때 문의의 답장 이메일을 비우고 계정 연결을 끊는 고리(`InquiryErasureListener` — 본문은 남는다)가 함께 등록된다(`AccountErasureListener`). 본문에 개인정보가 들어올 수 있으니 보관 기간은 앱이 정한다(이 모듈은 지우지 않는다).

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
