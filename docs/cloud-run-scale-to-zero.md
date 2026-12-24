# Cloud Run 0대 운영 — 안 쓸 때는 인스턴스 0

단발 서비스(가끔 쓰는 이벤트 · 도구)를 Cloud Run 에 올려 **안 쓸 때 0대**로 내리는 방법이다. 비용은 요청이 있는 동안만 든다. 대가는 **콜드스타트**(0 → 1 때 첫 요청이 기다리는 시간)와 **타이머가 없다**는 것이다.
이 문서가 정본이다. 홈서버 배포(`docs/deploy.md`)와는 따로 읽는다 — 홈서버는 인스턴스가 항상 떠 있다. (실제 Cloud Run 배포 · 클라우드 계정 작업은 이 레포가 하지 않는다. 여기에는 앱이 지킬 것과 설정 예만 있다.)

## 1. JVM 으로 갈까, 네이티브로 갈까

| | JVM 그대로 | JVM 다듬기 | 네이티브 |
|---|---|---|---|
| 빌드 | 지금 `Dockerfile` | AOT + CDS 아카이브(이미지에 굽는다) | `Dockerfile.native` ([native-image](native-image.md)), 몇 분 |
| 콜드스타트 (/health 200) | 약 7.7s | 약 3.3s | **약 0.6s** |
| 첫 로그인 | 320~380ms | 237ms | **120ms** |
| 메모리 (요청 뒤) | 약 257MB (`docker stats`, 페이지 캐시 포함 — 방식이 달라 참고만) | 234MB (프로세스 RSS) | **208MB** (프로세스 RSS) |
| 켜기/끄기(환경변수) | 실행 때 가능 | **빌드 때 굳음** | **빌드 때 굳음** |
| 위험 | 없음 | 낮음 | 새 의존성마다 리플렉션 규칙 · 릴리스 전 시험 |

(**전부 같은 앱(스타터 `apps/api`)·같은 조건**: 리눅스 arm64 컨테이너, CPU 1 · 메모리 512MB 제한, DB 는 컨테이너 밖, 5회 중앙값 — 정본은 측정 보고서. 맥(M3 Pro)에서 잰 값이라 Cloud Run(amd64)과 다를 수 있다.
모듈을 모두 얹은 `tools/native-check` 네이티브(arm64)는 새 DB 마이그레이션 포함 약 0.92s · RSS 212MB(기본 흐름 전체를 돈 뒤 약 288MB)다. 맥의 amd64 에뮬레이션 값(약 3.65s)은 진짜 x86 값이 아니다. **고르는 기준**: 콜드스타트가 사용자가 기다리는 요청 경로면 네이티브,
무거운 라이브러리(JS 압축기 · ImageIO · jOOQ)가 핵심이거나 모듈이 자주 바뀌면 JVM 다듬기. 512MB 제한에서 세 방식 모두 요청 몇 개 동안은 들어맞았다 — 실제 부하의 메모리(동시성 · 힙)는 재 보지 않았으니 배포 값은 부하로 정한다.)

### 진짜 amd64 에서 잰 값 (이미지 처리 · 포인트 · 광고 조립, 2026-11-18)

WSL2(Ubuntu, x86_64 · 12코어)의 Docker 에서 `tools/native-check-extra`(스타터 줄기 + `storage-image`(ImageIO · WebP · CMYK JPEG · 앱 안 ffmpeg) + `point` + 웹 보상형 광고 + AdMob)를 같은 조건(CPU 1 · 메모리 512MB, PostgreSQL 18 은 컨테이너 밖, **5회 중앙값**)으로 잰 값이다.
흐름 시험(`scripts/native-smoke-extra.sh`, 29항목)은 넷 다 같은 것을 돌렸고 JVM 두 줄은 컨테이너에 ffmpeg 가 없어 그 한 항목(GIF → MP4)만 빠진다.

| | JVM 그대로 | JVM 다듬기¹ | CRaC (Zulu 25 · Warp) | 네이티브 |
|---|---|---|---|---|
| 기동 (/health 200, `docker run` 부터) | 12.0s | 7.6s | **0.79s** (복원) | **0.64s** |
| RSS 기동 직후 → 흐름 뒤 | 334 → 409MB | 303 → 332MB | 266 → 338MB | **260 → 282MB** |
| 배포 이미지 크기 (`FFMPEG=1`) | 재지 않았다 | 재지 않았다 | 1.96GB(체크포인트 272MB 포함) | 약 0.95GB(런타임 764MB + 실행 파일 182MB + 공유 라이브러리) |
| 이미지 만드는 시간 | 1분 미만 | 1분 미만 | 약 3분(체크포인트 포함, 캐시 따뜻) | native-image **1분 53초** · Gradle 전체 2분 19초(메모리 9GB 한도) |
| 추가 권한 | 없음 | 없음 | 없음(`--cap-drop ALL` 에서 복원) | 없음 |

