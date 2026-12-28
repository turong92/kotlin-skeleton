# 배포 — 홈서버 배포 계약과 배포 가드

이 레포는 앱을 **이미지 하나 + 선언 한 장**으로 내놓는다. 컨테이너 · 네트워크 · DB · Redis · Caddy 사이트 · 터널 · 백업은 홈서버 플랫폼이
선언에서 만든다 — 그래서 이 프로젝트에는 운영용 compose · Caddyfile · cloudflared 설정 · 백업 선언이 **없고 두지도 않는다**.
(`docker-compose.yml` 은 로컬 개발용이다.)

| 만드는 쪽 | 하는 일 |
|---|---|
| 이 레포 | 계약을 지키는 `Dockerfile` · `deploy/app.yaml`(선언) · 배포 가드 · 계약 증명 스크립트 (GHCR 워크플로는 보류 — §6) |
| 플랫폼(홈서버 레포 `infra/modules/app-docker`) | 선언을 읽어 컨테이너 · DB · Redis · 비밀 · Caddy · 터널을 만든다 |

GCP Cloud Run(+ Cloudflare)에 올릴 때는 `docs/deploy-cloudrun.md` 를 따른다. 첫 prod 전에 켠 기능별로 준비할 것(방침 값 · 소셜 앱 · 광고 심사 · 결제 표시 · 클라우드 계정)은 [launch-checklist](launch-checklist.md).

## 1. 배포 흐름 — 로컬 빌드, tag 를 올리는 것이 배포다

**GHCR 는 쓰지 않는다.** 홈서버 앱은 홈서버에서 로컬로 빌드하고, 선언은 `image_local: true` 로 그 이미지를 쓴다.

```
docker build -t <name>:v0.1.1 .                       # 홈서버에서 (샘플이면 --build-arg APP=sample)
deploy/app.yaml 의 tag: v0.1.1 로 올려 플랫폼에 적용      # 컨테이너가 그 로컬 이미지로 교체된다
```

태그는 불변이다 — `latest` 는 만들지도 쓰지도 않는다. 롤백은 `tag` 를 이전 값으로 되돌리는 것이다.

## 2. 선언 `deploy/app.yaml`

```yaml
name: acme              # ^[a-z][a-z0-9-]{1,19}$
image: acme             # 로컬 빌드 이름 (docker build -t acme:v0.1.0 .)
image_local: true          # 레지스트리에서 당기지 않는다
tag: v0.1.0                # 불변 태그
port: 8080
health: /health
env_prefix: ACME        # ^[A-Z][A-Z0-9_]*$ — 프로젝트의 설정 접두사의 대문자
api_prefix: /api/v1
db: postgres               # postgres | mysql | none
redis: false
secrets: [JWT_SECRET]
env: { ACME_ENV: prod, SPRING_PROFILES_ACTIVE: prod }
```

`scripts/new-project.sh` 가 찍을 때 이렇게 채운다 (rename 스크립트가 이름 · 접두사를 바꾼다):

| 칸 | 찍을 때 |
|---|---|
| `name` · `image` · `image_local` | `<config-prefix>` · `<config-prefix>` · `true` (로컬 빌드 이미지) |
| `env_prefix` | 설정 접두사의 대문자 (`my-app` → `MY_APP`) |
| `db` | `--db mysql` 이면 `mysql`, 아니면 `postgres` |
| `redis` | `redis-*` 모듈을 골랐으면 `true` |
| `health` · `api_prefix` | `/actuator/health` · `/api/v1` |
| 모듈별 비밀 설명 | 고른 모듈의 줄만 남는다 (§7) |

`name` 은 2~20자여야 한다 — 설정 접두사가 더 길면 `new-project.sh` 가 알리고, 선언의 `name` 만 줄인다.
`web` · `domain` 은 주석으로 있다 (§8).

## 3. 계약과 이 레포가 지키는 방법

| 계약 | 이 레포 | 증명 |
|---|---|---|
| 컨테이너 포트 8080, `0.0.0.0` 에서 듣는다, 호스트 포트 없음 | `server.address` 를 정하지 않는다(스프링 기본 = 모든 인터페이스). `EXPOSE 8080` 은 문서일 뿐 호스트에 열지 않는다 | `test-deploy-contract.sh`: 같은 네트워크의 다른 컨테이너가 `app:8080` 에 닿고, `netstat` 의 듣는 소켓이 모든 인터페이스 |
| 헬스체크는 **컨테이너 안에서** `wget -S -q -O /dev/null http://localhost:<port><health>` 를 돌려 2xx · 401 · 403 을 살아 있음으로 본다 (시작 유예 1분) | 런타임 이미지가 `eclipse-temurin:21-jre-alpine` — busybox `wget` 이 있다. slim · distroless 로 바꾸지 않는다 | 플랫폼의 `healthcheck_test` 와 같은 문장을 컨테이너 안에서 돌려 통과를 본다 |
| DB 는 `SPRING_DATASOURCE_URL` · `_USERNAME` · `_PASSWORD` 로 온다 (앱 접두사가 붙은 DB 변수는 없다) | 앱 yml 이 정확히 그 이름을 읽는다 (`${SPRING_DATASOURCE_URL:…}`) | 계약의 변수만 준 컨테이너가 DB 에 붙어 뜬다 |
| Redis 는 `<ENV_PREFIX>_REDIS_HOST` `_PORT` `_SSL_ENABLED` `_KEY_PREFIX` `_PASSWORD`; `redis: false` 면 `<ENV_PREFIX>_REDIS_LOCK_ENABLED=false` 하나 | 느슨한 바인딩이 `skeleton.redis.*` ← `SKELETON_REDIS_*`, rename 이 `SKELETON_` 를 프로젝트 접두사로 바꾼다 (§5) | `RedisEnvironmentVariablesTest` · `RedisLockEnvironmentVariablesTest` 가 **찍은 프로젝트의 빌드에서** 새 접두사로 돈다 |
| 로그는 stdout 만 | 파일 로깅 설정이 없다 (`logging.file.*` 없음) | `docker logs` 에 기동 로그가 있고 `docker diff` 에 새 `*.log` 가 없다 |
| 비밀은 이름만 선언하고 환경변수로 주입된다 | 비밀은 yml 에 값을 두지 않는다 — `JWT_SECRET` 별칭이 `skeleton.auth.jwt.secret` 으로 간다 | 보호 환경에서 기본 비밀로 뜨면 가드가 이름만 말하고 실패한다 (값 없음) |
| 쓰지 않는 모듈의 설정을 요구하지 않는다 | 모듈은 켜도 설정 없이 뜬다 (`docs/minimal-composition.md` §3). `Dockerfile` 은 `apps/workbench`(모든 모듈 데모) 빌드를 거부한다 | 기본 앱 기동 로그에 자격 증명 · 설정 요구가 없다 |

증명은 `scripts/test-deploy-contract.sh` (CI: `.github/workflows/deploy-contract.yml`):
앱마다 이미지를 빌드하고 일회용 `postgres:18` 과 함께 **계약의 환경변수만** 주어 띄운다. marina 가 도커를 가로채는 기계에서는 `MARINA_DIRECT=1`.

```bash
MARINA_DIRECT=1 scripts/test-deploy-contract.sh                # apps/api · apps/sample (이 프로젝트에 있는 앱)
MARINA_DIRECT=1 scripts/test-deploy-contract.sh --apps api --reuse
```

### 클라이언트 IP — 플랫폼이 넣는 환경변수

Caddy 가 `X-Forwarded-For` 를 덧붙이고 `CF-Connecting-IP` 를 넘기므로 앱의 소켓 피어는 **Caddy 컨테이너**다. 그래서 `skeleton.web.client-ip.mode` 를 정해야 IP 한도(로그인 · 가입 · 재설정 · 매직 링크)가 의미를 갖는다 — 안 정하면 stage · prod 에서 계정 가드가 기동을 막는다.

**플랫폼이 넣어 준다** (홈서버 `infra/modules/app-docker/app.tf` 의 `client_ip_env` — 그대로 옮긴다):

```
"${var.app.env_prefix}_CLIENT_IP_MODE=${local.has_domain ? "cloudflare" : "proxy"}"
"${var.app.env_prefix}_CLIENT_IP_TRUSTED_PROXIES=${local.web_trusted_proxies}"      # join(",", local.web_subnets) — 앱이 붙은 도커 네트워크의 CIDR 들, 쉼표로 이어
```

즉 이름에 **`WEB_` 이 없고**(`SKELETON_CLIENT_IP_MODE`), 값은 **소문자**(`cloudflare` · `proxy`), 신뢰 프록시는 **쉼표로 이은 CIDR 목록**이다. 대체 값은 없다 — 네트워크를 읽지 못하면 플랫폼 plan 이 실패한다.
**예약 이름이라 선언의 `env:` · `secrets:` 에 쓰면 plan 이 거부한다** — 그래서 `deploy/app.yaml` 에는 없다 (`_REDIS_SSL_ENABLED` · `_REDIS_LOCK_ENABLED` 도 같다).
프로퍼티는 `skeleton.web.client-ip.*` 라서 Spring 의 기본 환경변수 이름은 `SKELETON_WEB_CLIENT_IP_*` 이다 — 플랫폼 이름으로 닿게 하려고 `apps/api` · `apps/sample` 의 `application.yml` 이 별칭을 둔다
(`mode: ${SKELETON_CLIENT_IP_MODE:}` · `trusted-proxies: ${SKELETON_CLIENT_IP_TRUSTED_PROXIES:}`; `scripts/new-project.sh` 의 이름 바꾸기가 `SKELETON_` → `<PREFIX>_` 로 같이 바꾼다). 긴 이름(`…_WEB_CLIENT_IP_*`)도 느슨한 바인딩으로 그대로 먹는다.
증거: 앱의 `ClientIpPlatformEnvTest`(플랫폼 이름 · 값 모양으로 바인딩 + 홈서버 체크아웃이 이 레포 위에 있으면 `app.tf` 를 읽어 이름이 같은지 맞춰 본다 — 없으면 건너뜀)와 `test-deploy-contract.sh` 의 D 단계(그 두 변수를 줘서 실제 컨테이너로 `SKELETON_ENV=prod` 가 뜨는지).
규칙 자체와 플랫폼 쪽 남은 문제(도커 대역 전체 신뢰 · 터널 밖 `CF-Connecting-IP`)는 `docs/client-ip.md`.
Cloud Run 틀은 `<ENV_PREFIX>_CLIENT_IP_MODE=edge-secret` 과 `<ENV_PREFIX>_WEB_CLIENT_IP_EDGE_SECRET_SHA256`(원점 비밀의 SHA-256)을 넣는다 — 같은 예약 이름 규칙이고, 원점 비밀 헤더가 맞는 요청만 `CF-Connecting-IP` 를 믿는다(`docs/client-ip.md`, `docs/deploy-cloudrun.md` §2).

### 헬스체크 — 정직한 `/health`

플랫폼은 컨테이너 안에서 `wget` 으로 `health` 경로를 읽고 2xx · 401 · 403 을 "살아 있음" 으로 본다. 인증이 모든 경로를 막는 앱의 `/actuator/health` 는 DB 가 죽어도 401 이라 **죽은 앱도 살아 있다고 나온다**.
그래서 두 앱 모두 `management.endpoints.web.base-path: /` + `exposure.include: health, info` 로 `GET /health` 를 연다 (platform 이 `/health` · `/info` 를 공개 경로로 둔다): 인증 없이, 앱과 DataSource 가 떠 있을 때만 `200 {"status":"UP"}`, DB 가 죽으면 `503`, **세부 정보 없음**. 나머지 액추에이터는 열지 않는다 (`HealthEndpointIntegrationTest`).
이것은 **앱의 선택**이다 (모듈 기본값이 아니라 `application.yml`) — 이 방식으로 배포하지 않는 앱은 영향이 없다. `test-deploy-contract.sh` 가 정상일 때 200, DB 컨테이너를 멈추면 비 2xx 임을 확인한다. 선언의 `health: /health`.

### DB 가 아직 안 떴을 때 — 시작 순서와 `startup-wait`

실제 홈서버 배포에서 앱이 PostgreSQL 컨테이너의 **첫 초기화가 끝나기 전에** 떠서 `JdbcAggregateOperations` 빈 스택 트레이스로 죽었고, 컨테이너를 두 번 다시 시작하니 떴다. 막 만든 PostgreSQL 은 초기화하는 동안 임시 서버를 띄워 TCP 를 열지 않다가(연결 거부) 한 번 재시작한 뒤에야 받는다. 두 가지를 둔다:

- **읽을 수 있는 실패** (`persistence-jdbc` 의 `DatabaseUnavailableFailureAnalyzer`, 항상 켜짐): 시작할 때 DB 에 못 닿으면 스택 트레이스 대신 `Cannot connect to the database at db:5432 during startup: connection refused …` 와 가능한 원인(DB 가 아직 시작 중 · `SPRING_DATASOURCE_URL` 틀림 · 망)을 말한다. **host:port 만** 말하고 사용자 · 비밀번호 · 쿼리는 읽지 않는다. 방언 모듈을 안 끼운 경우(`SqlDialectFailureAnalyzer`)와는 별개다.
- **첫 연결 기다리기** (선택, 모듈 기본 **꺼짐**): `skeleton.persistence-jdbc.startup-wait.enabled=true` 면 컨텍스트가 시작하기 전에 `spring.datasource.url` 로 첫 연결이 될 때까지 `interval` 간격으로 `timeout` 동안 다시 시도한다. **`apps/api` · `apps/sample` 이 이 선택을 켠다**(`application.yml`: `timeout: 60s`, `interval: 2s`) — 앱이 DB 보다 먼저 떠도 재시작 없이 붙는다. `timeout` 안에 못 닿으면 위 메시지(+ "기다렸다")로 기동이 실패한다. 환경변수로 바꿀 때: `<P>_PERSISTENCEJDBC_STARTUPWAIT_ENABLED` · `_TIMEOUT` · `_INTERVAL`. 잘못된 비밀번호 같은 **기다려도 소용없는 실패는 바로 실패**한다. 시험은 `JdbcConnectionDetails` 로 연결을 정하므로 시험 설정(`src/test/resources/config/application.yml`)이 이 기다리기를 끈다.

