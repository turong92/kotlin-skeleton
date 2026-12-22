# deploy/cloudrun — Cloud Run + Cloudflare 바닥

선언 한 장(`deploy/app.yaml`)에서 프로젝트 단위 바닥을 만든다. 서비스와 리비전은 배포 워크플로가 만든다. 사람이 할 순서는 `docs/` 의 Cloud Run 문서를 따른다.

| 만드는 것 | 이름(`N` = 선언의 `name`) |
|---|---|
| Artifact Registry(불변 태그, 최근 2개 = 서비스 중 + 직전 하나 — 실패한 후보는 워크플로가 지운다, 그래서 배포 계정은 이 저장소 `repoAdmin`) | `N` |
| 서비스 계정 · WIF(GitHub OIDC, 앱 레포 한 개만) | `N-run` · `N-deploy` |
| Secret Manager 그릇 + 무작위 값 | 선언 `secrets` · `ORIGIN_AUTH_SECRET` · `SMOKE_*` · 플랫폼 비밀 |
| Cloud Tasks 큐 · Scheduler (`cloudrun.wake` 가 있을 때만) | `N-drain` · `N-tick` |
| Worker(`worker.js`) + 경로 `<domain><api_prefix>/*` | `N-api-proxy` |
| 바깥 감시: 업타임 체크 · 경보 정책 2 · Discord 중계 Worker(`alert-relay.js`) (`cloudrun.monitoring` 이 있을 때만) | `N-alert-relay` · 경로 `<domain>/_alert-relay` |
| Pages(직접 올리기) + 도메인 + DNS | `N-web` |
| R2 + CORS | `N-files` |

선언이 틀리면 plan 이 고칠 칸 이름과 함께 거부한다(`module/variables.tf`). Cloud Run 서비스 주소는 `https://N-api-<프로젝트 번호>.asia-northeast3.run.app` 로 서비스가 생기기 전에도 정해진다.

## 실행

```
cloud prod terraform -chdir=deploy/cloudrun init
cloud prod terraform -chdir=deploy/cloudrun plan
```

- state 버킷(`<project_id>-tfstate`)은 래퍼가 `init` 에 넣는다 — 직접 `-backend-config` 를 주지 않는다.
- 래퍼가 `TF_VAR_project_id` · `TF_VAR_cloudflare_account_id` 를 넣는다. `github_repository` · `cloudflare_zone_id` 는 `terraform.tfvars`(git 밖, 예: `terraform.tfvars.example`).
- Cloudflare 토큰은 환경변수 `CLOUDFLARE_API_TOKEN`.
- 처음 한 번 사람이 하는 일: 프로젝트 · 결제 연결, `serviceusage` · `cloudresourcemanager` API 켜기, state 버킷 만들기.
- 출력의 `github_variables`(kotlin 레포) · `web_github_variables`(react 레포)를 GitHub 레포 변수로 옮긴다.

## CPU 상시 할당 (선택)

기본은 요청을 처리하는 동안에만 CPU 가 붙는다. 선언에 `cloudrun.cpu_always_allocated: true` 를 넣으면 배포 플래그에 `--no-cpu-throttling` 이 붙어 요청이 없을 때도 CPU 를 받는다. 비용이 든다 — 인스턴스가 떠 있는 시간 내내 CPU(와 메모리) 요금이 붙고 요청 중에만 내는 가격표와 다르다(가격은 GCP 문서에서 확인). 응답을 보낸 뒤에도 백그라운드 스레드가 돌아야 할 때(배경 작업 · 큐 소비 · 캐시 데우기)에만 켠다. 없거나 `false` 면 `--cpu-throttling` 을 붙인다 — 플래그를 늘 명시하는 이유: `gcloud run deploy` 는 빠진 플래그를 이전 리비전 값으로 유지해, 한 번 켠 뒤 칸을 지워도 꺼지지 않는다. 최소 인스턴스 0 과 같이 쓰면 요청이 있는 동안만 떠 있으므로 효과가 작다.

## 바깥 감시 (선택)