¹ `-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xmx256m -XX:CICompilerCount=1`(AOT · CDS 아카이브 없이 플래그만 — 위 표의 arm64 줄과 방식이 다르다).
네이티브 빌드 메모리: 한도 9GB 에서 native-image 보고 최대 8.77GB(1분 53초), **한도 5GB 에서도 끝났다**(보고 최대 5.42GB, 4분 3초 — GC 가 늘어 느려진다). 모듈을 모두 얹은 `tools/native-check` 는 한도 9GB · 10GB 에서 모두 **메모리 부족(cgroup OOM, 종료 137)으로 끝내지 못했다** — 이 박스(15GB, 다른 작업과 공유)에서는 더 키워 보지 않았다.
CRaC 는 **체크포인트가 환경(DB 주소 · 비밀)을 굳히고 마이그레이션을 다시 돌리지 않는다**는 제약이 있다 — 자세한 것은 [native-image.md 의 CRaC 절](native-image.md#crac--zulu-warp-체크포인트-선택--실험). Cloud Run 에서의 실제 복원은 시험하지 않았다.

## 2. 0대에서는 타이머가 돌지 않는다 — "요청 구동" 모드

인스턴스가 없으면 앱 안의 폴링 스레드 · 주기 작업이 없다. 일감은 DB 에 남아 있고(`jobs` 표), **밖의 스케줄러가 주기로 앱을 깨우면** 그때 일하고 끝낸다.

```yaml
skeleton:
  job-queue:
    mode: on-request                 # 폴링 스레드를 띄우지 않는다 (기본 polling = 지금까지와 같다)
    wake:
      path: /internal/jobs/drain     # 깨우기 주소 (POST)
      secret: ${JOB_QUEUE_WAKE_SECRET}   # 공유 비밀값 — 헤더 X-Wake-Secret 과 맞춘다. 비면 주소는 닫혀 있다(404)
      time-budget: 25s               # 새 묶음을 집기를 멈추는 시간 (이미 집은 일감은 끝까지 돈다)
```

환경변수로는 `<PREFIX>_JOB_QUEUE_MODE=on-request` · `<PREFIX>_JOB_QUEUE_WAKE_SECRET=…` (배포 선언의 `secrets:` 에 이름을 적는다). **`mode` · `wake.secret` 은 실행 때 읽는다** — 깨우기 주소는 모드와 상관없이 이미지에 들어 있고(폴링 모드에서는 404), 같은 네이티브 이미지를 환경변수로 폴링 ↔ 요청 구동으로 바꿀 수 있다. (일반 `@ConditionalOnProperty` 와 달리 AOT 에 굳지 않게 만들었다 — [native-image](native-image.md#켜기끄기는-빌드-때-굳는다-aot).) 환경변수의 `ON_REQUEST` · 설정의 `on-request` 둘 다 받는다.

깨우기 한 번이 하는 일: ① 주기 작업을 깨운다 — `OnRequestTask` 빈(계정 삭제 정리 `account-purge` · 세션 정리 `auth-session-purge` · 게시판 사진 공개 영역 `board-public-attachments` 등)을 한 번씩 부른다(큐에 넣거나 한 묶음 지운다) ② 밀린 일감을 판마다 한 묶음씩(`batch-size`) 처리하고, 처리한 것이 있고 시간이 남았으면 다음 판 — 비면 끝낸다.
프로젝트 N개 모드([multi-project](multi-project.md))면 판마다 프로젝트를 모두 돈다. 응답은 `{ tasks:[{name,ok}], processed, rounds, timedOut, elapsedMillis }`. `timedOut:true` 면 한도로 멈춘 것이다(남은 일감은 다음 호출이 이어받는다).

- **인증**: 공유 비밀값 헤더(상수 시간 비교). 틀리거나 없으면 401, 서버에 비밀값이 비어 있으면 404 이고 어느 쪽도 일감에 손대지 않는다. **보호 환경(stage · prod)에서 비밀값이 없거나 약하면(24자 미만 · 서로 다른 글자 8개 미만) 기동 실패**한다.
  Cloud Run 을 `--no-allow-unauthenticated` 로 두고 Scheduler 가 서비스 계정 OIDC 로 부르게 하면 플랫폼(IAM)이 한 겹 더 막는다 — 앱 비밀값과 겹쳐 써도 된다(둘 다 맞아야 닿는다).
  OIDC 는 Google ID 토큰을 `Authorization: Bearer` 에 싣는데, **요청 구동 모드에서는 깨우기 경로의 Bearer 를 JWT 필터가 읽지 않는다**(`BearerIgnoredPaths`) — 이 경로의 인증은 `X-Wake-Secret` 하나이고 Bearer 는 무시된다(플랫폼이 이미 검증했다).
  프로젝트 N개 모드에서 프로젝트 없는 경로(서비스 주소)에 오는 다른 Bearer 는 어느 프로젝트의 키로도 검증할 수 없어 **401**(인증 실패)이다 — 500 이 아니다.
- **재시도 대기 중인 일감**(백오프)은 때가 안 되면 집지 않는다 — 다음 호출이 그때 집는다. 그래서 스케줄 간격이 곧 **일감 지연의 상한**이다.
- 핸들러는 지금처럼 **멱등**이어야 한다(깨우기가 겹쳐 불려도 `SKIP LOCKED` 가 나눠 주지만, 시간 한도로 끊긴 호출 · 인스턴스 종료 뒤 재시도가 있다).
- 새 주기 작업을 더하려면 `OnRequestTask` 빈을 등록한다 (`dev.sumin.skeleton.common.wake`). 이미 큐로 도는 작업은 필요 없다.
- **게시판 사진을 공개 영역에 둔다면**(`skeleton.storage.web.public.enabled`) 깨우는 간격이 「가린 글의 사진이 공개로 남는 시간」의 상한이다. 신고로 가린 글의 사진은 응답 뒤에 지우는데, 그때 CPU 가 없어 끊기면 다음 깨우기가 큐를 보고 지운다. 하루 한 번은 같은 깨우기 안에서 전체 대조도 돈다 — 사진이 많으면 그 한 번이 길다.

### Cloud Scheduler 설정 예

```bash
gcloud scheduler jobs create http drain-jobs \
  --location=asia-northeast3 --schedule="* * * * *" --time-zone="Asia/Seoul" \
  --uri="https://<서비스>.run.app/internal/jobs/drain" --http-method=POST \
  --headers="X-Wake-Secret=<비밀값>" \
  --attempt-deadline=60s
# 서비스를 비공개로 두면 --oidc-service-account-email=<호출자 SA> --oidc-token-audience=https://<서비스>.run.app 를 더한다
```

- **주기**: 일감 지연이 허용하는 만큼 — 1분이 흔하다(`* * * * *`). 안 쓸 때는 `*/10 * * * *` 처럼 늘려도 된다. 깨울 때마다 인스턴스가 한 번 뜨므로 간격이 짧을수록 비용 · 콜드스타트가 는다. 일감이 없으면 호출은 DB 한 번 보고 바로 끝난다.
- `--attempt-deadline` 은 `time-budget` 보다 크게(여유 2배). 실패하면 Scheduler 가 재시도한다(응답이 200 이 아니면).
- 비밀값은 Secret Manager 에서 가져와 Scheduler 헤더 · 서비스 환경변수 양쪽에 같은 값으로 넣는다. **저장소에 값을 커밋하지 않는다.**
- 이 설정을 선언 한 장에서 만들어 주는 틀은 `docs/deploy-cloudrun.md` 다 — Tasks 가 일을 넣은 직후 깨운다.

### 대기열: 오픈 전 줄 시작 시각에 미리 깨우기

대기열(`waiting-room`)은 **타이머가 없다** — 오픈 순간의 섞기도 오픈 뒤 첫 요청이 하고, 묻기는 DB 없이 계산한다. 그래서 Redis 도 주기 작업도 필요 없고 0대에서도 돈다. 다만 콜드스타트를 맞는 첫 요청이 사람이 되지 않게 시각에 맞춰 깨워 둔다:

- **오픈 전 줄 시작 시각(`prequeueStartsAt`, 기본 오픈 30분 전) 몇 분 전에 한 번 깨운다** — Scheduler 가 서비스의 가벼운 주소(헬스체크 등)를 한 번 부르면 된다(위와 같은 `gcloud scheduler jobs create http`, 한 번만 도는 시각 지정). 오픈 전 줄은 번호 없이 받아 주는 구간이라 그동안 인스턴스가 늘어나고 연결이 데워진다. 줄이 길어도 쓰기는 사람당 한 번(순번표)이다.
- **오픈 몇 분 전에 최소 인스턴스를 올리고 끝나면 0으로 되돌린다**(`gcloud run services update --min-instances=<N>`). 오픈 직후 묻기가 한꺼번에 몰리는데, 번호가 박힌 순번표는 DB 를 읽지 않지만 오픈 전 줄 사람은 첫 묻기에 한 번 번호를 읽는다(섞기는 줄 길이에 비례해 수 초 — 그동안 다른 요청은 섞기가 끝나길 기다린다). DB 연결 수는 아래 3절의 「DB 연결 풀」 행대로 인스턴스 수에 맞춘다.
- 인스턴스가 여럿이어도 섞기는 방마다 한 번이다(DB 의 조건부 갱신이 정한다). 시계는 NTP 로 맞춰져 있다고 본다 — 입장 번호는 시계와 속도 구간 표만으로 모든 인스턴스가 같게 계산한다.

### 예약 배치도: 열린 연결 수와 인스턴스

배치도 반영(`booking` 의 SSE 흐름)은 **보는 사람마다 열린 요청 하나**다(DB 연결은 쥐지 않는다). 그래서 필요한 인스턴스 ≈ 보는 사람 ÷ 동시성이다.

- **보는 사람 수는 대기실이 묶는다**: 대기실을 단 풀은 분당 입장 수 × 입장 시간만큼만 동시에 들어온다(예: 분당 30 × 10분 = 최대 300명). 동시성 80 이면 인스턴스 4 안팎에서 시작한다.
- **요청 제한 시간은 연결 30분보다 길게** 둔다(`--timeout=3600`). 서버가 연결 30분에 먼저 닫고 화면이 다시 붙어 스냅샷을 읽는다 - 제한 시간이 더 짧으면 Cloud Run 이 먼저 끊고 같은 일이 더 자주 일어난다(정확성은 그대로, 그저 다시 붙는다).
- **최대 인스턴스는 위 계산 이상으로 연다**(3절 표의 「작게」는 일반 API 기준이다). 열린 연결은 CPU 를 거의 안 쓰지만 인스턴스의 동시성 슬롯을 차지한다.
- **여러 대면 `redis-core` 를 붙인다**: 붙이지 않으면 다른 인스턴스에서 일어난 자리 변화는 그 화면이 다시 붙을 때(최대 30분)까지 안 보인다(찍는 순간 DB 가 판정하므로 이중 판매는 없다). 붙이면 인스턴스끼리 Redis pub/sub 로 잇고, Redis 가 죽어도 한 대 안의 반영은 멈추지 않는다. 0대 배포에서 Redis 연결은 인스턴스가 뜰 때 붙는다 - 못 붙으면 5초마다 다시 시도하고 앱은 뜬다.
- 최소 인스턴스 0 이면 오픈 직후 인스턴스가 한꺼번에 뜬다 - 위 「대기열」 절의 미리 깨우기 · 최소 인스턴스 올리기를 같이 쓴다.

## 3. Cloud Run 서비스 설정

| 설정 | 권장 | 이유 |
|---|---|---|
| 최소 인스턴스 | **0** | 0대가 목적. 콜드스타트가 문제면 1 로 올리는 대신 네이티브를 쓴다 |
| 최대 인스턴스 | 작게(1~3) | 이 레포는 DB 연결 풀(Hikari) · `FOR UPDATE SKIP LOCKED` 를 쓰므로 인스턴스당 연결 수 × 인스턴스 수가 DB 한도 안이어야 한다 |
| DB 연결 풀 | 인스턴스당 작게 — 예 `maximum-pool-size: 2~5` · `minimum-idle: 0` · `idle-timeout: 30s` | Hikari 기본(최대 10, 놀 때도 10개 유지)은 인스턴스가 늘거나 **새 리비전으로 바꾸는 동안 옛 리비전이 연결을 쥔 채 남아** DB 연결 한도(작은 Cloud SQL 은 25 안팎)를 금방 채운다. 연결 수 = 풀 최대 × (최대 인스턴스 + 바꾸는 동안 남는 옛 인스턴스) 로 잡는다 |
| 동시성 | 80(기본) 이하, 작으면 20~40 | 요청 스레드가 많을수록 메모리가 는다. CPU 1 이면 20~40 으로 시작 |
| CPU | 1 이상, **요청 중에만 할당**(기본) | 깨우기 중 일감이 도는 동안은 요청이 열려 있어 CPU 가 있다. 요청 없이도 CPU 가 필요하면 `cloudrun.cpu_always_allocated: true`(`--no-cpu-throttling`) — 떠 있는 시간 내내 CPU 요금이 붙으니 백그라운드 스레드가 꼭 돌아야 할 때만 |
| 기동 CPU 부스트 | **켠다** (`--cpu-boost`) | JVM 은 기동 때 CPU 를 많이 쓴다. 부스트가 콜드스타트를 줄인다(이 레포의 측정은 부스트 없는 CPU 1 이다) |
| 메모리 | 부하로 정한다 (시작점 512MB) | 위 표는 512MB 제한에서 요청 몇 개만 돌렸다 — 동시 요청 · 힙 크기에 따라 는다. 부하 상태는 재 보지 않았다 |
| 요청 제한 시간 | `time-budget` + 여유 | 깨우기 요청이 이 안에 끝나야 한다 |
| 헬스 | 시작 프로브 TCP (기본) 또는 `/health` | 앱이 DB 를 못 보면 503 — 시작 프로브 임계값은 기동 시간(JVM 약 7s, 네이티브 약 1s)보다 넉넉히. 고르는 법은 아래 「기동 확인: HTTP 냐 TCP 냐」 |

새 리비전은 트래픽 0 으로 태그를 붙여 올리고(`--no-traffic --tag candidate`), 태그 주소에 `scripts/post-deploy-check.sh https://candidate---<서비스>-<해시>.a.run.app` 를 돌려 통과하면 트래픽을 옮긴다(`/health` + 시험 계정 로그인, 쓰는 법 `docs/deploy.md` 「배포 후 자동 점검」). 후보와 옛 리비전이 같은 DB 를 같이 쓰므로 마이그레이션은 expand/contract 로 쓴다(`docs/schema-management.md` 「Rolling deploys」).

### 기동 확인: HTTP 냐 TCP 냐

`deploy/app.yaml` 의 `cloudrun.startup_probe` 로 고른다(`render.sh` 가 플래그를 낸다). 둘 다 1초 간격 · 제한 1초 · 최대 240번.

| | `http` | `tcp` (기본) |
|---|---|---|
| 통과 시점 | `health` 경로가 2xx (앱 + DB 확인) | 포트가 열리는 순간 |
| 요청이 기다리는 콜드 스타트 | health 한 번 왕복만큼 늦다 | 그만큼 빠르다 — 요청이 이미 와 있어 CPU 도 붙어 있다 |
| 배포 때 미리 뜬 인스턴스 | 확인이 도는 동안 CPU 가 붙어 마무리가 빠르다 | 통과 뒤 요청이 없으면 CPU 가 거의 없어 마무리가 10~30초 늘 수 있다 |

**Spring Boot(이 레포의 앱)**: 포트가 열리는 때는 JVM 과 네이티브가 다르다.

- **JVM**: 웹서버는 빈을 다 만든 뒤(`Tomcat started`, 준비 직전) 포트를 연다.
- **네이티브**: 포트가 `Tomcat initialized` 직후, 즉 **빈 생성 전에** 열린다.
  - 스타터 `apps/api`, Boot 4.1.1, 도커 CPU 1 에서 준비보다 0.22~0.33초 먼저 열렸다(3회).
  - 원인은 Boot 의 `bindOnInit=false` 설정이 네이티브에서 반사 정보가 없어 조용히 실패하는 것이다.
  - 일찍 열린 포트는 연결을 받아 두고, 요청은 준비될 때까지 기다렸다가 처리된다.
  - 그래서 TCP 확인이 빨리 통과해도 첫 요청은 준비 직후 바로 받는다.

그래서 **TCP 는 「준비됐다」를 보지 않는다** — 특히 네이티브에서.

- **DB 가 죽은 경우**: 스타터에서 TCP 가 막는다. 이유는 Tomcat 의 순서가 아니라 스타터가 켠 `skeleton.persistence-jdbc.startup-wait` 다. 이 기능이 Spring 컨텍스트 전에 DB 를 기다리고, 못 닿으면 포트를 열기 전에 실패한다. 이 기능을 끈 앱은 네이티브에서 포트가 먼저 열린다.
- **빈 생성 중 실패**(예: 보호 프로필인데 JWT 비밀이 개발 기본값)는 네이티브에서 포트를 잠깐 연 뒤 죽는다. 스타터는 약 40ms 라 1초 간격 확인에 거의 안 걸리지만, 빈이 많은 앱일수록 이 창이 길어져 TCP 가 고장 난 이미지를 통과시킨다.
- **고장 난 이미지는 시작 확인이 아니라 배포 때 후보 리비전 점검으로 막는다**(위 「새 리비전은 트래픽 0 으로 태그를 붙여 올리고」). 이 점검이 있으면 TCP 가 HTTP 보다 단순하고 느리지 않다.
  - 다른 앱 실측: 네이티브, 빈 약 2,400개, Cloud Run.
  - 밖에서 본 첫 응답은 TCP 2.27·2.32초, 「HTTP 2초 간격 + 준비 전 요청 붙잡기」 2.28초였다.
- 포트를 준비 뒤로 미루는 반사 힌트(`Http11NioProtocol` · `AbstractProtocol` 공개 메서드)는 넣지 않는다.
  - 넣으면 포트가 `Tomcat started` 뒤에 열리는 것은 확인했다.
  - 대신 준비 전 TCP 확인이 거절돼, 다음 확인까지 0~1초를 더 기다린다(계산, 재지 않음).
  - 이 힌트가 막는 것은 후보 점검과 겹친다.
- **설정만 바꾸는 배포**: `deploy/app.yaml` 의 환경변수를 바꾸면 배포 워크플로를 다시 돌리므로 후보 점검을 거친다.
  - 비밀은 `:latest` 로 참조한다. 그래서 Secret Manager 에 새 버전만 넣으면 리비전 없이 다음 인스턴스부터 새 값을 읽고, **점검을 거치지 않는다**.
  - 잘못된 값을 넣으면 0대에서 깨는 첫 요청이 실패한다. 비밀을 바꾼 뒤에는 `scripts/post-deploy-check.sh` 를 운영 주소에 한 번 돌린다.

포트가 열린 뒤에 도는 것(`ApplicationRunner` · `ApplicationReadyEvent` — 시드 계정 · 예약 작업 등록)과 DispatcherServlet 첫 로드는 첫 요청이나 CPU 가 줄어든 마무리로 옮겨 간다. 기본은 `tcp` — 콜드 스타트가 겹쳐 첫 요청이 느려지는 쪽을 먼저 막는다. 미리 뜬 인스턴스가 빨리 준비되는 게 더 중요하면 `http`.

**포트를 먼저 열고 나중에 준비하는 서버(Node · Next 등)**: TCP 는 준비 전에 통과한다 — 첫 요청이 준비(모듈 로드 · 첫 DB 연결)를 떠안고, DB 가 죽어도 기동이 통과한다. 이런 서버는 아래 2~3번(예열 · 가벼운 health)을 먼저 하고 HTTP 확인을 1초 간격으로 쓰는 게 낫다.

### 콜드 스타트 줄이기 — 순서

1. **기동 확인 간격을 1초로.** 5초 간격이면 앱이 준비되고도 다음 확인까지 최대 5초를 그냥 기다린다. HTTP 확인이 제한 시간을 넘기면(첫 DB 연결 · 큰 모듈 첫 로드) 한 번 실패에 간격만큼 더 늦는다.
2. **DB 연결을 기동 중에 미리 연다.** 첫 확인 · 첫 요청이 연결 비용을 내지 않게. 첫 화면이 쿼리를 나란히 돌리면 그 수만큼 미리 연다(하나만 열면 나머지는 첫 요청이 연다).
3. **health 는 가볍게.** 열린 연결로 `select 1` 만 한다. 무거운 모듈을 health 경로에서 불러오지 않는다. 예열이 끝나기 전이면 기다리지 말고 바로 503 을 돌려준다(확인이 1초 뒤 다시 온다).
4. **첫 요청이 하는 일을 줄인다.** 서로 기다릴 필요 없는 쿼리는 나란히, 요청마다 새 연결을 열지 않는지 확인.
5. **그래도 느리면** 네이티브 이미지(위 1절) · JVM 스냅샷 복원(CRaC — 실험용 `Dockerfile.crac` 만 있고 추천안은 아니다, `docs/native-image.md` 「CRaC」) · 최소 인스턴스 1 순으로 본다.

Next.js(standalone) 서버에서 효과가 있었던 것(이 스켈레톤 밖 SSR 앱의 Cloud Run 실측, 2026-12):

- `instrumentation.ts` 의 `register()` 에서 DB 풀을 만들고 `select 1` 로 연결을 미리 연다(기다리지 않고 던져 둔다).
- `experimental.preloadEntriesOnStart: false` — 기본은 기동 때 모든 라우트 묶음을 읽는다. 라우트가 많으면 요청받은 것만 읽게.
- 미들웨어(proxy)가 무거운 모듈을 정적으로 import 하지 않게 한다 — 미들웨어 묶음은 따로 로드돼 같은 모듈을 두 번 읽는다.
- 상세 페이지 · 큰 화면 조각은 필요할 때 동적 import.

DB 는 인스턴스 밖(Cloud SQL 등)이다. 깨우기가 DB 를 깨우는 비용도 같이 본다. 비밀(`JWT_SECRET` · 암호 키 · 깨우기 비밀값 · 웹훅 조각)은 Secret Manager → 환경변수.

## 4. 앱이 지킬 것

- **인스턴스가 사라져도 되게**: 상태를 메모리에 두지 않는다(캐시는 괜찮지만 유일한 사본이면 안 된다). 응답을 보낸 뒤의 백그라운드 작업은 CPU 가 없을 수 있다 — **큐에 넣고** 깨우기가 처리하게 한다.
- **종료 신호**: Cloud Run 은 SIGTERM 뒤 **10초**에 내린다. 일감 핸들러는 멱등으로 짜서 중간에 끊겨도 다음에 다시 돈다. 일꾼은 SIGTERM 에 새 묶음을 집지 않고, 이미 집은 묶음의 안 돈 잡은 도는 잡을 기다리지 않고 시도를 쓰지 않은 채 바로 돌려준다(폴링 · 요청 구동 모두, 그 대기는 최대 1초). 폴링이면 도는 잡은 `skeleton.job-queue.shutdown-grace`(기본 5초)까지 기다린 뒤 끊고(그 뒤 1초 더 기다려 돌려주기를 마치게 한다) 역시 시도를 쓰지 않고 돌려준다. 요청 구동이면 도는 잡은 깨우기 요청 안에서 돌므로 웹 서버의 정상 종료가 기다리고, 그보다 길어 강제로 내려가면 시도 1회를 쓴 채 남는다. 일꾼은 웹 서버의 정상 종료와 같은 단계(`SmartLifecycle`)에서 같이 멈추므로 두 대기는 더해지지 않고 겹치며 새 묶음은 신호 즉시 멈춘다. 돌려받는 것은 인터럽트에 반응하는 핸들러의 잡뿐이다 — 반응하지 않는 핸들러의 잡, 돌려주기 전에 프로세스가 내려간 잡은 `stale-lock-timeout`(10분) 뒤 복구된다. 스프링의 웹 서버 정리 대기(`spring.lifecycle.timeout-per-shutdown-phase`)의 프레임워크 기본은 30초라 Cloud Run 의 10초보다 길다 — 스켈레톤은 모듈 기본값을 바꾸지 않고 앱 설정(`apps/api` · `apps/sample` 의 `application.yml`)에서 `8s` 로 정한다. 요청 하나가 8초를 넘기는 앱은 이 값과 요청 길이를 함께 본다. 임대가 10분인 긴 핸들러가 정말 필요하면 하트비트(임대 연장)를 모듈에 더하지 말고 일을 나눠 여러 잡으로 넣거나 Cloud Run Job 으로 뺀다.
- **모듈 켜기/끄기는 빌드 때 굳는다**(AOT · 네이티브) — 환경별 구성이 다르면 이미지를 따로 만든다. 값(주소 · 비밀)만 환경변수로 바꾼다.
- 네이티브면 [리플렉션 규칙](native-image.md#리플렉션-규칙--새-코드를-쓸-때)(컨트롤러 밖에서 JSON 으로 바꾸는 타입은 등록 표시) · 새 의존성은 릴리스 전 `scripts/native-test.sh`.
- 로그는 stdout, 포트는 `$PORT`(Cloud Run 이 8080 을 넣는다 — `server.port` 를 정하지 않는다).

### 민감 경로 속도 제한 — 로그인 · 가입 · 비밀번호 찾기 · 메일 · 인증 코드

민감 경로의 한도는 **이미 모듈에 있고 기본으로 켜져 있다**(스켈레톤 기본은 바꾸지 않는다 — 조이는 값은 앱 yml 의 명시적 override). 값은 모두 `platform` 의 `RateLimitStore` 에서 센다:

| 막는 것 | 키 (모듈 기본) |
|---|---|
| 가입 요청 폭주 | `skeleton.account.sign-up.per-ip` (IP 당 10 / 1h) |
| 로그인 대입 | `skeleton.account.login.per-ip` (30) · `per-account` (식별자당 10) / `window` 10m — 성공도 센다 |
| 인증 코드(6자리) 추측 | `skeleton.account.verification.attempts-per-ip` (30 / 1h) · `max-attempts` (코드 하나당 5) · `guesses-per-email` (주소 하나의 총 추측 40) |
| 메일 폭탄(주소 하나에 몇 통) | `verification.per-email` · `reset.per-email` · `skeleton.auth-magic-link.per-email` (각 3 / 1h) · 재전송 `verification.per-ip` (10) |
| 비밀번호 찾기 · 로그인 링크 요청 | `skeleton.account.reset.per-ip` · `skeleton.auth-magic-link.per-ip` (각 10 / 1h) |
| 이메일 변경 · 삭제 확인 · 다시 인증 코드 | `skeleton.account.email-change.per-account` (5 / 1h) |

조이는 예(앱 `application.yml` — `apps/sample` 이 이렇게 쓴다, 시험 `SensitiveRateLimitConfigTest` 가 키가 실제로 바인딩되는지 본다):

```yaml
skeleton:
  account:
    sign-up:       { per-ip: 5 }                         # 모듈 기본 10
    login:         { per-ip: 20, per-account: 5 }        # 30 · 10
    verification:  { attempts-per-ip: 20 }               # 30
    reset:         { per-ip: 5 }                         # 10
  auth-magic-link: { per-ip: 5 }                         # 10
```

**인스턴스가 0~N대이면 이 한도는 느슨해진다.** 기본 저장소는 JVM 메모리라 인스턴스마다 따로 센다:

- 인스턴스가 N대이면 실제 한도는 대략 **N 배**다(요청이 어느 인스턴스로 가느냐에 따라 나뉜다).
- **0대로 내려가거나 새 리비전으로 바뀌면 카운터가 사라진다.** 기다렸다 콜드스타트를 일으키면 한도가 처음부터 다시 시작한다.
- 보호 환경에서 메모리 저장소로 세면 가드가 경고한다: **계정 한도(가입 · 로그인 · 재설정 · 로그인 링크)는 `AccountDeployGuard`**, 경로 필터 `skeleton.web.rate-limit` 은 `RateLimitDeployGuard`. **그 밖의 모듈 한도(문의 · 2단계 인증 · 세션 갱신 등)는 같은 문제가 있는데도 경고가 없다**.

고치는 길(위에서부터, 겹쳐도 된다):

1. **`redis-rate-limit` 을 붙이고 Redis 를 잇는다**(`implementation(project(":modules:redis-rate-limit"))` + `skeleton.redis.*` — 호스트 · `ssl.enabled` · 비밀번호는 환경변수). 모듈이 `RateLimitStore` 빈을 내므로 위 표의 **모든** 한도(가입 · 로그인 · 코드 · 메일)가 `skeleton.web.rate-limit` 을 안 켜도 인스턴스 사이에 공유된다. 오류 정책 `skeleton.redis-rate-limit.failure-policy` 기본은 `FAIL_OPEN`(Redis 가 죽으면 한도 없이 통과) — 로그인 · 가입을 닫아야 하면 `FAIL_CLOSED`(Redis 장애 = 로그인 장애가 되니 알고 고른다). Redis 키 접두사 `skeleton.redis.key-prefix` 는 환경마다 다르게.
2. **앞단 규칙**: 서비스 앞에 Cloudflare 같은 프록시가 있으면 `POST /api/v1/auth/login` · `/api/v1/account/sign-up` · `/api/v1/account/password/forgot` 에 IP 당 분당 몇 번 같은 규칙을 둔다 — 인스턴스 수와 콜드스타트에 흔들리지 않는다. 이때 클라이언트 IP 규칙(`skeleton.web.client-ip.mode`, [client-ip](client-ip.md))을 정해야 앱 쪽 한도의 키도 속이지 못한다.
3. **캡차**: `captcha-turnstile` + `skeleton.account.captcha.required=true`(가입 · 재설정 · 재전송 · 매직 링크 요청에 토큰을 요구)는 카운터에 기대지 않아 인스턴스 수와 상관없다.
4. 아무것도 못 붙이면: 한도를 **N 배가 돼도 괜찮은 값**으로 잡는다(최대 인스턴스 `--max-instances` 를 작게 유지하는 것과 같이). 메일 폭탄은 주소 하나당 한도(`per-email`)가 N 배여도 작아서 버티고, 로그인 대입은 `per-account` 가 N 배가 되므로 비밀번호 정책(`min-length` · `deny-common`)과 MFA 로 받친다.

`skeleton.web.rate-limit`(경로 패턴 필터)로 민감 경로를 한 번 더 묶는 방법도 있다 — **규칙이 하나라 `path-patterns` 의 모든 경로가 한 클라이언트(IP)의 한 카운터를 나눠 쓴다**(한도 숫자도 하나). 그래서 읽기 경로 규칙(`apps/sample` 이 배지 · 리뷰 읽기에 쓴다)과 한 목록에 섞지 않는다 — 섞으면 읽기 몇 번에 로그인이 막힌다. 읽기 규칙이 없는 앱에서만:

```yaml
skeleton:
  web:
    rate-limit:
      enabled: true
      path-patterns: [/api/v1/auth/login, /api/v1/account/sign-up, /api/v1/account/password/forgot, /api/v1/account/verification/resend, /api/v1/auth/verify-email, /api/v1/auth/magic-link/request]
      capacity: 20          # 한 IP 가 이 경로들을 통틀어 window 안에 부를 수 있는 수 — 본문을 읽기 전에 센다(429 + Retry-After)
      window: 1m
```

## 5. 콜드스타트와 로그인 — 응답을 잃어도 세션이 살아야 한다

**실제 사례(요약)**: 0대에서 뜬 첫 `/auth/refresh` 가 콜드스타트로 21초 걸렸다. 서버는 회전에 성공해 새 토큰을 냈지만 앞단 프록시(BFF)가 5초에 504 를 돌려주었고, 클라이언트는 새 토큰을 못 받은 채 **옛 토큰**을 다시 냈다.
유예(10초)가 지난 뒤라 서버는 재사용(탈취)으로 보고 세션을 닫았다 — 사용자는 이유 없이 로그아웃됐다. 서버 · 클라이언트 · 앞단 셋이 각자 합리적이었는데 합쳐서 세션이 죽었다.

짝으로 맞춘다:

| 자리 | 설정 |
|---|---|
| **앞단(프록시 · BFF · 게이트웨이) 요청 타임아웃** | 콜드스타트보다 길게 두는 것을 권장한다(JVM 약 8s~20s, 부하 · CPU 에 따라 더) — `/auth/refresh` 는 45s 이상. 필수는 아니다: 앞단이 끊어도 아래 짝(같은 토큰 재시도 ≤ grace÷2)이 세션을 지킨다. 다만 앞단이 먼저 끊으면 응답을 잃고 재시도에 의존하게 된다 |
| **서버 유예** (`auth-session`) | `reuse-grace: 60s` (관행의 상한 — Okta 최대 60초). **실제 창은 이 grace 하나다**: 회전 뒤 60초 안에 옛 토큰이 다시 오면 같은 후속 토큰을 돌려주고, 그 뒤는 탈취다. 모듈 기본은 `0s`(중립)이고 보호 환경에서 0 이면 기동 때 경고를 낸다. `apps/api` · `apps/sample` 은 60s 를 켜 둔다. 회전은 후속 토큰을 먼저 저장한 뒤 옛 토큰을 쓴 것으로 표시하므로 중간 실패는 정상 재시도가 된다 |
| **클라이언트** (`@skeleton/auth`) | refresh 전용 타임아웃 45s · 일시 오류(네트워크 · 타임아웃 · 408 · 429 · 5xx · `AUTH.*` 코드 없는 401)는 **일시 오류가 이어지는 동안 같은 토큰으로 계속** 재시도한다 — 간격 2·4·8·16·30초 뒤 30초 고정, 숨은 탭은 멈췄다가 보이면 즉시 재개 · **불변식: 재시도 간격 ≤ `reuse-grace` ÷ 2** (grace 60s ↔ 30s). 서버의 유예 시계는 서버가 깨어나 회전을 처리한 순간부터 돌므로, 기동에 몇 분이 걸려도 회전 뒤 다음 재시도는 반드시 유예 안에 들어온다 · 코드 없는 401 이 연달아 5번이면 로그아웃이므로 **앞단은 백엔드 오류 본문을 그대로 넘겨야 한다** · 새로고침 직후 일시 오류는 로그인 화면이 아니라 「연결 중…」 |
| **인증을 맡는 서비스** | 최소 인스턴스 **1** 이나 네이티브 이미지를 권장한다 — 로그인 · 갱신 경로가 콜드스타트를 겪지 않는 것이 가장 확실하다. 최소 1 이 아니라면 기동 CPU 부스트(`--cpu-boost`)를 켠다 |

유예는 안전망이지 콜드스타트를 숨기는 수단이 아니다 — 유예 안에서 도둑이 옛 토큰을 내밀어도 얻는 것은 주인이 이미 가진 후속 토큰뿐이지만, 창이 길수록 그 사이 노출이 길다(정상 클라이언트는 후속을 15분 뒤에야 쓰므로 「후속이 쓰이면 닫힌다」에 기대지 않는다). 남는 한계: 재시도가 멈추는 경우(탭이 닫힘 · 기기가 꺼짐)나 사용자가 새로고침해 새 시도가 grace 밖에서 같은 옛 토큰을 내미는 경우에는, 서버가 이미 회전했다면 REUSED 가 될 수 있다 — 그래서 재시도 간격 불변식을 지킨다.

## 6. 확인하는 법

`scripts/native-test.sh` 가 이 모양(on-request 모드 + 네이티브)을 그대로 시험한다: 폴링 없이 일감이 쌓이고, 깨우기 주소(비밀값 없음 · 틀림 → 401)를 맞는 비밀값으로 부르면 처리된다. 자세한 단계는 `scripts/native-smoke.sh` 상단.
