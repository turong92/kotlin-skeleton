# moderation

신고 접수 · 자동 숨김 · 운영자 처리. 대상은 `(kind, id)` 문자열 쌍이라 앱의 어떤 글·댓글·사용자에도 붙는다. 신고는 `report(kind, id, reporterId, reason, counted, snapshot)` — **신고자당 한 번**(같은 사람이 다시 하면 `accepted=false`), `counted=false` 면 기록만 하고 세지 않는다. 세는 신고가 `auto-hide-threshold`(기본 3)가 되면 대상이 `HIDDEN`(`hiddenBy=AUTO`)이 된다. 풀면(`unhide`) 그 시각 이전 신고는 다시 세지 않는다.
운영자 처리: `uphold`(인정 — 숨김 유지, 열린 신고 닫고 사본 비움) · `dismiss`(기각 — 열린 신고 닫고, **자동으로** 가려진 것만 되살리고 운영자가 가린 것은 그대로, 되살릴 때 옛 신고는 다시 세지 않는다) · `hide` · `unhide`. `setRestorable(kind, id, false)` 로 되살릴 수 없게 표시한 대상의 풀기는 `409 MODERATION.NOT_RESTORABLE`. 앱 화면은 `ModerationVisibility.hidden(kind, ids)` 로 한 번에 가려질 id 를 묻는다. 대기열은 열린 신고가 있는 대상을 최근 신고 순으로 키셋 커서로 준다(사유별 개수 · 최근 사본 포함).
**대상 상태 또는 미해결 신고가 바뀔 때마다**(가림 · 풀림 · 신고가 처음 생김 · 신고를 인정/기각으로 닫음 — 상태가 그대로여도) 같은 트랜잭션에 `moderation.changed` 일(`{"targetKind","targetId"}` — id 만)이 `JobQueue` 에 한 줄 들어간다. 롤백되면 일도 없다. 처리기는 이 모듈에 없다 — 앱이 `JobHandler` 로 두고 현재 상태는 `moderation_targets` 에서 다시 읽는다. 앱 효과(예: 「HIDDEN 이거나 미해결 신고가 있으면 사진을 먼저 가림」)는 이 처리기 한 곳에서 다시 계산한다. 앱이 글을 영구 삭제할 때는 같은 트랜잭션에서 `forget(kind, id)` 로 그 대상의 상태 줄과 신고 줄을 지운다(일은 넣지 않고, 운영 HTTP 경로에는 없다). MySQL 에서 종류 · id · 신고자는 대소문자를 구분한다(`utf8mb4_bin`). 신고 · 문턱 조회는 잠금 읽기(`for share`)라 바깥 트랜잭션 안에서 불러도 먼저 커밋된 신고를 본다.

**운영자 경로**(`skeleton.moderation.admin.enabled=true` 일 때만 — 꺼져 있으면 404). 권한 `moderation.read` · `moderation.manage`(기본 역할 없음, 전권만). 처리는 `OperatorAuditLog` 에 남는다(`moderation.report.upheld|dismissed` · `moderation.target.hidden|unhidden`).

| 메서드 · 경로 | 권한 | 하는 일 |
|---|---|---|
| `GET /queue` | read | 열린 신고 대기열(`kind`, `cursor`, `limit`) |
| `GET /targets` | read | 대상 목록(`status`, `kind`, `cursor`, `limit`) |
| `POST /targets/{kind}/{id}/uphold` · `dismiss` · `hide` · `unhide` | manage | 처리 |