`scripts/test-deploy-contract.sh` 의 **A2** 가 증명한다: 앱 컨테이너를 DB 컨테이너가 **없는 채로** 먼저 띄우고(이름이 아직 풀리지 않는다) DB 를 늦게 올려도 앱이 재시작 없이 `/health` 200 에 이르는지, 그리고 DB 가 끝내 안 나타나면 호스트 · 포트를 말하는 메시지로 실패하고 비밀번호가 새지 않는지.

### 어느 앱을 배포하나

| 앱 | 빌드 | `health` | 비고 |
|---|---|---|---|
| `apps/api` (스타터) | `docker build -t … .` | `/health` | 인증 없이 앱 + DB 가 떠 있을 때만 200 (위 "헬스체크") |
| `apps/sample` | `docker build --build-arg APP=sample -t … .` | `/health` | 같다 |
| `apps/workbench` | 거부 | — | 모든 모듈 데모: AWS SSM · S3 · Kafka 설정을 요구한다. 배포 대상이 아니다 |

(보류된 이미지 워크플로는 `APP=api` 로 빌드한다 — §6.)

## 4. 배포 환경 스위치와 배포 가드

### 스위치 `skeleton.env`

`skeleton.env` = `local` | `stage` | `prod` (환경변수 `SKELETON_ENV` — 찍은 프로젝트에서는 `<ENV_PREFIX>_ENV`, 선언의 `env:` 에서 준다).

- **정하지 않으면 중립이다.** 아무 가드도 이 스위치로는 막지 않는다. 스프링 프로필 기본값은 건드리지 않는다.
- 모르는 값(`production` 같은 오타)은 **항상 기동 실패** — 오타가 가드를 조용히 끄지 않게 한다. 메시지에 값은 싣지 않는다.
- `skeleton.deploy.require-env=true` 면 비었을 때도 기동 실패 ("스위치를 꼭 정한다" — 옵트인, 기본은 꺼짐).
- **스프링 프로필과의 관계**: 스위치는 프로필을 켜지 않고, 프로필은 스위치를 켜지 않는다. 둘이 어긋나면(`prod` 인데 프로필 `prod` 가 꺼짐, 또는 그 반대) 기동은 되고 **경고**만 한다 —
  실사용 프로젝트처럼 어긋남을 실패로 보고 싶으면 앱이 `DeployGuard` 하나를 둔다. 프로필로 보호하던 가드(auth `protected-profiles`, migration `clean-allowed-profiles`)는 **자기 프로필 목록으로 그대로** 동작하고, 스위치가 stage · prod 면 프로필과 상관없이 같은 규칙이 **더** 선다.
- **검색 색인 금지**: 스위치가 `local` · `stage` 면 서버 응답(오류 포함 — edge-secret 관문이 거절한 403 은 그 앞이라 빠진다)에 `X-Robots-Tag: noindex, nofollow`(platform `NoIndexFilter`). 비었거나 `prod` 면 달지 않는다. 밖에 연 개발 · 시험 주소가 검색에 잡히지 않게 하는 것이다 — robots.txt 의 `Disallow` 로 막지 않는다(막으면 크롤러가 헤더를 못 읽어 이미 잡힌 주소가 빠지지 않는다). 끄려면 `noIndexFilterRegistration` 이름의 빈을 둔다. 웹 쪽은 react-skeleton `packages/seo/README.md` 「규칙」.

### `DeployGuard` — 모듈이 기여하는 기동 규칙

```kotlin
class StorageDeployGuard(private val properties: StorageProperties) : DeployGuard {
    override val name = "storage"
    override fun problems(context: DeployContext): List<String> =        // 서면 안 되는 것 — 하나라도 있으면 기동 실패
        if (context.protectedEnv && properties.bucket.isBlank()) listOf("SKELETON_STORAGE_S3_BUCKET is not set") else emptyList()
    override fun warnings(context: DeployContext): List<String> = emptyList()   // 서지만 알아 둘 것 — WARN 로그
}
// AutoConfiguration 의 @Bean + @ConditionalOnMissingBean 으로 등록하면 DeployGuardRunner 가 모아 돌린다
```

- `context.protectedEnv` = 스위치가 stage · prod. 프로필로 보호하던 규칙은 `context.protectedBy(자기 프로필 목록)`. 자기 환경 판단은 가드 몫이다.
- **메시지는 환경변수 · 속성 이름만** 말하고 값은 싣지 않는다.
- `DeployGuardRunner` 는 모든 빈이 만들어진 직후(웹 서버가 열리기 전)에 돌고, 실패하면 `DeployGuardFailureAnalyzer` 가 스택 트레이스 대신 가드별로 고칠 변수를 나열한 화면을 낸다.
- **액추에이터 없이 목록 보기**: 기동 로그 INFO 한 덩어리가 환경과 가드 목록을 보인다.

  ```
  deploy guards: env=prod, 3 guard(s)
    - deploy-env: ok
    - auth: ok
    - migration-clean: ok
  ```

  스위치가 비면 `env=unset (set SKELETON_ENV=local|stage|prod to opt in …)`.

| 가드 | 모듈 | 규칙 (스위치 stage · prod 일 때 또는 기존 프로필 규칙) |
|---|---|---|
| `deploy-env` | platform | `require-env` 인데 스위치가 비면 실패. 스위치와 프로필 `prod` 가 어긋나면 경고 |
| `auth` | auth | JWT 비밀이 비었거나 · 내장 기본값이거나 · 32바이트 미만 / 내장 시드 계정 저장소 사용 / dev-login 켬 / break-glass 허용 계정 없음 → 실패. 이전 `AuthStartupValidator` 와 같은 규칙이다 (이제 문제를 모두 나열한다) |
| `migration-clean` | migration | `clean-on-validation-error` · `spring.flyway.clean-disabled=false` · `spring.liquibase.drop-first=true` 가 허용 프로필 밖에서 켜지면 실패. **DB 에 닿기 전**에 막으려고 차단은 `EnvironmentPostProcessor` 가 하고, 가드 빈은 같은 규칙을 목록에 보인다 |

한계: 러너는 모든 빈이 만들어진 **뒤**에 돈다 — Flyway 마이그레이션이 가드보다 먼저 실행될 수 있다. DB 를 지우는 설정만은 위의 이른 차단이 막는다.

## 5. 환경변수 접두사가 흐르는 길

`env_prefix` 는 프로젝트의 설정 접두사의 대문자다. 스프링 느슨한 바인딩이 `<prefix>.redis.ssl.enabled` 를 `<PREFIX>_REDIS_SSL_ENABLED` 로 받고, rename 스크립트가 코드 · yml · 문서 · 테스트의 `skeleton.` · `SKELETON_` 를 프로젝트 접두사로 바꾼다.

| 플랫폼이 넣는 변수 | 스켈레톤 | 프로젝트(`acme`) | 설정 키 |
|---|---|---|---|
| `<ENV_PREFIX>_REDIS_HOST` | `SKELETON_REDIS_HOST` | `ACME_REDIS_HOST` | `redis.host` |
| `<ENV_PREFIX>_REDIS_PORT` | `SKELETON_REDIS_PORT` | `ACME_REDIS_PORT` | `redis.port` |
| `<ENV_PREFIX>_REDIS_SSL_ENABLED` | `SKELETON_REDIS_SSL_ENABLED` | `ACME_REDIS_SSL_ENABLED` | `redis.ssl.enabled` |
| `<ENV_PREFIX>_REDIS_KEY_PREFIX` | `SKELETON_REDIS_KEY_PREFIX` | `ACME_REDIS_KEY_PREFIX` | `redis.key-prefix` |
| `<ENV_PREFIX>_REDIS_PASSWORD` | `SKELETON_REDIS_PASSWORD` | `ACME_REDIS_PASSWORD` | `redis.password` |
| `<ENV_PREFIX>_REDIS_LOCK_ENABLED` (`redis: false`) | `SKELETON_REDIS_LOCK_ENABLED` | `ACME_REDIS_LOCK_ENABLED` | `redis-lock.enabled` |
| (선언의 `env:`) | `SKELETON_ENV` | `ACME_ENV` | `env` |

- **prod 프로필이 SSL 을 조용히 강제하지 않는다.** `apps/workbench` 의 `application-prod.yml` 은 `redis.ssl.enabled: true`(관리형 Redis 전제)지만 **환경변수가 프로필 yml 을 이긴다** — 사설 네트워크의 평문 Redis 는 `<ENV_PREFIX>_REDIS_SSL_ENABLED=false` 로 켠다 (`ProdRedisSslEnvironmentTest` 가 진짜 yml 과 진짜 환경변수 모양으로 증명). `apps/api` · `apps/sample` 에는 prod yml 이 없어 기본 `false` 다.
- 접두사가 틀리면(`env_prefix` 가 프로젝트의 설정 접두사와 다르면) 변수는 아무 데도 닿지 않고 조용히 무시된다 — 그래서 `env_prefix` 는 `new-project.sh` 가 채운다.
- 환경변수 이름 규칙: 점은 밑줄, 대시는 밑줄 또는 삭제(`skeleton.redis-lock.enabled` ← `SKELETON_REDIS_LOCK_ENABLED` 도 `SKELETON_REDISLOCK_ENABLED` 도 받는다).

## 6. GHCR 이미지 워크플로 `.github/workflows/image.yml` — 보류 (on hold)

홈서버는 GHCR 를 쓰지 않는다 (§1). 이 워크플로는 나중에 레지스트리를 쓰게 될 때를 위해 남겨 두며 **수동 실행(`workflow_dispatch`, 입력 `tag`)으로만** 돈다 — 태그 푸시 · 브랜치 푸시 · PR 은 아무것도 올리지 않는다.

- 올라가는 태그는 입력한 `v<버전>` 과 `sha-<커밋 12자>` 두 개, **`latest` 는 없다**. 태그 모양(`vMAJOR.MINOR.PATCH[-suffix]`)을 검사하고, **이미 있는 태그는 덮어쓰지 않고 실패한다** (불변).
- 이미지 이름은 `ghcr.io/<소유자(소문자)>/<선언의 name>`.
- **스켈레톤 레포 자체에서는 돌지 않는다**: 잡 조건 `github.event.repository.is_template != true`.
- 권한은 `packages: write` 뿐이다 (`GITHUB_TOKEN`). 패키지를 홈서버가 당기려면 패키지를 공개로 두거나 플랫폼에 읽기 토큰을 둔다 (플랫폼 몫).

## 7. 모듈별 비밀과 빠졌을 때의 동작

### 이 앱이 요구하는 비밀 이름 목록 — `secrets:` 에 반드시

**선언의 `secrets:` 에 이름이 있어야 컨테이너에 주입된다.** 스타터(+ 고른 모듈)의 목록은 `deploy/app.yaml` 의 `secrets:` 에 이미 들어 있다 (`new-project.sh` 가 고르지 않은 모듈의 줄을 지운다). 이름이 빠지면 앱이 못 뜬다 —
예: `JWT_SECRET` 이 빠지면 서명기가 `IllegalArgumentException: Empty key` 로 죽던 것을 이제 가드가 **`skeleton.auth.jwt.secret is blank … (env JWT_SECRET) … list JWT_SECRET under secrets:`** 로 말한다 (보호 환경이 아니어도).

비밀은 두 종류다 (`<P>` = `env_prefix`):

| 종류 | 어떻게 | 예 |
|---|---|---|
| **무작위로 충분** | `secrets:` 에 이름만 — 플랫폼이 48자 무작위 값을 만든다 | `JWT_SECRET` · `<P>_ACCOUNT_BLOCKS_SECRET` |
| **운영자가 정한다** | `secrets:` 에 이름을 **적고**, 값은 홈서버의 `data/secrets/<name>.local.env` (0600, git 밖, 백업됨)에 `NAME=값` 으로 적는다 | 결제 키 · SMTP 비밀번호 · OAuth client secret · S3/R2 키 · 알림 웹훅 URL |

`.local.env` 에 있는 이름은 그 값이 쓰이고 나머지는 무작위로 만들어진다. **`.local.env` 에 적었는데 `secrets:` 에 없는 이름은 plan 이 거부한다.** 반대로 `secrets:` 에 적은 운영자 비밀을 `.local.env` 에 안 적으면 **무작위 쓰레기 값**이 들어가 첫 사용에서 실패한다 — 쓰지 않을 줄은 지운다.
비밀이 아닌 설정(`_ENABLED=true` · `_CLIENT_ID` · `SPRING_MAIL_HOST` · 링크 주소)은 `env:` 에 적는다. 같은 이름을 `env:` 와 `secrets:` 에 동시에 쓸 수 없다.

> 소셜 제공자 환경변수 규칙은 하나다: Map 값 설정(`auth-social`, `auth-social-oidc`)은 `<P>_AUTH_SOCIAL_[OIDC_]PROVIDERS_<코드>_<키>`(코드는 한 단어, `ProviderEnvironmentAliases` 가 점 표기로 옮긴다), 제공자 하나짜리 `auth-social-x` 는 `<P>_AUTH_SOCIAL_X_<키>` 가 그대로 묶인다. 진짜 환경변수 모양으로 `SocialEnvironmentOnlyBootTest`(`apps/sample`)가 google · line · x 를 증명한다.