Cloud Run 앞단이 앱에 닿기 전에 내는 503(연결 부족 · 인스턴스 포화)은 앱 안의 `alert` 모듈이 못 본다. 선언에 `cloudrun.monitoring:` 을 넣으면 GCP Cloud Monitoring 이 밖에서 보고 Discord 로 알린다. 칸이 없으면 아무것도 만들지 않는다.

- **켜는 법**: `app.yaml` 의 `cloudrun:` 아래에 `monitoring: {}`(기본값 그대로) 또는 값을 적는다 — `uptime_period_minutes`(1·5·10·15, 기본 5) · `error_threshold`(기본 5건) · `error_window_minutes`(기본 5분). 그리고 `terraform.tfvars` 에 `discord_webhook_url`(sensitive, 값은 사람이 넣는다)을 적고 `apply`.
- **만드는 것**: 업타임 체크 1(공개 `https://<domain><api_prefix>/health` — `worker.js` 가 그 한 경로만 원점 `/health` 로 다시 써서 넘긴다, 비밀은 업타임 설정에 없다), 경보 정책 2(업타임 실패 · Cloud Run `request_count` 5xx), 알림 채널 1(webhook_basicauth, 비밀번호는 `random_password`) → 중계 Worker(`Authorization: Basic` 이 틀리면 401, Discord 에 한국어 한 줄).
- **비용 메모**: 업타임 체크 1개(5분 간격)와 알림 채널은 GCP 무료 한도 안의 크기로 보이나(정확한 한도 · 가격은 GCP 문서에서 확인), 중계 Worker 는 경보 때만 불려 Workers 무료 한도로 충분하다.
- **인스턴스를 깨운다**: 업타임 체크가 `/health`(DB 까지 확인)를 여러 지점에서 계속 불러 0대 축소와 외부 DB 오토서스펜드를 사실상 막는다. 간격이 길수록 덜 깨운다.
- **DB 연결 수**는 외부 DB(PlanetScale 등)라 GCP 지표가 없다 — 그쪽 대시보드 지표로 따로 본다.

## Cloudflare Access (옵트인, 운영 전용 앱)

기본은 꺼짐. `terraform.tfvars` 에 `access_allowed_emails`(운영자 메일)와 `access_team_domain`(`<팀>.cloudflareaccess.com`)을 주면 Access 애플리케이션이 **`domain` 호스트 전체**(화면 · API)를 잠근다 — 일반 사용자가 쓰는 앱에는 켜지 않는다.

- **선언**: `app.yaml` 의 `secrets` 와 `operator_only` 에 `<ENV_PREFIX>_ADMIN_ACCESS_AUD` · `_TEAM_DOMAIN` · `_ALLOWED_EMAILS` 를 더한다(없으면 `apply` 가 거절). 판은 terraform 이 넣는다.
- **앱**: [`admin-access-cloudflare`](../../docs/modules/admin-access-cloudflare.md) 모듈을 붙이고 세 비밀을 `skeleton.admin-access.*` 에 잇는다. Cloudflare 만 믿지 않고 앱이 `Cf-Access-Jwt-Assertion` 을 직접 검증한다. `*.run.app` 직통 요청은 헤더가 없으면 앱의 평소 인증으로 가고, 위조 헤더는 통하지 않는다.
- **주의**: 로그인 없이 호스트를 부르는 것은 Access 에 막힌다. 감시(`cloudrun.monitoring`)를 켠 경우 경보 중계 `<domain>/_alert-relay`(인증은 중계 Worker 의 Basic 토큰)와 업타임 체크가 부르는 `<domain><api_prefix>/health` 만은 그 경로용 bypass 애플리케이션을 함께 만든다. Zero Trust 팀(로그인 방법 포함)은 Cloudflare 대시보드에서 먼저 만들고, API 토큰에 Access(Apps and Policies) 편집 권한이 있어야 한다.

## 시험 (실계정 없이)

```
node --test deploy/cloudrun/worker.test.mjs deploy/cloudrun/alert-relay.test.mjs
terraform -chdir=deploy/cloudrun/module init -backend=false
terraform -chdir=deploy/cloudrun/module test
```