**사용자 신고 경로**(`skeleton.moderation.reports.enabled=true` 일 때만 — 꺼져 있으면 404). `POST /api/v1/reports` `{kind, id, reason, note?}` → 받으면 언제나 204. 두 번째 신고인지 · 이미 가려졌는지 · 몇 명이 신고했는지는 알려 주지 않는다. 대상이 있고 이 사람이 볼 수 있는지, 사본에 무엇을 담을지는 종류별 `UserContentSource`(platform `common.content`) 빈이 답한다 — 앱이나 글을 가진 모듈이 꽂고, 하나도 없으면 모든 신고가 400 이다. `note`(500자, 제어문자는 지우고 한 줄로 편다)는 사본 앞에 붙어 신고가 처리될 때 사본과 함께 비워진다. 사본의 모양은 `[note] 메모`(있을 때만) · 빈 줄 · `[content]` 줄 · 글이다 — 메모가 없어도 `[content]` 가 앞에 있어 글쓴이가 제목으로 신고자의 말을 흉내 내지 못한다.
오류: 모르는 종류 · 사유 · 긴 메모 400, 자기 글 `400 MODERATION.SELF_REPORT`, 로그인 안 함 401, 없거나 볼 수 없는 대상 404, 한도 초과 429(한도는 `RateLimitStore` 빈, 없으면 서버 메모리. 틀린 요청도 센다). `kind`(64자) · `id`(128자) · `reason`(64자)이 비었거나 길면 한도를 세기 전에 400 `errors[].field` 로 답한다.

**`ModerationListener`**: 대상 상태나 신고가 바뀐 뒤 같은 트랜잭션에서 불린다. 같은 DB 의 글 상태를 함께 바꿀 때 쓴다 — 예외를 던지면 신고 · 처리도 롤백되고, 같은 상태로 여러 번 불릴 수 있다.

**`moderation.changed` 처리기는 켠 앱이 반드시 둔다.** 글 상태를 `ModerationListener` 로 이미 맞추는 앱(board 가 그렇다)도 마찬가지다 — 없으면 일이 쌓이다가 유예(`skeleton.job-queue.unhandled-type-grace`, 기본 1일) 뒤 DEAD 가 된다. 더 할 일이 없으면 빈 처리기면 된다(본: `apps/sample` 의 `board/ModerationChangedJobHandler`).

**게시판과 함께 쓸 때 — 신고로 가려진 글은 여기서 먼저 푼다.** `board` 가 있으면 글(`board.post`) · 댓글(`board.comment`)의 숨김과 되살림이 스스로 이어진다. 신고 쪽이 `HIDDEN` 인 동안 게시판에서 공개로 되돌리면 `409 BOARD.HIDDEN_BY_REPORTS` 다. 신고가 틀렸으면 `dismiss`, 이미 `uphold` 했거나 운영자가 `hide` 로 가렸으면 `unhide`. 자세한 순서는 [board](board.md#신고--차단-moderation--user-block).

**탈퇴**: 계정이 완전히 지워질 때 그 사람이 낸 신고의 `reporter_id` 를 되돌릴 수 없는 표지로 바꾸고 그 사람이 쓴 메모를 사본에서 뺀다(`ModerationErasure`, `AccountErasureListener`). 신고 줄은 남아 쌓인 수와 숨김이 그대로다. 처리한 운영자의 계정 id(`resolved_by` · `updated_by`)는 처리 기록이라 남는다.

| 항목 | 내용 |
|---|---|
| 의존성 한 줄 | `implementation(project(":modules:moderation"))` |
| 함께 오는 모듈 | `platform` |
| 컴파일 전용 | 없음 |
| 설정 접두사 | `skeleton.moderation` — [docs/config/modules/moderation.yml](../config/modules/moderation.yml) |
| 기본 동작 | 꺼짐. `skeleton.moderation.enabled=true` 로 켜면 `Moderation` · `ModerationVisibility` 가 선다. 운영자 경로는 `admin.enabled` 도 있어야 열린다. |
| 부팅에 필요한 것 | 켰을 때: 저장소 `ModerationStore` 와 `ModerationTasks`(`moderation-jdbc` 가 낸다). 없으면 무엇을 얹을지 말하고 기동에 실패한다. |
| 교체 지점 | `ModerationStore`, `ModerationTasks`, `Moderation`, `ModerationVisibility`, `ModerationAdminController`, `ContentReports`, `ReportController`, `ModerationErasure` |
| 마이그레이션 | 없음 (스키마는 `moderation-jdbc`) |
| 프론트 짝 | `@skeleton/moderation` |
| 테스트 | `modules/moderation/src/test` |

[모듈 색인](README.md) · [최소 구성 가이드](../minimal-composition.md)