| 모듈 | 환경변수 | 빠지면 |
|---|---|---|
| auth | `JWT_SECRET` (별칭) 또는 `<P>_AUTH_JWT_SECRET` — **선언의 `secrets:` (무작위로 충분)** | 보호 환경(`<P>_ENV=stage\|prod` · 프로필 `prod\|staging`)에서 **기동 실패**: 비었음 / 내장 기본값 / 32바이트 미만 |
| auth | `<P>_AUTH_BREAK_GLASS_SECRET` (**운영자** — `secrets:` + `.local.env`) · `_ALLOWED_ACCOUNT_IDS` (env:) (break-glass 를 켰을 때만) | 비밀이 비면 기동 실패 · 허용 계정이 비면 보호 환경에서 기동 실패 |
| workspace | `<P>_WORKSPACE_MAIL_LINK_BASE_URL` (초대 메일 링크가 여는 프론트 주소 — 비밀 아님, 선언의 `env:` 에 적어도 된다. **초대를 켠 앱만**) | 보호 환경에서 **기동 실패** (`DeployGuard` `workspace`): 주소가 비었음 · 메일 발송 길 없음(`notification-mail`) · 링크 로그 켬 |
| account | `<P>_ACCOUNT_MAIL_LINK_BASE_URL` (메일 링크가 여는 프론트 주소 — 비밀 아님, 선언의 `env:` 에 적어도 된다) · 선택 `<P>_ACCOUNT_BOOTSTRAP_ADMIN_EMAIL` · `<P>_ACCOUNT_BLOCKS_SECRET` (재가입 차단 해시와 탈퇴한 로그인 아이디 해시의 키 — **선언의 `secrets:` (무작위로 충분)**, 관리자 API 를 켠 앱은 권장 · **로그인 아이디를 켠 앱은 필수**) | 보호 환경에서 **기동 실패** (`DeployGuard` `account`): 주소가 비었음 · 메모리 계정 저장소(`account-jdbc` 를 얹는다) · 메일 발송 길 없음(`notification-mail`) · 시드 계정 · 링크 로그 켬. 첫 관리자 이메일은 확인된 로그인 때 ADMIN 을 준다. **로그인 아이디를 켠 앱**(`skeleton.account.login-id.enabled`)은 `<P>_ACCOUNT_BLOCKS_SECRET` 이 비면 **기동 실패**(`skeleton.account.login-id.enabled=true but skeleton.account.blocks.secret is empty …`) — 탈퇴한 아이디의 재사용 금지 해시가 JWT 비밀에서 파생되면 JWT 비밀을 돌릴 때 조용히 풀린다. `<P>_ACCOUNT_BLOCKS_SECRET` 이 비면(관리자 API 만 켠 앱) **경고**만 — 키가 JWT 비밀에서 파생되므로 **`JWT_SECRET` 을 돌리면 재가입 차단이 조용히 풀린다**. 차단 키를 따로 두면 JWT 비밀을 돌려도 차단이 유지되고, 이 키를 바꾸면 기존 차단이 맞지 않게 된다 |
| auth-session | (없음 — 설정만) | 보호 환경에서 메모리 세션 저장소(`auth-session-jdbc` 를 얹는다) · 쿠키 전달인데 `cookie.secure=false` 면 기동 실패 |
| auth-social-google / -kakao / -naver | `<P>_AUTH_SOCIAL_PROVIDERS_<X>_ENABLED=true` · `_CLIENT_ID` (env:) · `_CLIENT_SECRET` (**운영자**) | 켰는데 비면 기동 실패 (`client id/secret must not be blank`) |
| auth-social-oidc | `<P>_AUTH_SOCIAL_OIDC_PROVIDERS_<코드>_CLIENT_ID` (env:) · `_CLIENT_SECRET` (**운영자**) · `_REDIRECT_URI` (env:) — 예: `…_PROVIDERS_LINE_CLIENT_ID` | id 가 비면 그 제공자는 없다(아무 일도 없다). id 만 있고 secret 이 비면 기동 실패 (`client-secret must not be blank`) |
| auth-social-x | `<P>_AUTH_SOCIAL_X_CLIENT_ID` (env:) · `_CLIENT_SECRET` (**운영자**) · `_REDIRECT_URI` (env:) | id 가 비면 제공자가 없다. id 만 있으면 기동 실패 (`client-secret must not be blank`) |
| auth-social-apple | `<P>_AUTH_SOCIAL_APPLE_CLIENT_ID` (env:, 번들 id) · `_TEAM_ID` · `_KEY_ID` (env:) · `_PRIVATE_KEY` (**운영자**, `.p8` 파일 내용 전체 — 줄바꿈이 `\n` 두 글자로 와도 된다) | id 가 비면 제공자가 없다. id 만 있고 team-id · key-id · private-key 가 비거나 키가 PKCS#8 PEM 타원곡선 키가 아니면 기동 실패 (메시지에 키 값은 없다) |
| admin-access-cloudflare | `<P>_ADMIN_ACCESS_TEAM_DOMAIN` · `<P>_ADMIN_ACCESS_AUD` · `<P>_ADMIN_ACCESS_ALLOWED_EMAILS` (**운영자** — Cloudflare Access 애플리케이션의 값. `deploy/cloudrun` 의 옵트인 블록을 켜면 terraform 이 넣는다) | 팀 도메인 · AUD 가 둘 다 비면 꺼짐, 하나만 있으면 기동 실패. 메일 목록이 비면 아무도 못 들어온다 |
| admin-service-caller | `<P>_ADMIN_SERVICE_TOKEN` (**운영자**가 아니라 **무작위로 충분** — `secrets:` 에 이름만, 만들어진 값을 어드민 쪽 설정에 같은 값으로 복사) · `<P>_ADMIN_SERVICE_ACCOUNT_ID` (env:, 비밀 아님) · 선택 `_PERMISSIONS` | 둘 중 하나라도 비면 기능이 꺼진다(기동은 된다) — 서비스 헤더는 아무것도 열지 않는다 |
| admin-service-relay | `APP_API_SERVICE_TOKEN` (받는 앱의 `<P>_ADMIN_SERVICE_TOKEN` 과 같은 값 — 운영자가 복사) · `APP_API_BASE_URL` (env:, 비밀 아님) | 둘 중 하나라도 비면 꺼진다(기동은 된다) — 중계 경로는 404 |
| ai-gemini | `<P>_AI_GEMINI_API_KEY` (**운영자**) · `_MODEL` (env:, 비밀 아님) | 키가 비면 AI 답이 늘 `DISABLED` 다 — 서버는 뜬다. 키만 있고 모델이 비면 **기동 실패** |
| ai-anthropic | `<P>_AI_ANTHROPIC_API_KEY` (**운영자**) · `_MODEL` (env:, 비밀 아님) | 키가 비면 AI 답이 늘 `DISABLED` 다 — 서버는 뜬다. 키만 있고 모델이 비면 **기동 실패** |
| captcha-turnstile | `<P>_CAPTCHA_TURNSTILE_ENABLED=true` (env:) · `_SECRET_KEY` (**운영자**) | 검증기 빈이 없다 — 기동은 되고, 주입받는 곳이 있으면 그 빈 이름으로 실패 |
| payment | `<P>_PAYMENT_WEBHOOK_PATH_TOKEN` (**운영자** — `secrets:` + `.local.env`. 결제사 개발자센터에 등록하는 웹훅 주소에 그대로 들어가므로 운영자가 정한 값을 그대로 등록한다. **24자 이상**, 영문 · 숫자 · `-` `.` `_` `~` 만, 서로 다른 글자 8개 이상) · 선택 `<P>_PAYMENT_ADMIN_ENABLED=true` (env:, 운영자 경로를 연다 — 기본 꺼짐) | 서명 없는 결제사(토스의 결제 이벤트)의 웹훅 경로가 늘 404 이다 — 결제사가 보낸 신호를 못 받는다. 보호 환경(`<P>_ENV=stage\|prod`)에서는 비었거나 약하면(24자 미만 등) **기동 실패**(웹 경로가 없는 워커 전용 인스턴스도 같다). 운영자 경로를 켜지 않으면 `/api/v1/admin/payments` 는 404 |
| payment-paddle | `<P>_PAYMENT_PADDLE_ENABLED=true` (env:) · `_API_KEY` · `_WEBHOOK_SECRET` (**운영자**) · `_CLIENT_TOKEN` · `_ENVIRONMENT` (**비밀 아님**) | 세 비밀 중 하나라도 비면 이 제공자 빈만 없다 — 서버는 뜬다 (다른 결제사는 그대로). 웹훅 주소 `/api/v1/payments/webhooks/paddle` 는 서명으로 지키므로 주소에 비밀 조각이 없다. 견본 앱의 Paddle 가격 id(`pri_…`)는 카탈로그 USD 가격 줄의 링크(운영 화면)가 먼저이고, 없으면 환경변수 `PADDLE_PRICE_BASIC` · `_STANDARD` · `_PRO`(월 `*-usd` 가격)와 `PADDLE_PRICE_BASIC_YEARLY` · `_STANDARD_YEARLY` · `_PRO_YEARLY`(연 `*-yearly-usd` 가격) · `PADDLE_PRICE_CHEER_1000` · `_3000` · `_5000`(응원하기)이 가격 코드에 대응한다 - 링크가 없는 가격을 Paddle 로 사면 `503` |
| payment-portone | `<P>_PAYMENT_PORTONE_ENABLED=true` (env:) · `_API_SECRET` · `_WEBHOOK_SECRET` (**운영자**) · `_STORE_ID` · `_CHANNEL_KEY` (**비밀 아님**) | 두 비밀 중 하나라도 비면 이 제공자 빈만 없다 — 서버는 뜬다 (다른 결제사는 그대로). 켰는데 `skeleton.payment.captures-at-window-providers` 에 `portone` 이 없거나 웹훅이 꺼져 있으면 기동 실패(창 마감형). 웹훅 주소 `/api/v1/payments/webhooks/portone` 는 서명으로 지킨다 |
| payment-portone-v1 | `<P>_PAYMENT_PORTONE_V1_ENABLED=true` (env:) · `_IMP_KEY` · `_IMP_SECRET` (**운영자**) · `_IMP_CODE` · `_CHANNEL_KEY` (**비밀 아님**) · `<P>_PAYMENT_WEBHOOK_PATH_TOKEN` (**운영자**, 위 payment 행) | 두 비밀 중 하나라도 비면 이 제공자 빈만 없다 — 서버는 뜬다 (다른 결제사는 그대로). 켰는데 `skeleton.payment.captures-at-window-providers` 에 `portone-v1` 이 없거나 웹훅이 꺼져 있거나 `skeleton.payment.webhook.path-token` 이 비면 기동 실패(창 마감형). 웹훅에 서명이 없어 주소 `/api/v1/payments/webhooks/portone-v1/{path-token}` 의 비밀 조각이 지킨다 |
| payment-danal | `<P>_PAYMENT_DANAL_ENABLED=true` (env:) · `_SECRET_KEY` (**운영자**, `SK_…`) · `_CLIENT_KEY` (`CL_…`) · `_MERCHANT_ID` (CPID) · `_TEST_MODE` (**비밀 아님**) | 비밀 키나 가맹점 id 가 비면 이 제공자 빈만 없다 — 서버는 뜬다 (다른 결제사는 그대로). 켰는데 비밀 키가 `SK_` 로 시작하지 않거나(클라이언트 키 `CL_` 를 넣은 경우 등) 클라이언트 키 칸에 `SK_` 키가 있으면 기동 실패, `test-mode=false` 인데 `SK_TEST_` 키면 경고. 웹훅 · 조회가 없다 — 환불은 모두 운영자 확인으로 닫는다 |
| payment-appstore | `<P>_PAYMENT_APPSTORE_ENABLED=true` (env:) · `_PRIVATE_KEY` (**운영자**, App Store Connect 인앱 구매 키 .p8 의 PKCS#8 PEM 본문) · `_ISSUER_ID` · `_KEY_ID` · `_BUNDLE_ID` · `_APP_APPLE_ID` (**비밀 아님**) | 다섯 값 중 하나라도 비면 이 결제사 빈만 없다 — 서버는 뜬다(`GET /iap/config` 의 `store` 가 `null`). **보호 환경(stage · prod)에서 켰는데 비면 기동 실패.** 알림 주소 `/api/v1/payments/webhooks/appstore` 는 애플의 서명으로 지키므로 주소에 비밀 조각이 없다. 앱 쪽 `payment-iap` 은 `<P>_PAYMENT_IAP_ENABLED=true` (env:) · `_WEB_CHECKOUT_URL` (웹 결제 화면 주소, 웹이 드는 채널을 켰을 때만) 이고 비밀이 없다. 키 만들기 · 알림 주소 등록은 [real-provider-setup.md](real-provider-setup.md) |
| payment-googleplay | `<P>_PAYMENT_GOOGLEPLAY_ENABLED=true` (env:) · `_SERVICE_ACCOUNT` (**운영자**, 서비스 계정 키 JSON 의 base64) · `_PACKAGE_NAME` · `_PUBSUB_AUDIENCE` · `_PUBSUB_SERVICE_ACCOUNT_EMAIL` (**비밀 아님**) | 네 값 중 하나라도 비거나 서비스 계정을 읽을 수 없으면 이 결제사 빈만 없다 — 서버는 뜬다. **보호 환경(stage · prod)에서 켰는데 비면, 또는 `token-url` · `certs-url` 이 구글 주소가 아니면 기동 실패.** 알림 주소 `/api/v1/payments/webhooks/googleplay` 는 Pub/Sub push 의 OIDC 토큰(`aud` · 서비스 계정 이메일 · 만료)으로 지킨다. Play Console 권한 · Pub/Sub push 구독은 [real-provider-setup.md](real-provider-setup.md) |
| dashboard-cloudflare | `<P>_DASHBOARD_CLOUDFLARE_API_TOKEN` (**운영자**) · `_ACCOUNT_ID` · `_SITE_TAG` (**비밀 아님**) | 셋 중 하나라도 비면 Cloudflare 카드만 「연결하면 보입니다」다 — 서버는 뜬다. 프로젝트 모드는 프로젝트마다 자기 `config` 에 셋을 적는다 (공통 값을 물려받지 않는다) |
| dashboard-ga | `<P>_DASHBOARD_GA_CREDENTIALS` (**운영자**, 서비스 계정 키 JSON 의 base64) · `_PROPERTY_ID` (**비밀 아님**) | 둘 중 하나라도 비면 GA 카드만 「연결하면 보입니다」다 — 서버는 뜬다. 프로젝트 모드는 프로젝트마다 자기 `config` 에 둘을 적는다 (공통 값을 물려받지 않는다) |
| waiting-room | `<P>_WAITING_ROOM_TOKEN_KEY` (순번표 · 입장권 서명 키 — **선언의 `secrets:` (무작위로 충분)**, 24자 이상 · 서로 다른 글자 8개 이상) · 선택 `<P>_WAITING_ROOM_TOKEN_PREVIOUS_KEY` (키를 돌릴 때만: 옛 키, 검증에만 쓴다) | 보호 환경(`<P>_ENV=stage\|prod` · 프로필 `prod\|staging`)에서 비었거나 약하면 **기동 실패**(`DeployGuard` `waiting-room`), 그 밖은 경고. 비어 있으면 인스턴스마다 다른 무작위 키로 서명해 여러 대에서 순번표 · 입장권이 서로 통하지 않는다 |
| payment-kakaopay | `<P>_PAYMENT_KAKAOPAY_ENABLED=true` (env:) · `_SECRET_KEY` (**운영자**, 개발자센터 앱의 Secret key — 테스트는 Secret key(dev)) · 선택 `_CID_SECRET` (**운영자**, 가맹점 코드 인증키) · `_CID` (가맹점 코드 — 테스트는 `TC0ONETIME`) · `_RETURN_URL` (구매자를 돌려보낼 우리 화면의 주소, 예 `https://app.example.com/payments/return`) (**비밀 아님** — 선언의 `env:`) | 제공자 빈이 없다 — 결제 라우팅이 그 제공자를 못 찾는다. **시크릿 키나 가맹점 코드가 비면 보호 환경(`stage\|prod`)에서 기동 실패**, 그 밖의 환경은 경고. 가맹점 코드가 테스트 코드(`TC0ONETIME` …)인데 보호 환경이면 기동 실패(`_ALLOW_TEST_KEYS_IN_PROTECTED_ENV=true` 로 일부러 허락), 실결제 코드인데 로컬 계열이면 기동 실패. 결제 장부가 있는데 돌아올 주소가 http(s) 절대 주소가 아니면 보호 환경에서 기동 실패(그 밖은 경고 — `GET /config` 가 `available:false`) |
| payment-naverpay | `<P>_PAYMENT_NAVERPAY_ENABLED=true` (env:) · `_CLIENT_SECRET` (**운영자**, 가맹 심사 뒤 받는 클라이언트 시크릿) · `_CLIENT_ID` · `_CHAIN_ID` (가맹점 · 그룹 식별키 - 서버가 헤더로 싣는다, **비밀 아님**) · `_MODE=development\|production` · `_RETURN_URL` (구매자를 돌려보낼 우리 화면의 주소, 예 `https://app.example.com/payments/return`) (**비밀 아님** — 선언의 `env:`) | 제공자 빈이 없다 — 결제 라우팅이 그 제공자를 못 찾는다. **클라이언트 시크릿 · 아이디 · 체인 아이디가 비면 보호 환경(`stage\|prod`)에서 기동 실패**, 그 밖의 환경은 경고. 모드가 development 인데 보호 환경이면 기동 실패(`_ALLOW_DEVELOPMENT_MODE_IN_PROTECTED_ENV=true` 로 일부러 허락), production 인데 로컬 계열이면 기동 실패. 결제 장부가 있는데 돌아올 주소가 http(s) 절대 주소가 아니면 보호 환경에서 기동 실패(그 밖은 경고 — `GET /config` 가 `available:false`) |
| payment-toss / -stripe | `<P>_PAYMENT_<X>_ENABLED=true` (env:) · `_SECRET_KEY` (**운영자**) · 토스는 `<P>_PAYMENT_TOSS_CLIENT_KEY` (**비밀 아님** — 선언의 `env:`, 시크릿 키와 같은 묶음의 `ck` 키) | 제공자 빈이 없다 — 결제 라우팅이 그 제공자를 못 찾는다. **토스는 시크릿 키가 비면 보호 환경(`stage\|prod`)에서 기동 실패**, 그 밖의 환경은 경고. 결제 장부가 있는데 클라이언트 키가 비면 보호 환경에서 기동 실패(그 밖은 경고 — `GET /config` 가 `available:false`). 두 키의 모드(`test_` ↔ `live_`)가 다르면 어느 환경이든 기동 실패 |
| storage (CDN 캐시 비우기) | `<P>_STORAGE_WEB_PUBLIC_PURGE_CLOUDFLARE_API_TOKEN` — **선언의 `secrets:` + 운영자가 정한다(`.local.env`)**: Cloudflare API 토큰(Zone → Cache Purge 권한만 - [real-provider-setup.md](real-provider-setup.md)) + 환경변수 `…_ZONE_ID`(비밀 아님) · `…_ENABLED=true`. `skeleton.storage.web.public.purge.cloudflare.enabled=true` 일 때만 필요 | 켠 채 비어 있으면 **기동 실패**. 기본(꺼짐)에서는 읽지 않는다. `public.base-url` 이 상대 경로(`/files`)면 `…_PUBLIC_ORIGIN`(절대 주소의 앞부분)도 필요하다 |
| storage (게시판 사진 공개 영역) | `<P>_STORAGE_WEB_PUBLIC_SECRET` — **선언의 `secrets:` (무작위로 충분)** + 환경변수 `<P>_STORAGE_WEB_PUBLIC_BASE_URL`(비밀 아님: 공개 영역 앞의 CDN 주소), `skeleton.storage.web.public.enabled=true`(`apps/sample` 이 켠다)일 때만 필요 | 켠 채 비밀이 비었거나 32자보다 짧거나 `base-url` 이 비면 **기동 실패**. 기본(꺼짐)에서는 읽지 않는다. 비밀을 바꾸면 공개 영역 사진의 주소가 달라진다(복사본은 조정자가 새 키로 다시 만들고 옛 키는 남는다) - **공개 접두사(`public/`)만 익명 읽기로 여는 버킷 정책 · CDN 원본 경로가 필요하다** |
| storage (비회원 업로드) | `<P>_STORAGE_WEB_GUEST_SECRET` — **선언의 `secrets:` (무작위로 충분)**, `skeleton.storage.web.guest.enabled=true`(`apps/sample` 이 켠다)일 때만 필요 | 켠 채로 비었거나 32자보다 짧으면 **기동 실패**(`guest.secret must be at least 32 characters`). 기본(꺼짐)에서는 읽지 않는다. 바꾸면 발급했지만 아직 글 · 댓글에 안 붙은 비회원 키가 맞지 않게 된다(붙은 키는 DB 에 있고 그대로 보인다) |
| storage | `<P>_STORAGE_WEB_KEY_SECRET` — **선언의 `secrets:` (무작위로 충분)**, `skeleton.storage.web.key-owner=OPAQUE`(작성자 프로필 앱의 첨부 키 — `apps/sample` 이 이 선택을 켠다)일 때만 필요 | `OPAQUE` 인데 비었거나 32자보다 짧으면 **기동 실패**(`key-secret must be at least 32 characters`). 기본(`ACCOUNT_ID`)에서는 읽지 않는다. 바꾸면 이미 발급한 `OPAQUE` 키가 소유 확인에서 떨어진다(옛 `ACCOUNT_ID` 꼴 키는 그대로) — **서버를 옮길 때 이 값을 반드시 들고 간다** |
| storage-s3 | `<P>_STORAGE_S3_BUCKET` · `_ENDPOINT_OVERRIDE` (env:) · `_CREDENTIALS_ACCESS_KEY_ID` · `_CREDENTIALS_SECRET_ACCESS_KEY` (**운영자**) | 버킷이 비면 저장소 빈이 없다. 키가 비면 AWS 기본 자격 증명 체인으로 가 **첫 사용에서** 실패(기동은 된다) |
| video | `<P>_VIDEO_PLAYBACK_SECRET` — **선언의 `secrets:` (무작위로 충분)**, `skeleton.video.enabled=true` 일 때만 필요 | 켠 채 비었거나 32자보다 짧으면 **기동 실패**(`skeleton.video.playback.secret must be at least 32 characters`). 기본(꺼짐)에서는 읽지 않는다. 비공개 영상 재생 출입증(`v1.<영상 id>.<만료>.<mac>`)의 HMAC 키라 **바꾸면 이미 발급한 출입증이 모두 끊긴다**(화면이 허가를 다시 받는다). 비공개 영상은 CDN 캐시를 거치지 않고 저장소에서 서명 주소로 바로 받는다 - 공개 영상은 `skeleton.storage.web.public.*`(공개 영역 · CDN)가 필요하다 |
| video-cloudrun | `<P>_VIDEO_CLOUDRUN_CREDENTIALS_JSON` (**운영자** - 그 Cloud Run 작업 하나만 실행하는 서비스 계정 키 JSON 원문, 선언의 `secrets:`) · `_ENABLED=true` · `_PROJECT` · `_REGION` · `_JOB` (env:) | 켠 채 키가 비었거나 못 읽으면 **기동 실패**(속성 이름만 말한다). 꺼진 채(기본)면 읽지 않는다. 띄우는 순서(프로젝트 · 결제 · 예산 알림 · 작업 정의 · 서비스 계정)는 [video-cloudrun](modules/video-cloudrun.md) |
| storage-image-imgproxy | `<P>_STORAGE_IMAGE_IMGPROXY_KEY` · `_SALT` (**운영자** — `secrets:` + `.local.env`, imgproxy 컨테이너의 `IMGPROXY_KEY` · `IMGPROXY_SALT` 와 같은 16진수 값) · `<P>_STORAGE_IMAGE_IMGPROXY_URL` (env:) · `_SOURCE=S3` · `_S3_BUCKET` (env:, 선택) · `_ENABLED=true` (env:) — `skeleton.storage.image.imgproxy.enabled=true` 일 때만 필요 | 켠 채 주소 · key · salt 중 하나라도 비면 **기동 실패**(서명 없는 imgproxy 는 쓰지 않는다). 기본(꺼짐)에서는 읽지 않는다. 컨테이너와 값이 다르면 변환이 `FAILED` 로 끝난다 — 아래 [이미지 변환 컨테이너 imgproxy](#이미지-변환-컨테이너-imgproxy--선택-storage-image-imgproxy) |
| storage-image (기본 엔진 imageio) | 없음 — 비밀 · 환경변수 없이 `skeleton.storage.image.enabled=true` 만 | 엔진이 JVM 의 **headless AWT**(ImageIO)를 쓴다: 컨테이너에 `-Djava.awt.headless=true`(스프링 부트가 기본으로 켠다) 와 글꼴·디스플레이는 필요 없지만 JRE 에 `java.desktop` 모듈이 있어야 한다(jlink 로 줄인 런타임이면 더한다). **네이티브 이미지(`-Pnative`)**: 힌트가 내장돼 있다 — 실행 파일 곁의 공유 라이브러리(`libawt*.so` 등)를 이미지에 함께 복사해야 한다(`Dockerfile.native` 는 한다, docs/native-image.md). 변환 메모리: 기본 크기(1600)에서 한 장 약 55MB 힙(WebP 는 최대 약 110MB) × `max-concurrent`(기본 1) — 앱 힙에 그만큼 여유를 두고, 계산식은 `storage-image-imageio` 모듈 문서(`docs/modules/storage-image-imageio.md`) |
| notification-mail | `<P>_NOTIFICATION_MAIL_ENABLED=true` · `_FROM` · `SPRING_MAIL_HOST` · `_USERNAME` (env:) · `SPRING_MAIL_PASSWORD` (**운영자**, 인증 없는 릴레이면 필요 없다) | host · from 이 비면 발송기 빈이 없다. 비밀번호가 틀리면 첫 발송에서 실패 |
| notification-slack | `<P>_NOTIFICATION_SLACK_ENABLED=true` (env:) · `_WEBHOOK_URL` (**운영자**) | 아무것도 보내지 않는다 |
| notification-webpush | `<P>_NOTIFICATION_WEBPUSH_VAPID_PRIVATE_KEY` (**운영자** — `secrets:` + `.local.env`, `npx web-push generate-vapid-keys` 의 Private Key) · `_VAPID_PUBLIC_KEY` · `_SUBJECT` (**비밀 아님** — 선언의 `env:`, subject 는 `mailto:ops@…` 또는 `https:` 연락처). `apps/sample` 은 켠 채 시작한다 — 안 쓰면 `<P>_NOTIFICATION_WEBPUSH_ENABLED=false` | 켠 채로 비었거나 · 공개/개인 키가 한 쌍이 아니거나 · 시험 키(로컬 프로필의 고정 쌍)이거나 · 허용 목록에 `http://` 항목이 있으면 보호 환경에서 **기동 실패**(`DeployGuard` `notification-webpush`), 그 밖의 환경은 센더가 없고 경고(기기 등록이 400). **키 쌍을 바꾸면 모든 웹 구독이 다음 방문까지 끊긴다 — 서버를 옮길 때 들고 간다**. 만드는 법 [real-provider-setup.md](real-provider-setup.md) §15 |
| notification-fcm | `<P>_NOTIFICATION_FCM_ENABLED=true` (env:) · `_CREDENTIALS` (**운영자**, Firebase 서비스 계정 JSON 의 base64 — 역할 「Firebase Cloud Messaging API Admin」만) | 기본은 꺼짐. 켰는데 비었거나 못 읽으면 보호 환경에서 **기동 실패**(`DeployGuard` `notification-fcm`), 그 밖의 환경은 센더가 없고 경고. 서비스 계정 만들기 · APNs 키 올리기 [real-provider-setup.md](real-provider-setup.md) §15 |
| alert | `<P>_ALERT_WEBHOOK_URL` (**운영자**, 선택) | 경보가 로그로만 남는다 (기동은 된다) |
| crypto | `<P>_CRYPTO_PRIMARY_KEY_ID` (env:) · `<P>_CRYPTO_KEYS_<ID>` (base64 AES 키 — **운영자**, `secrets:` 에 그 이름을 더한다) | 키가 없으면 암호화 빈이 없다 |
| redis-* | 플랫폼이 `<P>_REDIS_*` 를 넣는다 (`redis: true`) | §5 |
| config-aws-ssm | AWS 자격 증명 | **고르지 않는다** — 홈서버에는 AWS 가 없고, `paths` 를 정하면 부팅에서 자격 증명을 찾는다 |

**결제 웹훅 주소**(결제사 개발자센터에 등록): `https://<도메인>/api/v1/payments/webhooks/toss/<token>` — `<token>` 은 `<P>_PAYMENT_WEBHOOK_PATH_TOKEN` 의 값이다. Cloudflare Tunnel 뒤에서 그대로 닿는다(새 포트 · 새 경로 규칙이 필요 없다 — `api_prefix` 안이다). 이 주소는 우리 로그에서 비밀 조각이 가려진다(`payment` 모듈 문서의 「로그에 관해」 — payment 를 고른 프로젝트에 있다). 값을 바꾸면 결제사에 등록한 주소도 바꾼다.

### 이미지 변환 컨테이너 imgproxy — 선택 (`storage-image-imgproxy`)

HEIC(아이폰 사진) 입력이나 WebP 출력이 필요한 앱만 켠다(기본 엔진 `storage-image-imageio` 는 컨테이너가 없고 JPEG/PNG 만 쓴다). 켜면 **서버(컨테이너) 하나가 더** 뜬다. 앱은 변환본마다 기본 형식(JPEG, 투명하면 PNG)과 WebP 를 함께 만들어 저장소에 두고, 브라우저의 `Accept` 로 고른다(요청이 두 배 - `output: WEBP_ONLY | FALLBACK_ONLY` 로 줄일 수 있다). imgproxy 는 **앱만 부른다**(브라우저가 직접 부르지 않는다) - 밖으로 포트를 열지 않는다.

앱 설정(`apps/sample` 은 이 줄이 없다 = 앱 안 엔진):

```yaml
skeleton:
  storage:
    image:
      imgproxy:
        enabled: true
        url: http://imgproxy:8080        # 앱에서 닿는 주소 (Cloud Run 이면 서비스 주소)
        source: S3                       # 원본을 imgproxy 가 직접 읽는다. 기본 SIGNED_URL 은 아래 「원본 주소」
        # s3-bucket: 비우면 skeleton.storage-s3.bucket (같은 버킷이어야 한다)
        # key / salt 는 yml 에 쓰지 않는다 - 환경변수 <P>_STORAGE_IMAGE_IMGPROXY_KEY / _SALT
```

원본은 Cloudflare R2(S3 호환) 라고 가정한다 - 아래 둘 다 같은 환경변수를 쓴다. `example.com` · `<account-id>` · `<bucket>` 은 자리표시다.

| imgproxy 환경변수 | 값 |
|---|---|
| `IMGPROXY_KEY` · `IMGPROXY_SALT` | 앱과 같은 16진수 값 (`openssl rand -hex 32` 둘). **서명 없는 요청은 imgproxy 가 거절한다** |
| `IMGPROXY_USE_S3` | `true` |
| `IMGPROXY_S3_ENDPOINT` | `https://<account-id>.r2.cloudflarestorage.com` (R2 엔드포인트, storage-s3 의 `endpoint-override` 와 같은 계정) |
| `IMGPROXY_S3_REGION` | `auto` |
| `AWS_ACCESS_KEY_ID` · `AWS_SECRET_ACCESS_KEY` | **읽기 전용** R2 토큰(원본 버킷 하나에 Object Read) - 앱의 쓰기 키와 분리 |
| `IMGPROXY_ALLOWED_SOURCES` | `s3://<bucket>/` - 허용 원본을 그 버킷 하나로 묶는다(SSRF 이중 방어: 앱은 사용자 입력을 주소로 쓰지 않고, imgproxy 도 다른 곳은 안 읽는다) |
| `IMGPROXY_MAX_SRC_RESOLUTION` | `50` (메가픽셀, 앱의 `max-pixels` 와 맞춘다) · `IMGPROXY_MAX_SRC_FILE_SIZE` = `52428800` — 픽셀 폭탄 · 큰 파일 상한 |
| `IMGPROXY_DOWNLOAD_TIMEOUT` · `IMGPROXY_TIMEOUT` | `10` · `20` (초) — 앱의 요청 타임아웃(`timeout`, 30s)보다 짧게 |
| `IMGPROXY_CONCURRENCY` | `2` — 동시 변환 수(메모리를 묶는다) |
| `IMGPROXY_STRIP_METADATA` · `IMGPROXY_STRIP_COLOR_PROFILE` | `true` (앱 요청도 같은 옵션을 서명해 보낸다) |

**메모리**: libvips 는 이미지를 줄여 읽어 앱 안 변환보다 적게 들지만 HEIC 디코드는 더 든다 - 대략 유휴 100 MB 안팎, 변환 중에는 (원본 픽셀 수 x 4~8 바이트) x 동시 수. 12MP 사진 한 장이 수백 MB 까지 간다. **512 MiB 는 12MP 급까지, 48MP 급(최신 폰)을 받으면 1 GiB** + `IMGPROXY_CONCURRENCY=2`, `IMGPROXY_MAX_SRC_RESOLUTION` 으로 그 위는 거절한다. 앱의 `max-concurrent`(기본 1)가 앱 쪽 동시 요청을 이미 묶는다.

**① 홈서버 — docker compose (앱과 같은 망 컨테이너)**

```yaml
services:
  imgproxy:
    image: darthsim/imgproxy:v3.30.1       # 고정 태그 (:latest 금지). ghcr.io/imgproxy/imgproxy 도 같은 태그
    restart: unless-stopped
    mem_limit: 512m
    environment:
      IMGPROXY_KEY: ${IMGPROXY_KEY}
      IMGPROXY_SALT: ${IMGPROXY_SALT}
      IMGPROXY_USE_S3: "true"
      IMGPROXY_S3_ENDPOINT: https://<account-id>.r2.cloudflarestorage.com
      IMGPROXY_S3_REGION: auto
      AWS_ACCESS_KEY_ID: ${R2_READ_ACCESS_KEY_ID}
      AWS_SECRET_ACCESS_KEY: ${R2_READ_SECRET_ACCESS_KEY}
      IMGPROXY_ALLOWED_SOURCES: s3://<bucket>/
      IMGPROXY_MAX_SRC_RESOLUTION: "50"
      IMGPROXY_MAX_SRC_FILE_SIZE: "52428800"
      IMGPROXY_DOWNLOAD_TIMEOUT: "10"
      IMGPROXY_TIMEOUT: "20"
      IMGPROXY_CONCURRENCY: "2"
    # ports: 없음 - 앱과 같은 도커 네트워크의 http://imgproxy:8080 으로만 닿는다
```

앱 선언에는 `<P>_STORAGE_IMAGE_IMGPROXY_ENABLED=true` · `_URL=http://imgproxy:8080` · `_SOURCE=S3` (`env:`), `_KEY` · `_SALT` (**운영자 비밀** — `secrets:` + `.local.env`, 컨테이너와 같은 값).

**② Google Cloud Run — 별도 서비스**

```
gcloud run deploy imgproxy \
  --image <region>-docker.pkg.dev/<project>/<docker-hub-remote-repo>/darthsim/imgproxy:v3.30.1 \
  --port 8080 --memory 1Gi --cpu 1 --min-instances 0 --max-instances 3 --concurrency 4 --timeout 30 \
  --set-secrets IMGPROXY_KEY=imgproxy-key:latest,IMGPROXY_SALT=imgproxy-salt:latest,AWS_ACCESS_KEY_ID=r2-read-key-id:latest,AWS_SECRET_ACCESS_KEY=r2-read-secret:latest \
  --set-env-vars IMGPROXY_USE_S3=true,IMGPROXY_S3_REGION=auto,IMGPROXY_S3_ENDPOINT=https://<account-id>.r2.cloudflarestorage.com,IMGPROXY_ALLOWED_SOURCES=s3://<bucket>/,IMGPROXY_MAX_SRC_RESOLUTION=50,IMGPROXY_MAX_SRC_FILE_SIZE=52428800,IMGPROXY_CONCURRENCY=2
```

- 이미지는 **공식 `darthsim/imgproxy` 의 고정 태그**를 Artifact Registry 원격 저장소(Docker Hub 프록시)나 미러로 쓴다. `--min-instances 0` 이면 변환이 없을 때 비용이 0 이고, 첫 요청의 콜드 스타트(수 초)는 작업 큐가 흡수한다(앱은 변환을 기다리지 않고 `PENDING` 으로 답한다).
- 메모리는 **1 GiB**부터(512 MiB 는 12MP 급까지). `--concurrency` 는 `IMGPROXY_CONCURRENCY` 와 같은 자리수로 낮게.
- 서비스는 서명 없이는 아무것도 하지 않으므로 공개 호출을 허용해도 되지만, 앱이 Cloud Run 이면 서비스 간 인증(`roles/run.invoker`)을 걸어 이중으로 막는 편이 낫다 - 이 모듈은 인증 헤더를 보내지 않으므로 그럴 때는 앱 쪽 프록시/`HttpClient` 를 직접 맞춘다(이 모듈의 한계).
- **앞에 CDN 캐시**: 이 모듈에서 imgproxy 의 호출자는 앱(변환 작업)뿐이고 결과는 앱이 저장소에 저장하므로, imgproxy 앞의 캐시는 재시도 같은 같은 요청의 반복에만 듣는다. imgproxy 를 브라우저가 부르는 공개 변환 경로로도 쓰려면(이 모듈의 사용법이 아니다) 그 앞에 CDN 캐시를 두고 서명 주소를 만료 없이 안정적으로 만든다.
- **사이드카(앱 컨테이너 옆)는 권하지 않는다**: 앱 인스턴스마다 imgproxy 가 따라 떠서 메모리를 이중으로 쓰고, 변환 부하가 앱 요청 수로 스케일되며, 별도 서비스라면 가능한 `min-instances 0` 도 앱 쪽 사정(상시 가동)에 묶인다.

**원본 주소 방식(`source`)** — 두 가지 + 포트:
- `S3`(위): `s3://<bucket>/<key>` 를 주고 imgproxy 가 자기 읽기 전용 자격으로 읽는다. 저장소 키에 접두사를 붙이는 앱은 `s3-key-prefix` 를 맞춘다.
- `SIGNED_URL`(기본): 앱의 저장소가 서명한 **짧은 수명(`source-ttl` 5m)의 읽기 주소**를 준다 - imgproxy 에 저장소 자격이 필요 없다. 대신 그 주소의 호스트가 **imgproxy 에서 닿아야** 하고, `IMGPROXY_ALLOWED_SOURCES` 에 **저장소 호스트 하나**(예 `https://<account-id>.r2.cloudflarestorage.com/`)만 적는다 - 기본으로 꺼진 `IMGPROXY_ALLOW_LOOPBACK_SOURCE_ADDRESSES` · `…LINK_LOCAL…` 은 그대로 둔다(사설 망 저장소면 사설 주소는 기본 허용).
- 다른 저장소(예: `gs://` + `IMGPROXY_USE_GCS`)는 `ImgproxySourceResolver` 빈을 두면 끼운다(이 레포는 구현을 주지 않는다).

### 영상 변환 일꾼 — `apps/video-worker` (`video` 를 고른 앱)

`video` 모듈은 **변환하지 않는다.** 올린 영상은 서버의 일꾼 API(`/api/internal/video/*`)에 줄을 서고, 별도 컨테이너인 변환 일꾼(`apps/video-worker`: Kotlin + ffmpeg)이 **스스로 집어 가** 원본 단 · 소리 판 · 호환 단 · 사다리를 만들어 저장소로 직접 올린다. 서버는 일꾼을 부르지 않는다(Cloud Run 일꾼만 예외 - 아래). 앱 이미지와 일꾼 이미지는 따로 빌드한다.

**선언 한 장 `deploy/video-worker.yaml`** (홈서버 레포의 `infra/apps/video-worker.yaml` 로 복사): 도메인 없음 · DB 없음 · 호스트 포트 없음 - 밖에서 들어오는 길이 없다. 헬스는 컨테이너 안 `wget /health`(이미지에 wget 이 있다 · 상주 모양에서만 뜨는 작은 서버). 비밀은 일꾼 토큰 `VIDEO_WORKER_TOKEN` 하나이고 **랜덤이 아니라 운영자가 정한 값**이라 `operator_only` 로 적는다. 배포 순서:

1. 앱을 먼저 배포한다(`<P>_VIDEO_PLAYBACK_SECRET` 포함 - 위 표).
2. 운영자 계정으로 `POST /api/v1/videos/admin/workers {"name":"home-worker","lanes":["REMUX","AUDIO","COMPAT","LADDER","ANIMATED"]}` - 응답의 `token` 평문은 **이때 한 번만** 보인다. 서버에는 해시만 남는다. (`VideoOperatorPolicy` 빈이 허락한 계정만 부를 수 있다 - 기본은 모두 거절. 로컬에서는 이 단계 없이 `skeleton.video.worker-token-sha256` 로 등록된다 - stage · prod 에서는 기동 실패.)
3. 그 평문을 홈서버의 `data/secrets/video-worker.local.env`(0600)에 `VIDEO_WORKER_TOKEN=…` 으로 적고, `./gradlew :apps:video-worker:installDist` → `docker build -t video-worker:<tag> apps/video-worker` → 선언의 `tag` 를 올려 적용한다. 토큰을 바꾸려면 새로 발급하고 옛 것은 `DELETE /api/v1/videos/admin/workers/{id}` 로 폐기한다.

**일꾼 → 앱 주소는 플랫폼 내부 망으로 닿는다**(이 레포가 확인한 것: 홈서버 레포 `infra/modules/app-docker`): 앱 컨테이너는 `<프로젝트>_web` 네트워크에 별칭 `app-<앱 name>` 으로 붙고, 일꾼 컨테이너도 같은 네트워크에 붙으므로 선언의 `VIDEO_WORKER_API: http://app-<앱 name>:8080` 하나로 된다 - 도메인 · Caddy · 터널을 거치지 않는다. 비공개 영상의 입력 재생 목록 경로(`/api/v1/videos/play/…`)도 이 주소 기준으로 풀린다. 플랫폼이 망을 나누게 되면 앱의 공개 주소(`https://<도메인>`)를 쓴다 - 일꾼 API 는 JSON 뿐이라 터널을 거쳐도 무겁지 않고, 영상 바이트는 어느 쪽이든 저장소로 직접 오간다. **일꾼 → 저장소는 서명 주소로 인터넷을 거친다** - 외부 나가는 길만 있으면 된다.

**자원과 격리.** 홈서버 일꾼은 세 차선 전부를 맡는다(결정: CPU 2 · 메모리 3GB · 낮은 우선순위 - 선언의 `VIDEO_WORKER_NICE: "10"`). **현재 플랫폼 선언에는 CPU · 메모리 · 읽기 전용 루트 · `cap_drop` · `/work` 볼륨 칸이 없다**(`infra/modules/app-docker/variables.tf`) - 그 칸이 생길 때까지 한도 없이 돈다. 이미지는 비루트(uid 10001) · 읽기 전용 루트에서 `/work` 만 쓰는 것을 전제로 만들었고, 로컬 `docker-compose.yml` 의 `video-worker` 가 그 격리를 그대로 건 예다(`cap_drop: ALL` · `pids_limit` · `tmpfs` · `mem_limit: 3g` · `cpus: 2`). 믿지 못하는 영상을 읽는 컨테이너라 격리 없이 오래 두지 않는다.

**막는 규칙: 플랫폼 선언에 격리 칸이 생기기 전에는, 공개 업로드를 받는 앱에 이 일꾼을 운영 배포하지 않는다.** 사용자가 올린 영상을 ffmpeg 가 읽기 때문에, 격리 없는 컨테이너는 디코더 취약점 하나로 같은 기계의 다른 앱까지 열린다. 로그인한 소수만 올리는 내부 앱이나 로컬 `docker-compose.yml` 의 격리된 일꾼은 괜찮다. 격리가 필요한 칸은 다음과 같다 - 플랫폼 선언이 이것을 받을 때 `deploy/video-worker.yaml` 에 채우고 이 규칙을 지운다.

| 칸 | 값 |
|---|---|
| CPU | 2 |
| 메모리 | 3GB |
| 루트 파일시스템 | 읽기 전용 (`/work` 만 쓰기 볼륨) |
| 권한 | `cap_drop: ALL` · `no-new-privileges` |
| 프로세스 수 상한 | `pids_limit` |
| 임시 공간 | `/work` 볼륨 또는 tmpfs |

**메모리 · 디스크 표** (원 구현 실측 - 일꾼 프로세스 전체. JVM 힙은 96MB 고정이고 ffmpeg 가 쓴다):

| 일 | 입력 | 프로세스 메모리 | 비고 |
|---|---|---|---|
| remux (원본 단) | 1080p H.264 3분 / 4K HEVC 3분 | 16 / 17MB | 병목은 디스크(입력 + 출력, 4K 3분 ≈ 1.6GB) · 저장소 왕복. 벽시계 1.7 / 2.5초 |
| 호환 단 | 1080p 3분 / 4K HEVC 30초 | 189 / 238MB | 1 CPU 에서 122초 / 36.5초 |
| 사다리 720 + 480 | 1080p 3분 | 178MB | 158초 |
| 사다리 1080 + 720 + 480 | 4K HEVC 30초 | 470MB | 1GB 컨테이너에서 이 크기까지가 한계 - **4K 위단까지 재인코딩은 1GB 에서 OOM, 4K 사다리는 컨테이너 2~3GB** |
| 사다리 전부 | 4K HEVC 3분, 전 스레드 | RSS 1.76GB | 홈서버급 기계 |
| 검증 디코드(공개 영상) | 1080p 3분 / 4K 3분 | 56 / 169MB | 1 CPU 에서 52초 / 150초 |

`/work` 에는 **입력 파일 + 만든 조각**이 함께 있다 - 올리는 파일 상한(4GB)의 두 배보다 넉넉히 둔다. 분당 저장량 **[측정]**: 1080p H.264 17Mbps → 원본 단 129 + 사다리 32 = 161MB/분 · 1080p HEVC → 76.6 + 호환 21 + 32 = 129.6 · 4K HEVC → 266.4 + 21 + 62.8 = 350.2.

**올린 원래 파일은 원본 단이 생기면 1시간 뒤 지워진다.** 원본 단(`o-<해시>/`)은 **재인코딩 없이** 올린 영상의 영상 · 소리 스트림을 HLS 조각으로 나눈 것이라 화질은 올린 그대로 남는다(호환 단 · 사다리만 재인코딩이고 원본 단은 늘 보관된다). 그래서 영상을 지우면 되돌릴 수 없다 - 폴더를 지우면 끝이다. 원본 단을 서버가 검증(폴더 나열 · 합계 크기 · 해시)하기 전에는 올린 파일을 지우지 않는다.

**영상 버킷 설정** (비공개 영상은 CDN 없이 저장소 서명 주소로 받는다 - 버킷 공개 설정은 켜지 않는다):
- **CORS** - 브라우저가 조각을 직접 `PUT` 하고 재생기가 `GET` 하므로 허용 origin(프론트 주소) 에 `PUT` · `GET` · `HEAD`, `AllowedHeaders: *`, **`ExposeHeaders: ETag`**(마칠 때 조각마다 ETag 가 필요하다). 로컬 compose 의 `s3-cors` 가 같은 모양이다.

  ```json
  {"CORSRules":[{"AllowedOrigins":["https://app.example.com"],"AllowedMethods":["GET","PUT","HEAD"],"AllowedHeaders":["*"],"ExposeHeaders":["ETag"],"MaxAgeSeconds":600}]}
  ```
- **끝나지 않은 멀티파트 올리기에 수명 규칙** **[확인 필요: 쓰는 저장소가 지원하는지 · 기본 기간]** - 서버 청소는 한 시간(`stale-upload-age`) 움직임 없는 올리기를 중단하지만, 서버가 죽어 있던 사이 버려진 멀티파트는 저장소가 조각 값을 계속 받는다. 안전망으로 버킷에 「미완료 멀티파트 올리기 중단」 규칙(S3 `AbortIncompleteMultipartUpload` - 1~2일)을 둔다. R2 · S3 가 이 규칙을 지원하지만 정확한 설정 위치와 기본 기간은 쓰는 공급자의 문서로 확인한다.
- 공개 영상은 `skeleton.storage.web.public.*`(공개 영역 · CDN)가 필요하다 - 위 storage 공개 영역 줄.

**Cloud Run 은 원할 때만 켜는 선택이다.** 홈서버 일꾼이 세 차선을 다 하므로 필요 없으면 켜지 않는다. 켜는 순서(프로젝트 · 결제 · 예산 알림 · API · 이미지 저장소 · 작업 정의 `VIDEO_WORKER_MODE=once` · 작업 하나만 실행하는 서비스 계정 키)와 단가는 [video-cloudrun](modules/video-cloudrun.md) 에 있다 - 같은 이미지가 `once` 모양으로 돈다.

**일꾼이 죽었을 때**

| 상황 | 영상에 일어나는 일 | 알려 주는 것 | 할 일 |
|---|---|---|---|
| 일꾼이 떠 있지 않다 | 올린 영상이 `QUEUED`(화면: 준비 중)로 줄만 선다. 일꾼이 돌아오면 이어서 처리 - 잃는 것 없음 | 5분 넘게 못 봤고 대기가 있으면 `VIDEO_QUEUE_STALE` | 컨테이너 로그 · 일꾼 토큰이 폐기되지 않았는지 · `VIDEO_WORKER_API` |
| 변환 도중 죽었다 | 임대(10분)가 끝나면 다시 줄을 선다. 시도 3번을 다 쓰면 영상이 `FAILED`(올린 사람이 다시 올린다) | 한 시간에 5건 이상 실패하면 `VIDEO_FAILED_SURGE` | 로그의 실패 사유 · 올린 형식 |
| 호환 단 · 사다리만 못 만든다 | 영상은 `PLAYABLE` 그대로 **원본 단으로 재생된다.** 「다른 기기용 판 준비 중」이 계속되고, 트랙만 `FAILED` 가 된다 | 호환 단이 2시간 넘게 대기하면 `VIDEO_COMPAT_STALE` | 일꾼에 `COMPAT` · `LADDER` 차선이 있는지 · 메모리(위 표) |
| 소리 판만 못 만든다(`skeleton.video.audio.enabled` 를 켠 앱) | 영상은 `PLAYABLE` 그대로 재생된다. 재생 허가에 `audio` 가 없어 화면은 소리만 틀 때도 영상 판을 쓴다 | 소리 판이 2시간 넘게 대기하면 `VIDEO_AUDIO_STALE` | 일꾼 토큰 · `VIDEO_WORKER_LANES` 에 `AUDIO` 가 있는지(옛 토큰은 `REMUX,COMPAT,LADDER` 라 새로 발급) |
| 임대를 잃은 일꾼이 뒤늦게 결과를 보낸다 | 409 로 무시된다. 그 폴더는 청소가 쓴다 | - | 없음 |
| 앱이 죽었다 | 일꾼은 죽지 않고 5초마다 다시 집어 본다 | - | 앱을 되살린다 |
| Cloud Run 깨우기가 연속 실패 | 일은 큐에 그대로 남고 **다른 곳으로 자동으로 돌리지 않는다** | `VIDEO_WAKE_FAILED` | [video-cloudrun](modules/video-cloudrun.md) 의 자격 · 설정 |

경보는 `alert` 모듈이 있을 때 주인 경보(웹훅)로 간다 - 없으면 안 알려 준다(위 `alert` 줄).

## 8. 정적 프론트엔드

같은 호스트에서 정적 프론트를 서빙하려면 선언에 `web` 과 `api_prefix` 를 함께 둔다 (`web` 만 있으면 플랫폼이 거부한다).
Caddy 가 `<api_prefix>/*` 만 백엔드로 보내고 나머지는 `data/apps/<name>/<web>` 의 정적 번들을 서빙한다 (`/index.html` 폴백 — SPA).

- **프론트 빌드 산출물 디렉토리 이름이 `web:` 과 같아야 한다.** react-skeleton(Vite)의 기본은 `dist`.
- **번들은 홈서버의 `data/apps/<name>/<web>` 에 손으로 복사한다** (예: `rsync -a dist/ <홈서버>:~/homeserver/data/apps/<name>/dist/`). 워크플로는 없다.
- 같은 origin 이라 CORS 는 필요 없다. 백엔드 경로는 `api_prefix`(`/api/v1`) 밑에 있어야 한다 — 그 밖의 경로는 정적 번들로 간다 (`apps/sample` 의 `/health` 처럼 prefix 밖인 경로는 도메인으로 닿지 않고, 컨테이너 안 헬스체크로만 쓰인다).
- **SSR(서버 렌더링) 프론트는 이 선언으로 안 된다** — `web:` 은 정적 파일 서빙뿐이다. SSR 은 자기 선언(자기 이미지 · 포트)이 따로 필요하다.

## 9. 알려진 한계 · 플랫폼에 묻는 것

- 영상 변환 일꾼(`deploy/video-worker.yaml`)은 CPU · 메모리 한도, 읽기 전용 루트, `cap_drop`, 쓰기 볼륨을 선언으로 받을 칸이 아직 플랫폼에 없다 - 플랫폼에 칸을 요청한다 (§7 「영상 변환 일꾼」).
- 운영자 비밀은 `data/secrets/<name>.local.env` 로 넣는다 (§7). `secrets:` 에 적고 파일에 안 적으면 무작위 값이 들어간다.
- `<ENV_PREFIX>_CLIENT_IP_MODE` · `_CLIENT_IP_TRUSTED_PROXIES` 는 플랫폼이 넣는다 (§3).
- 계정(`account`)이 `AuthAccountRepository` 를 대신하므로 스타터는 내장 시드 계정 없이 prod 에서 뜬다 (시드 계정은 로컬 프로필 전용 — 보호 환경에서는 기동 실패).
- 네이티브 이미지(`Dockerfile.native`)와 Cloud Run 에서 인스턴스 0대로 두는 운영은 따로 정리했다 — [native-image](native-image.md) · [cloud-run-scale-to-zero](cloud-run-scale-to-zero.md). 홈서버 배포 계약은 위 그대로다.
- 예약 이름(플랫폼이 넣는다 — 선언 `env:` · `secrets:` 에 쓰면 plan 이 거부): `SPRING_DATASOURCE_*`, `<ENV_PREFIX>_REDIS_*` (`_REDIS_SSL_ENABLED` · `_REDIS_LOCK_ENABLED` 포함), `<ENV_PREFIX>_CLIENT_IP_MODE` · `_CLIENT_IP_TRUSTED_PROXIES`.

## 10. 시험 배포 — 스타터를 홈서버에서 한 번 띄워 보기

> **가드가 막으면 메시지가 설정 이름을 말한다 — 그 이름을 환경변수로 주면 된다.** (실제 사례: 시험 배포가 `skeleton.legal.acknowledge-template` 를 말하며 멈췄다 → 환경변수 `<P>_LEGAL_ACKNOWLEDGE_TEMPLATE=true`. 점은 밑줄, 대시는 밑줄로 — §5.) 비밀 이름이면 `secrets:` 에 더한다(§7).

계정이 생겼으므로 `SKELETON_ENV=prod` 로 뜨려면 가드가 요구하는 것을 모두 줘야 한다. 홈서버에서 스모크로 띄우는 정확한 조합 (`<P>` = `env_prefix`):

| 무엇 | 어떻게 | 가드가 막는 경우 |
|---|---|---|
| 모듈 | 스타터에 `--modules notification-mail` (메일 발송 길). 샘플은 이미 있다 | 메일 발송 길 없음 → 기동 실패 (`account` 가드) |
| 비밀 목록 | 선언의 `secrets: [JWT_SECRET]` (기본으로 들어 있다 — 무작위로 충분). 샘플(`apps/sample`)은 `<P>_STORAGE_WEB_KEY_SECRET` 도 (첨부 키 `OPAQUE`) **와 `<P>_ACCOUNT_BLOCKS_SECRET`** (로그인 아이디를 켠 앱 — 둘 다 선언에 이미 있다) | 이름이 빠지면 `skeleton.auth.jwt.secret is blank … list JWT_SECRET under secrets:` 로 기동 실패 |
| 메일 | env: `<P>_NOTIFICATION_MAIL_ENABLED=true` · `_FROM=no-reply@…` · `SPRING_MAIL_HOST=<릴레이>`. 인증이 있으면 `SPRING_MAIL_PASSWORD` 를 `secrets:` + `.local.env` 로 | host · from 이 비면 발송기 빈이 없어 위와 같다 |
| 메일 링크 주소 | env: `<P>_ACCOUNT_MAIL_LINK_BASE_URL=https://<프론트 origin>`. 워크스페이스 초대를 켠 앱(샘플)은 `<P>_WORKSPACE_MAIL_LINK_BASE_URL` 도 같은 주소로 | 비면 기동 실패 (`account` · `workspace` 가드) |
| 클라이언트 IP | **넣지 않는다 — 플랫폼이 넣는다** (`PROXY`/`CLOUDFLARE` + 네트워크 CIDR) | 플랫폼이 안 넣으면(구버전) mode 없음 → 기동 실패 |
| 첫 관리자 | env: `<P>_ACCOUNT_BOOTSTRAP_ADMIN_EMAIL=<내 이메일>` (선택 — 그 주소가 가입 · 확인하면 ADMIN. 샘플은 관리자 API 가 켜져 있어 없으면 경고) | (경고만) |
| 스위치 · 프로필 | env: `<P>_ENV=prod` · `SPRING_PROFILES_ACTIVE=prod` (기본으로 들어 있다) | — |
| 저장소 | `db: postgres` (플랫폼이 `SPRING_DATASOURCE_*` 를 넣는다). 계정 · 세션 저장소는 JDBC 라 통과 | 메모리 저장소 → 기동 실패 |
| 약관 문서 | 앱 자기 문서(`src/main/resources/legal/` + REVIEWED)로 바꾼다. **시험 배포만**: env `<P>_LEGAL_ACKNOWLEDGE_TEMPLATE=true` (모듈의 예시 TEMPLATE 문서를 일부러 허락 — 실사용자 전에 문서를 바꾼다, docs/legal.md). MySQL(`db: mysql`)이면 서버가 `log_bin_trust_function_creators=1` 이거나 binlog 가 꺼져 있어야 마이그레이션이 트리거를 만든다 | TEMPLATE 문서 · DRAFT 에 시행일 · 빠진 사실(`skeleton.legal.facts.*`) → 기동 실패 (`legal` 가드, 값은 싣지 않는다) |
| 웹 푸시 (샘플) | 샘플은 웹 푸시(VAPID)를 켠 채 시작한다. `secrets:` 에 `<P>_NOTIFICATION_WEBPUSH_VAPID_PRIVATE_KEY`(운영자 비밀 — 공개 키와 한 쌍), env: `<P>_NOTIFICATION_WEBPUSH_VAPID_PUBLIC_KEY`(비밀 아님) · `_SUBJECT`. 키 쌍은 `npx web-push generate-vapid-keys` 로 한 번 만든다. 끄려면 `<P>_NOTIFICATION_WEBPUSH_ENABLED=false`. **샘플 yml 의 기본값은 키 없이 보호 환경에서 뜨지 못한다**(웹 푸시가 켜져 있다). FCM 은 기본 꺼짐이라 시험 배포에 필요 없다 — 켜면 `<P>_NOTIFICATION_FCM_ENABLED=true` + `secrets:` 의 `<P>_NOTIFICATION_FCM_CREDENTIALS` | 키가 비었거나 한 쌍이 아니면 · 시험 키면 기동 실패 (`notification-webpush` 가드, 설정 이름을 말한다) |
| 시드 계정 | 넣지 않는다 (로컬 전용) | 있으면 기동 실패 |

`scripts/test-deploy-contract.sh` 의 **D 단계**가 apps/sample(= 스타터 + `notification-mail` …) 이미지를 이 조합 + **플랫폼이 넣는 클라이언트 IP 두 변수**(대문자 mode · 실제 도커 네트워크 CIDR 하나)로 `SKELETON_ENV=prod` 에 띄워 헬스체크 · 가드 요약을 확인하고,
D 단계는 시험 안에서 일회용 VAPID 쌍을 만들어 넣는다(실키 아님).
하나씩 빼면(클라이언트 IP · 메일 · TEMPLATE 허락 · 첨부 키 비밀 · 계정 차단/아이디 해시 비밀) 가드가 그 이름을 말하며 실패함을 확인한다. 스타터(apps/api)는 메일 모듈이 없으므로 C2 단계가 "메일 발송 길 · client-ip 를 요구하며 실패" 를 확인한다.
첫 로그인 확인: 가입 → (메일이 릴레이로 간다) 확인 링크 → 그 주소가 `BOOTSTRAP_ADMIN_EMAIL` 이면 ADMIN.

### 배포 후 자동 점검 — `scripts/post-deploy-check.sh`

배포된 주소에 `/health` 와 로그인 한 번을 찔러 본다. 하나라도 어긋나면 0 이 아닌 종료 코드라 배포 파이프라인 · 트래픽 전환 앞에 그대로 걸 수 있다. 로그인 단계가 비밀번호라 `auth-password` 가 없는 앱(소셜 · 링크만)은 이 스크립트를 쓸 수 없다.

```bash
SMOKE_EMAIL=smoke@example.com SMOKE_PASSWORD=… \
  scripts/post-deploy-check.sh https://<앱 주소> [-H '이름: 값']… [--wait <초>]
```

| 단계 | 통과 | 어긋나면 |
|---|---|---|
| `GET /health` | `--wait` 초(기본 60 — 콜드스타트) 안에 200 | 종료 1, 마지막 상태 코드를 말한다 (로그인은 시도하지 않는다) |
| `POST /api/v1/auth/login` | 200 + `value.accessToken` | 종료 1 — 시험 계정 · 비밀번호 · 마이그레이션을 본다 |
| `GET /api/v1/auth/me` | 받은 토큰으로 200 | 종료 1 |
| `POST /api/v1/auth/logout` | (결과를 보지 않는다 — 점검이 세션을 쌓아 두지 않게 닫을 뿐) | — |

- **후보 리비전**: Cloud Run 태그 주소(`https://<태그>---<서비스>-<해시>.a.run.app`)를 그대로 준다. 헤더로 후보를 고르는 앞단이면 `-H 'X-Revision-Tag: candidate'` 처럼 줄 수 있고(여러 번 가능) 모든 요청에 붙는다. 트래픽을 옮기기 **전에** 후보로 돌려 통과하면 옮기고, 옮긴 뒤 같은 명령을 운영 주소로 한 번 더 돌린다.
- **시험 계정**: 시드 계정은 로컬 전용이라(stage · prod 기동 실패) 쓸 수 없다. 환경마다 평범한 가입으로 점검 전용 계정을 하나 만들어 두고(권한 없음 · 다른 용도 없음) 그 이메일 · 비밀번호를 파이프라인 비밀에 둔다. **그 계정은 운영자가 「시험 계정」으로 표시해 둔다**(`PUT /api/v1/admin/accounts/{id}/test-account` — 통계 · 활성 이용자 · 매출 · 공지 대상 `all` 에서 빠진다, `docs/modules/account.md` 「시험 계정」) — 안 하면 배포마다 점검 로그인이 활성 이용자 수에 한 명씩 들어간다. 로그인은 `email` + `password` 로 보낸다. 로그아웃은 응답에 `refreshToken` 이 있을 때만 한다 — 쿠키 전달 앱(`refreshDelivery`)은 CSRF 헤더가 필요해 건너뛰고, 그 세션은 만료로 사라진다.
- **비밀**: 비밀번호는 환경변수로만 받고, 본문 · 헤더는 curl 에 0600 임시 파일로 넘긴다(끝나면 지운다) — 비밀번호 · 토큰은 어떤 프로세스의 인자에도 없고 출력되지도 않는다. 실패 때 응답 본문도 찍지 않는다. **`-H` 의 값은 이 스크립트의 인자라 `ps` 에 보인다** — 비밀인 헤더는 `SMOKE_HEADERS_FILE=<파일>`(한 줄에 `이름: 값`, 파이프라인 비밀을 파일로 푼 것)로 준다. 비공개 Cloud Run 서비스는 `X-Serverless-Authorization: Bearer <ID 토큰>` 를 거기에 둔다. `Authorization` 헤더는 로그인 토큰이 쓰므로 받지 않는다(종료 2).
- 읽기 · 로그인만 한다: 결제 · 메일 · 작업 큐를 움직이지 않는다. 전체 흐름 시험(가짜 결제사 · 메일함이 있는 서버용)은 `scripts/native-smoke.sh`(`docs/native-image.md`) 이고, 이 스크립트는 그것을 재활용하지 않는다. `scripts/post-deploy-check.sh` 자체는 `PostDeployCheckScriptTest`(`modules/platform`)가 가짜 서버로 증명한다.
- 이 점검이 못 보는 것: DB 마이그레이션이 옛 버전을 깨는지(그것은 CI 의 `scripts/migration-risk.pl` — `docs/schema-management.md` 「Rolling deploys」), 로그인 밖의 기능.

## 11. 버전을 올릴 때 선언에서 바꿀 것

이 레포를 받은 앱이 **새 커밋을 따라가며** 배포 선언(`deploy/app.yaml`의 `secrets:` · `env:`)에 더해야 하는 것이다. 새 변경이 선언을 요구하면 여기에 한 줄 더한다 (CHANGELOG 의 해당 항목이 이 표를 가리킨다). `<P>` = `env_prefix`.

| 어느 변경부터 | 선언에서 무엇을 | 안 하면 |
|---|---|---|
| **작성자 프로필** 묶음: OPAQUE 첨부 키는 `c4bef2c`(storage)에서 들어오고, `apps/sample` 이 켠 것은 `8e7d8ad`, 묶음은 `f5863fb` 에서 끝난다. `skeleton.storage.web.key-owner: OPAQUE` 로 쓰는 앱만 해당 (기본 `ACCOUNT_ID` 는 읽지 않는다) | `secrets:` 에 **`<P>_STORAGE_WEB_KEY_SECRET`** (32자 이상, 무작위로 충분 — 플랫폼이 48자를 만든다). **이미 OPAQUE 로 발급한 키가 있으면 이 값을 바꾸지 않는다**(바꾸면 발급한 키가 소유 확인에서 떨어진다 — 서버를 옮길 때도 들고 간다) | **기동 실패**: 메시지가 설정 이름을 말한다 — `skeleton.storage.web.key-secret must be at least 32 characters when skeleton.storage.web.key-owner=OPAQUE (env <P>_STORAGE_WEB_KEY_SECRET — list it under secrets:)`. 시작 실패의 원인 메시지에 들어 있고(스택 트레이스에 이름이 있음을 `StorageWebAutoConfigurationTest` 가 확인) 값은 싣지 않는다 (컨테이너로는 `scripts/test-deploy-contract.sh` D 단계가 "빼면 이름을 말하며 실패" 를 본다) |
| **푸시 알림** 묶음 (`notification-push` · `-jdbc` · `notification-webpush` · `notification-fcm` · `notification-push-legal`, 새 V 파일 `V20261031130000`…`V20261031140000`이 따라온다). `apps/sample` 이 웹 푸시를 켠 채 시작한다 | `secrets:` 에 **`<P>_NOTIFICATION_WEBPUSH_VAPID_PRIVATE_KEY`** (**운영자** — 값은 `.local.env`, 무작위로는 안 된다: 공개 키와 한 쌍이어야 한다) + `env:` 에 `<P>_NOTIFICATION_WEBPUSH_VAPID_PUBLIC_KEY` · `_SUBJECT`. FCM 을 쓰면 `env:` 에 `<P>_NOTIFICATION_FCM_ENABLED=true` + `secrets:` 에 `<P>_NOTIFICATION_FCM_CREDENTIALS`(운영자). 푸시를 안 쓰는 앱은 `<P>_NOTIFICATION_WEBPUSH_ENABLED=false`. **한 번 정한 VAPID 키 쌍은 바꾸지 않는다**(구독이 끊긴다 — 서버를 옮길 때도 들고 간다) | 웹 푸시를 켠 채 키가 비었거나 한 쌍이 아니면 **기동 실패**(보호 환경): 메시지가 설정 이름을 말한다. 시험 키(로컬 프로필의 고정 쌍)도 보호 환경에서 기동 실패. FCM 은 켰는데 서비스 계정이 비었거나 못 읽으면 같다 |
| **재가입 차단 키**: `e88e1b5` (이 시점 이후의 `e76e8e7` 등 모든 커밋에 해당). 관리자 API(`skeleton.account.admin.enabled`)를 켠 앱만 해당 — `apps/sample` 은 켠다 | `secrets:` 에 **`<P>_ACCOUNT_BLOCKS_SECRET`** (무작위로 충분). 처음 정한 뒤 **바꾸지 않는다**(바꾸면 기존 차단이 맞지 않게 된다) | **기동은 된다 — 경고만** (`DeployGuard` `account` 의 warning: `skeleton.account.blocks.secret is empty … (env <P>_ACCOUNT_BLOCKS_SECRET, declared under secrets:)`). 키가 JWT 비밀에서 파생되어 **`JWT_SECRET` 을 돌리면 재가입 차단이 조용히 풀린다.** 실패가 아닌 이유: 차단 기능이 없는 앱을 막지 않고, 파생 키가 동작하는 대체이기 때문이다 (`AccountDeployGuard`) |
| **로그인 아이디** 묶음 (`skeleton.account.login-id.enabled=true`로 켜는 앱만 — `apps/sample` 은 켠다. 새 V 파일 `V20261008173435__account_login_id`(`accounts.login_id` 열 + `account_used_login_ids` 표)가 함께 따라온다) | `secrets:` 에 **`<P>_ACCOUNT_BLOCKS_SECRET`** (무작위로 충분 — 위 "재가입 차단 키" 줄과 같은 이름이라 이미 있으면 할 일이 없다). 처음 정한 뒤 **바꾸지 않는다**(바꾸면 탈퇴한 아이디의 해시가 맞지 않아 재사용 금지가 조용히 풀린다). 아이디를 안 켠 앱은 할 일이 없다 | **기동 실패**(보호 환경): `skeleton.account.login-id.enabled=true but skeleton.account.blocks.secret is empty … (env <P>_ACCOUNT_BLOCKS_SECRET, declared under secrets:)`. 재가입 차단 줄과 달리 경고가 아니다 — 비밀이 JWT 비밀에서 파생되면 JWT 비밀을 돌릴 때 탈퇴한 아이디가 다시 풀려 "재사용 금지"가 말뿐이 되기 때문이다 (`AccountDeployGuard`, 컨테이너로는 `scripts/test-deploy-contract.sh` D 단계가 "빼면 이름을 말하며 실패" 를 본다) |

- 위 줄 모두 `deploy/app.yaml` 의 `secrets:` 에 이미 들어 있다 — 스켈레톤에서 새로 찍은 프로젝트는 할 일이 없고, **옛 선언을 가진 배포가 버전만 올릴 때** 빠뜨리기 쉽다. 쓰지 않는 기능의 줄은 지운다(`new-project.sh` 가 고르지 않은 모듈의 줄을 지운다).
- 같은 이름을 `env:` 와 `secrets:` 에 동시에 쓸 수 없다. 무작위 값으로 충분한 비밀은 `secrets:` 에 이름만 적는다(§7).

## 12. 여러 인스턴스로 올릴 때

같은 DB 에 앱 컨테이너를 둘 이상 올리는 경우다. 아래 중 **홈서버 플랫폼 세션의 실측**이라고 적은 것은 한 DB 에 앱 컨테이너 2개로 돌려 본 결과이고, 나머지는 코드를 읽어 확인한 것이다(실행으로 증명하지 않은 것은 그렇게 적는다). `apps/api`(스타터)는 아래 모듈 일부(작업 큐 · 멱등성 · 알림 · 게시판 · 작성자 프로필)를 갖지 않는다 — 해당 모듈이 있을 때만 읽는다.

### 12.1 마이그레이션

- **Flyway 동시 마이그레이션은 락으로 한 인스턴스만 적용하고**, 다른 쪽은 기다렸다가 "up to date" 로 지나간다 (플랫폼 세션 실측 — 중복 행 0). 직렬화는 Flyway 의 DB 락(PostgreSQL 어드바이저리 락 · MySQL 이름 있는 락)에 기댄다 — 이 레포에는 락 설정이 없다.
- **뒤에 뜬 인스턴스는 마이그레이션이 끝날 때까지 기동이 멈춘다** (같은 실측). 기동 시간 제한이 있는 플랫폼(Cloud Run · ECS)에서 오래 걸리는 마이그레이션은 **배포 전에 따로** 돌린다.
- **이 레포에는 마이그레이션만 돌리는 명령이 없다.** Gradle 작업은 파일을 만드는 `newMigration` 뿐이고(`flywayMigrate` 없음), 앱에 "마이그레이션 후 종료" 모드도 없으며 `Dockerfile` 의 진입점은 `java -jar` 하나다. 방법은 둘이다: ① **한 인스턴스를 먼저 띄워 `/health` 가 200 이 된 뒤**(= 마이그레이션이 끝난 뒤) 나머지를 올린다 — 앱 기동이 곧 마이그레이션이다. ② Flyway CLI · 컨테이너로 같은 `db/migration/<vendor>` 폴더(앱 + 모듈의 폴더가 합쳐진 것은 앱 jar 안에 있다)를 `out-of-order=true` 로 적용한다 — 이 구성은 레포가 제공하지 않으므로 직접 만든다.

### 12.2 데이터베이스가 직렬화하는 것

- **작업 큐(`job-queue-jdbc`)**: 클레임이 `FOR UPDATE SKIP LOCKED` 로 한 트랜잭션에서 `PENDING → RUNNING` 이라 두 워커가 같은 작업을 동시에 잡지 못한다. 끝내기 · 재시도 · 죽이기 갱신은 `id` + `status='RUNNING'` + `locked_by` + `attempts` 가 모두 맞을 때만 적용되어, 임대가 풀려 다시 클레임된(시도가 오른) 작업을 옛 워커가 늦게 끝내려 해도 0행이다. 플랫폼 세션 실측: 같은 (작업, 시도) 를 두 인스턴스가 처리한 경우 0건. **핸들러는 멱등이어야 한다** — 한 번 이상 실행될 수 있다(재시도 · 오래된 임대 회수 `stale-lock-timeout` 10분). 한 인스턴스에서 워커만 끄려면 `skeleton.job-queue.worker-enabled=false`.
- **첫 작성자 프로필(`author-profile`)**: 계정당 첫 프로필은 `primary_of`(계정 id, 첫 프로필만) 유니크 제약과 insert-ignore 로 하나다 (플랫폼 세션 실측: 계정당 1개). 기동 때의 옛 글 이어받기(`adopt-on-startup`)는 **모든 인스턴스가 임대 없이** 돈다 — 갱신이 `author_ref is null` 조건이라 겹쳐도 같은 결과가 되도록 쓰였다(코드 주석의 근거; 동시 실행 시험은 없다).
- **계정 유지보수 임대(`account_locks`)**: 만료된 계정 정리(`purge`)·토큰/코드/차단 청소는 `account-jdbc` 의 `account_locks` 행(`name` · `locked_until` · `owner`)으로 **한 번에 한 인스턴스**만 돈다. 정리 틱(`deletion.purge-interval`, 기본 1시간)은 모든 인스턴스에서 돌지만 임대를 못 잡으면 아무것도 하지 않는다. 임대 시간은 10분이고 **갱신이 없다** — 그보다 오래 걸리면 임대가 풀려 다른 인스턴스가 들어올 수 있고, 겹침은 계정 정리의 조건부 선점(`claimErasure`)이 막는다. 소유 토큰이 일치할 때만 해제하므로 늦게 끝난 쪽이 새 보유자의 임대를 풀지 못한다. `account-jdbc` 가 없으면 임대는 프로세스 안 메모리(인스턴스 안에서만 유효)다. `job-queue-jdbc` 가 있으면 틱 대신 디스패치 임대를 잡은 인스턴스만 `account-purge` 작업을 넣는다.
- **세션(`auth-session-jdbc`)**: 세션 행이 DB 라 인스턴스가 공유한다. 메모리 세션 저장소는 보호 환경에서 기동 실패(`AuthSessionDeployGuard`). JWT 는 무상태이지만 HS256 비밀이라 **모든 인스턴스가 같은 `JWT_SECRET`** 이어야 한다. 끝난 세션 행 청소는 모든 인스턴스가 임대 없이 돌린다(삭제는 멱등).

### 12.3 인스턴스마다 따로인 것 (메모리)

- **속도 제한 저장소**: 기본은 인스턴스별 메모리다. `RateLimitStore` 빈이 있으면(예: `redis-rate-limit`) `account` · `auth-session` · `board` 가 그것을 쓰고, 없으면 각자 인스턴스별 메모리 저장소로 돌아간다 → **한도가 인스턴스 수만큼 느슨해진다.** 인스턴스별로 따로 세는 것: 웹 정책 속도 제한(`skeleton.web.rate-limit`, 기본 꺼짐) · 계정의 로그인 · 가입 · 확인 · 재전송 · 비밀번호 재설정 · 매직 링크 · 비밀번호/이메일 변경 · 닉네임 변경 · 소셜 연결/해제 · 다시 인증 한도(IP별 · 주소별 · 계정별) · 세션 새로고침 회전 한도 · 게시판 쓰기 한도(켰을 때). 인스턴스와 무관하게 DB 로 세는 것: 작성자 프로필 만들기 한도(`countCreatedSince`) · 동의 기록 일일 한도(`legal`). 클라이언트 IP 가 키라 `skeleton.web.client-ip.mode` 가 맞아야 한다(§3). 보호 환경(stage · prod)에서 공유 저장소가 없으면 기동 때 경고가 나온다(`rate-limit` 가드 = 켠 웹 속도 제한, `account` 가드 = 계정 한도) — 막지는 않는다(인스턴스 한 대면 맞는 구성이다).
- **멱등성 저장소(`idempotency`)**: 기본 `InMemoryIdempotencyStore` 는 인스턴스별이다 — 같은 `Idempotency-Key` 가 **다른 인스턴스**로 가면 재생되지 않고 다시 실행된다. 그래서 stage · prod 에서 인메모리 저장소로 서면 기동 실패다(`IdempotencyDeployGuard`): `idempotency-jdbc` 를 넣거나(DB 한 표, 만료 줄은 한 시간마다 청소) 앱이 `IdempotencyStore` 빈을 둔다.
- **알림 실시간 전달(`notification` · `notification-sse`)**: SSE 연결(`SseEmitter`)과 기본 브로커(`InMemoryNotificationBroker`)의 구독자는 JVM 메모리다 — **A 인스턴스에서 발행한 알림은 B 인스턴스에 연결된 SSE 구독자에게 닿지 않는다.** `notification-jdbc` 는 받은편지함(DB)만 공유하고 실시간 전달은 잇지 않는다(그래서 새로고침 · 목록 조회에는 보인다). 여러 인스턴스에서 실시간이 필요하면 앱이 `NotificationBroker` 를 대체한다 (로드밸런서의 고정 세션으로 같은 인스턴스에 붙이면 발행 위치도 같아야 한다). 재접속 시 놓친 알림을 SSE 로 되돌려 주는 경로는 코드에서 확인하지 못했다.
- **캐시**: 모듈에 앱 내부 캐시(`@Cacheable` · Caffeine)는 없다. `redis-cache` 를 쓰면 Redis 라 공유된다.
- **스케줄러**: `@Scheduled` 는 모듈에 없다. 정기 작업은 위의 정리 틱 · 세션 청소 · 작업 큐 워커 폴링(+ `job-retention` 을 켰을 때)이고 모두 **인스턴스마다 돈다** — 중복이 안전하도록 임대 · 멱등 삭제로 쓰였다. `modules/scheduler` 의 기본 락 매니저는 아무것도 잠그지 않아(`Noop`) `@SkeletonScheduled` 작업은 인스턴스마다 다 돈다 — 여러 인스턴스용 락 매니저 구현(예: Redis)은 이 레포에 없으므로 앱이 `SkeletonScheduledLockManager` 를 구현한다.
- **경보 중복 억제(`alert`)**: 기본 `InMemoryAlertStore` 라 같은 경보가 인스턴스마다 한 번씩 나갈 수 있다 — `alert-jdbc` 가 DB 로 공유한다.

### 12.4 배포 가드가 이미 막는 것 · 막지 않는 것

보호 환경(`SKELETON_ENV=stage|prod` 또는 보호 프로필)에서 **기동 실패**: 메모리 계정 저장소 · 메모리 일회용 토큰 저장소 · 메모리 가입 코드 저장소(`account` 가드 — "여러 인스턴스에서 공유되지 않는다" 를 이유로 적는다) · 메모리 세션 저장소(`auth-session` 가드). **막지 않는 것**: 메모리 `RateLimitStore` · 메모리 계정 유지보수 임대 · 메모리 `IdempotencyStore` · `NotificationBroker` · `AlertStore` — 위 12.3 을 읽고 직접 정한다.

