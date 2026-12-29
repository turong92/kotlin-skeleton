# Minimal composition — picking a few modules

Two apps ship with the skeleton:

| App | What it is | Modules |
|---|---|---|
| `apps/api` | the **starter** — the minimal recipe below, built and booted by its own tests | `platform`, `auth`, `account-jdbc`, `account-password`, `auth-password`, `auth-session-jdbc`, `persistence-jdbc`, `db-postgresql`, `migration-flyway`, `time` |
| `apps/workbench` | the **demo** — every module together, with sample endpoints under `/api/v1/skeleton/**` | all of them |

A real service starts from `apps/api` and keeps only what it needs. This page is the recipe. To stamp a project in one command
(copy, pick modules, rename): `scripts/new-project.sh` — see §5.

Each module has a one-page doc with the same template (dependency line, what comes along, config prefix, default on/off, what it needs to boot,
override points, migrations, frontend counterpart, tests): [`docs/modules/README.md`](modules/README.md).
`modules/platform` `ModuleDocumentationTest` fails the build when a page and the code disagree.

## 1. Start from the starter, add a module = one dependency line

`apps/api/build.gradle.kts` is the recipe:

```kotlin
// apps/<app>/build.gradle.kts
dependencies {
    implementation(project(":modules:platform"))
    implementation(project(":modules:auth"))              // JWT, dev-login, break-glass
    implementation(project(":modules:account-jdbc"))      // real accounts: deletion, admin, sign-in methods (+ account)
    implementation(project(":modules:account-password")) // email + password: sign-up, email verification, reset, change, login throttle (+ account)
    implementation(project(":modules:auth-password"))    // POST /api/v1/auth/login. Social-only or link-only services drop BOTH password modules
    implementation(project(":modules:auth-session-jdbc")) // refresh tokens, session list (+ auth-session)
    implementation(project(":modules:persistence-jdbc"))  // audit timestamps, SqlDialect
    implementation(project(":modules:db-postgresql"))     // exactly one db-* module: driver, Flyway support, SqlDialect
    implementation(project(":modules:migration-flyway"))  // + common migration: clean guard, opt-in local clean, naming check
    implementation(project(":modules:time"))              // viewer zone/locale, ZonedMoment

    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
}
```

Need more? Add the line, and a yml block only if you want to change something (modules ship their defaults):

```kotlin
    implementation(project(":modules:job-queue-jdbc"))    // DB retry queue (no Redis)
    implementation(project(":modules:storage-s3"))        // R2 / S3 — brings :modules:storage along (api dependency)
    implementation(project(":modules:scheduler"))         // annotation-driven jobs (Noop lock by default)
    implementation(project(":modules:notification-sse"))  // brings :modules:notification along
```

```yaml
skeleton:
  storage-s3:
    enabled: true
    bucket: my-bucket
```

Adapter modules expose the contract they implement with `api(project(...))`, so one line is enough:
`payment-toss`/`payment-kakaopay`/`payment-naverpay`/`payment-stripe`/`payment-paddle`/`payment-appstore`/`payment-googleplay`/`payment-jdbc` → `payment`, `notification-jdbc`/`-sse`/`-slack`/`-websocket` → `notification`,
`storage-s3` → `storage`, `auth-social` → `auth`, `auth-social-google`/`-kakao`/`-naver`/`-oidc`/`-x` → `auth-social`,
`redis-lock`/`-cache`/`-rate-limit` → `redis-core`, `board-jdbc` → `board`. You never edit a module to compose it.
`board` alone has no storage — name `board-jdbc` too (`--modules board,board-jdbc`); `board` never depends on its adapter, as `notification` does not on `notification-jdbc`.
`payment` alone is the provider facade with no order ledger and no tables — name `payment-jdbc` too (`--modules payment,payment-jdbc,payment-toss`) for orders, the event history and the delayed jobs (it also needs `job-queue-jdbc`, which it brings).

Keep only the modules you use in `settings.gradle.kts` `include(...)` as well; delete the module directories you
do not include (or leave them — unincluded directories are ignored by Gradle). `apps/workbench` can be deleted once
you no longer need it (the React skeleton's workbench UI is its only client).

**Your app lives in a sub-package of the root** (`dev.sumin.skeleton.app.api`, after the rename `com.acme.shop.app.api`)
so `@SpringBootApplication` scans only your code. Modules are never component-scanned: each registers its
controllers, filters and advice through its `AutoConfiguration` (`META-INF/spring/…AutoConfiguration.imports`), and a
module switched off by `skeleton.<module>.enabled=false` leaves no stray bean behind. Two tests keep it that way:
`modules/platform` `ModuleRegistrationRulesTest` (no `@Component`/`@Configuration` on module `main` classes; MVC handler
markers only when an autoconfiguration `@Bean` registers the class) and `apps/workbench` `ModuleDisabledIntegrationTest`.

What the starter proves: `apps/api` tests boot the context with only these modules — no Redis, Kafka, S3, mail or JPA on
the classpath — serve `GET /api/v1/hello`, log in with the seed user, run the whole account journey (sign up → verify → log in → refresh → change password → sessions → delete) and return the standard 404 `ApiError`.
Mail is the one thing the starter does not carry: add `--modules notification-mail` (and `skeleton.account.mail.link-base-url`) before opening it to users — `DeployGuard` `account` refuses to start a protected env that cannot deliver its links.

## 2. Settings: copy a block, delete a block

The starter's yml carries no module blocks, and neither should yours: modules ship their defaults, so an app yml holds only the
values that differ. `docs/config/modules/<module>.yml` lists **every key with its default and a one-line comment** for each module that has
a prefix — copy the block you need, keep the keys you change. `apps/workbench` ModuleConfigSnippetsTest keeps these files honest (every
key binds to the module's `@ConfigurationProperties`, every value equals the default, no property is missing).

If you started from `apps/workbench` instead, each module owns exactly one configuration prefix: remove the matching block from
`application*.yml`, or reduce the file to what differs from the snippets. Unknown `skeleton.*` keys are ignored by Spring Boot, but
`skeleton.config.validation` (platform) can be configured to require keys, so keep the file honest.

Relaxed binding gives every key an environment variable (`skeleton.redis.key-prefix` → `SKELETON_REDIS_KEY_PREFIX`), so yml placeholders
like `${SKELETON_REDIS_HOST:localhost}` are never needed; only vendor-standard names (`JWT_SECRET`, `AWS_PROFILE`, `STRIPE_SECRET_KEY`)
need an alias. `.env.example` lists the variables per module in commented sections. A test (`modules/platform` `ConfigPrefixDocumentationTest`)
fails when this table and the prefixes found in module code differ.

| 모듈 | 설정 접두사 |
|---|---|
| `async` | `skeleton.async` |
| `async-notification` | `skeleton.async-notification` |
| `alert` | `skeleton.alert` |
| `alert-jdbc` | `skeleton.alert-jdbc` |
| `ads-admob` | `skeleton.ads-admob` |
| `ads-web-rewarded` | `skeleton.ads-web-rewarded` |
| `alert` | wired (logs only); sends nothing until `skeleton.alert.webhook-url` is set | nothing | a Discord-compatible webhook URL, internet |
| `alert-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration, as above) | — |
| `account` | `skeleton.account` |
| `admin-access-cloudflare` | `skeleton.admin-access` |
| `admin-service-caller` | `skeleton.admin-service` |
| `admin-service-relay` | `skeleton.admin-service-relay` |
| `api-key` | `skeleton.api-key` |
| `app-control` | `skeleton.app-control` |
| `moderation` | `skeleton.moderation` |
| `user-block` | `skeleton.user-block` |
| `tagging` | `skeleton.tagging` |
| `follow` | `skeleton.follow` |
| `screening` | `skeleton.screening` |
| `inquiry` | `skeleton.inquiry` |
| `audit-jdbc` | `skeleton.audit` |
| `booking` | `skeleton.booking` |
| `waiting-room` | `skeleton.waiting-room` |
| `video` | `skeleton.video` |
| `video-cloudrun` | `skeleton.video.cloud-run` |
| `auth` | `skeleton.auth` |
| `auth-magic-link` | `skeleton.auth-magic-link` |
| `auth-mfa` | `skeleton.auth-mfa` |
| `auth-session` | `skeleton.auth-session` |
| `auth-social` | `skeleton.auth-social` |
| `auth-social-apple` | `skeleton.auth-social-apple` |
| `auth-social-oidc` | `skeleton.auth-social-oidc` |
| `auth-social-x` | `skeleton.auth-social-x` |
| `auth-web-handoff` | `skeleton.auth-web-handoff` |
| `author-profile` | `skeleton.author-profile` |
| `authz` | `skeleton.authz.admin` |
| `badge` | `skeleton.badge` |
| `workspace` | `skeleton.workspace` |
| `board` | `skeleton.board` |
| `campaign` | `skeleton.campaign` |
| `captcha-turnstile` | `skeleton.captcha-turnstile` |
| `ai` | `skeleton.ai` |
| `ai-gemini` | `skeleton.ai-gemini` |
| `ai-anthropic` | `skeleton.ai-anthropic` |
| `ai-usage-jdbc` | `skeleton.ai-usage` |
| `catalog` | `skeleton.catalog` |
| `config-aws-ssm` | `skeleton.config.aws.ssm` |
| `coupon` | `skeleton.coupon` |
| `crypto` | `skeleton.crypto` |
| `dashboard` | `skeleton.dashboard` |
| `dashboard-cloudflare` | `skeleton.dashboard-cloudflare` |
| `dashboard-ga` | `skeleton.dashboard-ga` |
| `event-kafka` | `skeleton.event-kafka` |
| `legal` | `skeleton.legal` |
| `idempotency` | `skeleton.idempotency` |
| `job-queue-jdbc` | `skeleton.job-queue` |
| `job-queue-wake-cloudtasks` | `skeleton.job-queue-wake-cloudtasks` |
| `migration` | `skeleton.migration` |
| `persistence-jdbc` | `skeleton.persistence-jdbc.isolation` |
| `persistence-jdbc` | `skeleton.persistence-jdbc.startup-wait` |
| `notification` | `skeleton.notification.inbox` |
| `notification` | `skeleton.notification.preferences` |
| `notification` | `skeleton.notification.retention` |
| `notification` | `skeleton.notification.advertising` |
| `notification-push` | `skeleton.notification.push` |
| `notification-broadcast` | `skeleton.notification.broadcast` |
| `notification-scheduled` | `skeleton.notification.scheduled` |
| `notification-mail` | `skeleton.notification-mail` |
| `notification-slack` | `skeleton.notification.slack` |
| `notification-webpush` | `skeleton.notification.webpush` |
| `notification-fcm` | `skeleton.notification.fcm` |
| `notification-sse` | `skeleton.notification.sse` |
| `notification-websocket` | `skeleton.notification-websocket` |
| `payment` | `skeleton.payment` |
| `payment-appstore` | `skeleton.payment-appstore` |
| `payment-danal` | `skeleton.payment-danal` |
| `payment-googleplay` | `skeleton.payment-googleplay` |
| `payment-iap` | `skeleton.payment-iap` |
| `payment-kakaopay` | `skeleton.payment-kakaopay` |
| `payment-naverpay` | `skeleton.payment-naverpay` |
| `payment-paddle` | `skeleton.payment-paddle` |
| `payment-portone` | `skeleton.payment-portone` |
| `payment-portone-v1` | `skeleton.payment-portone-v1` |
| `payment-stripe` | `skeleton.payment-stripe` |
| `payment-toss` | `skeleton.payment-toss` |
| `platform` | `skeleton.authz` |
| `platform` | `skeleton.config.validation` |
| `platform` | `skeleton.crac.warm-up` |
| `platform` | `skeleton.deploy` |
| `platform` | `skeleton.http` |
| `platform` | `skeleton.observability.links` |
| `platform` | `skeleton.openapi` |
| `platform` | `skeleton.redaction` |
| `platform` | `skeleton.web` |
| `point` | `skeleton.point` |
| `redis-cache` | `skeleton.redis-cache` |
| `redis-core` | `skeleton.redis` |
| `redis-lock` | `skeleton.redis-lock` |
| `redis-rate-limit` | `skeleton.redis-rate-limit` |
| `request-routing` | `skeleton.routing` |
| `review` | `skeleton.review` |
| `reward` | `skeleton.reward` |
| `scheduler` | `skeleton.scheduler` |
| `search` | `skeleton.search` |
| `storage` | `skeleton.storage` |
| `storage-image` | `skeleton.storage.image` |
| `storage-image-imgproxy` | `skeleton.storage.image.imgproxy` |
| `storage-image-pdfbox` | `skeleton.storage.image.pdf` |
| `storage-image-ffmpeg` | `skeleton.storage.image.ffmpeg` |
| `storage-s3` | `skeleton.storage-s3` |
| `time` | `skeleton.time` |

## 3. Adding a module turns it on — except when it would not boot

**Rule.** Adding a module turns its capability on with its defaults. The exception is anything that would fail or hang boot without
external infrastructure or required config: that must either **degrade safely** (boot, and fail or fall back at first use) or **stay
off until configured**. A module never needs a yml block just to let the app start, and every infrastructure-dependent module has a
test proving a context with only that module (and its declared dependencies) boots with no configuration and no infrastructure
(`*BootWithoutConfigurationTest`; `ApplicationContextRunner`, no Redis / Kafka / S3 / SMTP running).

| Module | On when added? | Requires to boot | Needed only for its feature |
|---|---|---|---|
| `platform` | yes | nothing | — |
| `auth` | yes | nothing in `local` / `dev` / `test` / no profile; in `prod` / `staging` (`skeleton.auth.protected-profiles`): `skeleton.auth.jwt.secret` ≥ 32 bytes and your own `AuthAccountRepository` bean | — |
| `auth-session` | yes (in-memory sessions) | nothing in `local` / `dev` / `test`; in `prod` / `staging` / `skeleton.env=stage\|prod`: a non-memory `SessionStore` — `auth-session-jdbc` | — |
| `auth-session-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `auth_sessions`, as above) | — |
| `account` | yes (HTTP `/api/v1/account/**`, in-memory store, mail only logged) | nothing in `local` / `dev` / `test`; in protected envs: `account-jdbc`, a mail sender (`notification-mail`) and `skeleton.account.mail.link-base-url` — `DeployGuard` `account` names what is missing | `notification-mail` (mail), `captcha-turnstile` (captcha), `alert` (brute-force alerts), `idempotency`, `auth-social` (social sign-in/linking), `job-queue-jdbc` (purge job) — all optional, all compile-only |
| `account-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `accounts`, as above) | — |
| `account-password` | yes (HTTP sign-up · verification · password reset/change, login throttle + recording; open sign-up) | the `account` conditions; keep it together with `auth-password` (login endpoint) — dropping both removes every password path | — |
| `auth-password` | yes (HTTP `POST /api/v1/auth/login`) | `auth`; keep it together with `account-password` (throttle · recording hooks, sign-up) | — |
| `auth-magic-link` | yes (sign-in closed to unknown addresses) | `account` (declared dependency) | a mail path to deliver the link |
| `auth-social` | yes (no provider until enabled) | nothing | provider keys |
| `auth-social-google` / `-kakao` / `-naver` | off until `skeleton.auth-social.providers.<x>.enabled=true` | nothing | client id / secret |
| `auth-social-oidc` | off until `skeleton.auth-social-oidc.providers.<code>.client-id` is set (LINE: code `line`, preset) | nothing | client id / secret per provider |
| `auth-social-x` | off until `skeleton.auth-social-x.client-id` is set | nothing | client id / secret |
| `auth-social-apple` | off until `skeleton.auth-social-apple.client-id` is set (iOS app only) | nothing | bundle id, team id, key id, `.p8` private key |
| `auth-web-handoff` | off until `enabled=true` | `account` (declared dependency); `auth-session` to close open codes on session revoke | a module that issues codes (`payment-iap`) |
| `async` | yes | nothing | — |
| `async-notification` | yes | `notification` (declared dependency) | — |
| `board` | yes (HTTP `/api/v1/boards`; no board exists until you seed or create one) | a `BoardRepository` · `PostRepository` · `CommentRepository` · `ReactionRepository` set — `board-jdbc` provides it, or write your own; startup fails naming the missing bean | `notification` (comment alerts), `idempotency` (`Idempotency-Key` on create), a `RateLimitStore` (rate limit) — all optional, all compile-only |
| `board-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `board`, as above) | — |
| `author-profile` | yes (HTTP `/api/v1/author-profiles`, login required; adopts old rows at startup) | `account` (declared dependency) and an `AuthorProfileRepository` — `author-profile-jdbc` provides it, or write your own; startup fails naming the missing bean | an `AuthorAdoptionListener` (e.g. `board-jdbc`) for old rows, `idempotency` (`Idempotency-Key` on create; compile-only) |
| `author-profile-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `author_profiles`, as above) | — |
| `legal` | yes (HTTP `/api/v1/legal`; the module's TEMPLATE documents until the app brings its own — stage · prod refuse them) | a `ConsentStore` · `LegalLedger` pair — `legal-jdbc` provides it, or write your own; startup fails naming the missing bean | `spring-security-core` (HTTP + re-consent filter; compile-only) |
| `legal-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `legal`; MySQL with binlog needs `log_bin_trust_function_creators=1` for its triggers) | — |
| `authz` | off until `skeleton.authz.admin.enabled=true` (then HTTP `/api/v1/admin/roles` · `/permissions`; off = 404) | when switched on: an `AuthzRoleStore` — `authz-jdbc` provides it, or write your own; startup fails naming the missing bean. Needs neither `account` (without it `holders` is `null` and role deletion is not guarded) nor Spring Security (without it no routes) | — |
| `authz-jdbc` | yes (replaces the yml role → permission mapping with the table; seeds it once from the yml) | a `DataSource` + one `db-*` module (+ its migration `authz_roles`, as above) | — |
| `dashboard` | off until `skeleton.dashboard.admin.enabled=true` (then HTTP `/api/v1/admin/dashboard`; off = 404) | nothing | cards: add `account-jdbc` · `auth-session-jdbc` · `payment-jdbc` or your own `DashboardMetric` beans |
| `dashboard-jdbc` | yes (daily table + per-account screen settings; turns the daily load job on) | a `DataSource` + one `db-*` module (+ its migration `dashboard`, as above) | — |
| `dashboard-cloudflare` | yes (visits · page views · sources · pages · countries · devices cards; each card says not-connected until the three values are set) | nothing | Cloudflare account id + Web Analytics site tag + API token (Account Analytics Read), internet; past days need `dashboard-jdbc` |
| `dashboard-ga` | yes (channel · campaign · landing page · page flow · new/returning cards from the daily table, live visitors from the Realtime API; each card says not-connected until the property id and key are set) | nothing | GA4 property id + service-account key (Viewer on the property), internet; past days need `dashboard-jdbc` |
| `captcha-turnstile` | off until `enabled=true` + `secret-key` | nothing | Turnstile secret, internet |
| `ai` | wired, but every answer is `DISABLED` until an adapter with a key is present (two adapters: set `skeleton.ai.provider`) | nothing | `ai-gemini` or `ai-anthropic` |
| `ai-gemini` | off until `api-key` + `model` (a key without a model = startup fails) | nothing | Gemini API key, internet |
| `ai-anthropic` | off until `api-key` + `model` (a key without a model = startup fails) | nothing | Anthropic API key, internet |
| `ai-usage-jdbc` | on: counts every AI call; blocks only when a daily limit is set | a `DataSource` + one `db-*` module (+ its migration `ai_usage`, as above) — without a database startup fails | — |
| `config-aws-ssm` | loads only once `paths` are set (dev / staging / prod) or `credential-profile` is set | nothing | AWS credentials when it loads (`fail-fast` decides) |
| `crypto` | beans only when `skeleton.crypto.keys` has a key | nothing | AES keys |
| `db-postgresql` / `db-mysql` | yes — exactly one | a reachable database matching the dialect (`SqlDialectVerifier` names the mismatch) | — |
| `event-kafka` | yes, as a logging sender | nothing | `enabled=true` + a `KafkaOperations` bean + Kafka |
| `idempotency` | yes (in-memory store) | nothing in `local` / `dev` / `test`; in protected envs: `idempotency-jdbc` or your own `IdempotencyStore` — `DeployGuard` `idempotency` fails startup on the in-memory store | — |
| `idempotency-jdbc` | yes (replaces the in-memory store) | a `DataSource` + one `db-*` module (+ its migration `idempotency_keys`) | `scheduler` (hourly purge of expired keys; compile-only) |
| `inquiry` | yes (in-memory store; the human check passes everything until `captcha-turnstile` or an app bean) | `inquiry-jdbc` | `notification-mail` + `job-queue-jdbc` (reply mail, `skeleton.inquiry.reply-mail.enabled`; on without them = startup fails) |
| `inquiry-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `inquiries`, as above) | — |
| `inquiry-read` | yes | to read: a `DataSource` + one `db-*` module, against a database the writing app migrated | — |
| `audit-jdbc` | yes (replaces the do-nothing `OperatorAuditLog`; the read API `/api/v1/admin/audit-logs` is off until `skeleton.audit.admin.enabled=true`; nothing is deleted until `skeleton.audit.retention` is set) | a `DataSource` + one `db-*` module (+ its migration `operator_audit_log`; MySQL with binlog needs `log_bin_trust_function_creators=1` for its triggers) | `scheduler` (daily purge past the keep time; compile-only), `spring-security-core` (the read API) |
| `booking` | wired only once a `BookingStore` exists (then the server API `BookingPools` · `BookingHolds`; HTTP `/api/v1/booking` for a servlet app with Spring Security; the door lets everyone in, the relay stays in this instance) | `booking-jdbc` | `scheduler` (the 1-minute expiry sweep; compile-only), `spring-security-core` (HTTP; compile-only) |
| `booking-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `booking`, as above) | — |
| `waiting-room` | wired only once a `WaitingRoomStore` exists (then the server API `WaitingRooms`; HTTP `/api/v1/waiting-rooms` for a servlet app with Spring Security; no room exists until one is created; in a protected env (stage · prod) the signing keys `skeleton.waiting-room.token.key` must be set) | `waiting-room-jdbc` | `spring-security-core` (HTTP; compile-only) |
| `waiting-room-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `waiting_room`, as above) | — |
| `video` | off until `skeleton.video.enabled=true` (then the upload service, the worker job service, owner-only policy, open quota, cleanup; HTTP `/api/v1/videos` and the worker API `/api/internal/video/...` for a servlet app with Spring Security) | when switched on: a `VideoStore` + `VideoWorkerStore` + `VideoFollowUps` + `VideoTransactions` (`video-jdbc`, which needs `job-queue-jdbc`) — startup fails naming the missing bean; without a `PresignedStorage` (`storage-s3` with a bucket) the whole module stays out instead; the video key prefix must not overlap the upload / public prefixes; a worker token must be issued (operator API) or, locally only, `worker-token-sha256` set | `scheduler` (the 5-minute cleanup and the 1-minute alert check; compile-only), `alert` (the four owner alerts; compile-only), `spring-security-core` (HTTP; compile-only) |
| `video-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `videos`, as above) + `job-queue-jdbc` (the `video.finalize` / `video.wake` follow-ups) | — |
| `video-cloudrun` | off until `skeleton.video.cloud-run.enabled=true` (then a Cloud Run waker with an execution cap, a minimum gap and a failure alert replaces the no-op waker) | when switched on: `project` · `region` · `job` and the service account key (`credentials-json`, an operator secret) plus a `VideoWakeRuns` (`video-jdbc`) — startup fails naming the missing property | `alert` (the `VIDEO_WAKE_FAILED` alert; compile-only) |
| `job-queue-jdbc` | yes | a `DataSource` + one `db-*` module (its `jobs` migration is picked up by `spring.flyway.locations: classpath:db/migration/{vendor}`) | — |
| `json` | yes | nothing | — |
| `migration` / `migration-flyway` | yes | Flyway on the classpath (`spring-boot-starter-flyway`) | — |
| `notification` | yes (in-memory broker) | nothing | — |
| `notification-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration, as above) | — |
| `notification-push` | off until `skeleton.notification.push.enabled=true` + `types` | the `PushDeviceStore` · `PushTypeMuteStore` · `PushTasks` beans — `notification-push-jdbc` provides them, startup fails naming the module | a delivery module (`notification-webpush` · `notification-fcm`) to reach devices |
| `notification-push-jdbc` | yes | a `DataSource` + one `db-*` module + `job-queue-jdbc` enabled (+ its migrations `push_devices` · `push_type_mutes`, as above) | — |
| `notification-broadcast` | off until `skeleton.notification.broadcast.enabled=true` + `types` | the `BroadcastStore` · `BroadcastTasks` beans — `notification-broadcast-jdbc` provides them — plus at least one `AudienceSource` bean (`account` gives `all` · `role`, `workspace` gives `workspace`); startup fails naming what is missing | `notification-push` for push, `skeleton.notification.broadcast.admin.enabled=true` for the operator routes |
| `notification-broadcast-jdbc` | wired only when broadcast is on | a `DataSource` + one `db-*` module + `job-queue-jdbc` enabled (+ its migrations `broadcasts` · `broadcast_channel_stats`, as above) | — |
| `app-control` | off until `skeleton.app-control.enabled=true` (the maintenance filter is then always in front of the security chain, passing everything while maintenance is off) | an `AppControlStore` bean — `app-control-jdbc` provides it; startup fails naming what is missing | `skeleton.app-control.config.enabled=true` for the public `GET /api/v1/app/config`, `admin.enabled=true` for the operator routes |
| `app-control-jdbc` | wired only when app-control is on | a `DataSource` + one `db-*` module (+ its migration `app_control_entries`, as above) | — |
| `moderation` | off until `skeleton.moderation.enabled=true` | a `ModerationStore` + `ModerationTasks` bean — `moderation-jdbc` provides them; startup fails naming what is missing | `skeleton.moderation.admin.enabled=true` for the operator routes |
| `moderation-jdbc` | wired only when moderation is on | a `DataSource` + one `db-*` module + `job-queue-jdbc` enabled (+ its migration `moderation_targets` · `moderation_reports`, as above) | — |
| `user-block` | off until `skeleton.user-block.enabled=true` | a `UserBlockStore` bean — `user-block-jdbc` provides it; startup fails naming what is missing | a `UserContentSource` bean per content kind |
| `user-block-jdbc` | wired only when user-block is on | a `DataSource` + one `db-*` module (+ its migration `user_blocks`, as above) | — |
| `tagging` | off until `skeleton.tagging.enabled=true` | `skeleton.tagging.kinds` (no default) + a `TagStore` bean — `tagging-jdbc` provides it; startup fails naming what is missing | `skeleton.tagging.http.public-endpoint=true` to open the list route |
| `tagging-jdbc` | wired only when tagging is on | a `DataSource` + one `db-*` module (+ its migration `content_tags` · `content_tag_targets`, as above) | — |
| `follow` | off until `skeleton.follow.enabled=true` | `skeleton.follow.max-per-account` (no default) + at least one `FollowTargetSource` bean + a `FollowStore` bean — `follow-jdbc` provides it; startup fails naming what is missing | — |
| `follow-jdbc` | wired only when follow is on | a `DataSource` + one `db-*` module (+ its migration `follows`, as above) | — |
| `screening` | off until `skeleton.screening.enabled=true` | a `ScreeningStore` bean — `screening-jdbc` provides it; startup fails naming what is missing | an `OperatorAccess` for the operator routes (`admin.enabled`) |
| `screening-jdbc` | wired only when screening is on | a `DataSource` + one `db-*` module (+ its migration `screening_terms` · `screening_stats` · `screening_rejections`, as above) | — |
| `notification-scheduled` | off until `skeleton.notification.scheduled.enabled=true` + `type` | the `ScheduledPushStore` bean — `notification-scheduled-jdbc` provides it, startup fails naming the module | `notification-push` (+ `push.types`) to reach devices, `notification-legal` for advertising pushes |
| `notification-scheduled-jdbc` | wired only when scheduled push is on | a `DataSource` + one `db-*` module (+ its migration `scheduled_pushes`, as above) | — |
| `notification-webpush` | off until `skeleton.notification.webpush.enabled=true` | a VAPID key pair (`public-key` · `private-key`) + `subject` — protected environments (`skeleton.env=stage\|prod`) refuse to start without them, with a mismatched pair, or with the sample test key; elsewhere there is just no sender | `notification-push` to feed it |
| `notification-fcm` | off until `skeleton.notification.fcm.enabled=true` | the Firebase service account key (`credentials`, base64 of the JSON) — protected environments (`skeleton.env=stage\|prod`) refuse to start when it is empty or unreadable; elsewhere there is just no sender | `notification-push` to feed it |
| `notification-legal` | off until `skeleton.notification.advertising.types` is set and `legal` is present | `legal` (+ `legal-jdbc`) and a reconfirm-notice store (`notification-jdbc`, or `notification-push-jdbc`) — advertising types without them fail startup naming what is missing; `body-suffix` (the opt-out method) is required too | — |
| `notification-push-legal` | off until push is enabled and advertising types are set (the consent-state path only) | `legal` | `notification-legal` (comes along) |
| `notification-mail` | off until `enabled=true` + `spring.mail.host` + `from` | nothing | an SMTP server; `notification` only to put advertising mails through the advertising gate (optional) |
| `notification-slack` | wired; sends nothing until `enabled=true` + `webhook-url` | nothing | webhook URL, internet |
| `notification-sse` | yes | nothing | — |
| `notification-websocket` | yes (in-process simple broker; the endpoint is open until `authentication.enabled=true`) | a servlet web app | — |
| `ads-admob` | off until `enabled=true` + `ad-units` | a servlet web app + `point` with a ledger (`point-jdbc`) | the AdMob console (server-side verification callback URL), internet (Google key list) |
| `ads-web-rewarded` | off until `enabled=true` (and a `WebRewardStore` — `ads-web-rewarded-jdbc`) | a servlet web app + a `WebRewardStore`; `reward-type` needs that type's `RewardIssuer` (e.g. `point` with a ledger) | — |
| `ads-web-rewarded-jdbc` | yes (provides the `WebRewardStore`; the endpoints stay off until `ads-web-rewarded` is enabled) | a `DataSource` + one `db-*` module (+ its migration `ads_web_rewarded`, as above) | — |
| `payment` | yes (routing only) | nothing | a provider module |
| `payment-jdbc` | yes (turns the `payment` order ledger on) | a `DataSource` + one `db-*` module + `job-queue-jdbc` enabled (+ its migration `payment_ledger`, as above) | a provider module (`payment-toss`) to take money |
| `payment-toss` / `payment-kakaopay` / `payment-naverpay` / `payment-stripe` / `payment-paddle` | off until `enabled=true` | nothing | secret key, internet |
| `payment-appstore` / `payment-googleplay` | off until `enabled=true` | nothing | store keys (see `docs/deploy.md`), internet |
| `payment-iap` | off until `enabled=true` | a ledger with `PaymentStorePurchases` (`payment-jdbc`); no HTTP without it | `payment-appstore` or `payment-googleplay` |
| `persistence-jdbc` | yes (the optional first-connection wait is off) | a `DataSource` + one `db-*` module | — |
| `persistence-jpa` | yes | a `DataSource` + JPA starter | — |
| `persistence-jooq` | yes | a `DataSource` (code generation needs no database) | — |
| `redis-core` | yes | nothing — the connection is lazy | a Redis server at first command |
| `redis-lock` | yes — the Redisson client connects lazily; **startup check is opt-in** (`startup-check.enabled=true`, recommended in production) | nothing | a Redis server at first lock; without it `@DistributedLock` fails loudly |
| `redis-cache` | yes — `FAIL_OPEN`: cache errors are ignored | nothing | a Redis server for hits |
| `redis-rate-limit` | yes — replaces the in-memory store, used only when `skeleton.web.rate-limit.enabled=true`; `FAIL_OPEN` | nothing | a Redis server when rate limiting is on |
| `request-routing` | off until `skeleton.routing.enabled=true` (then the target allowlist, the local-window check and the two permissions; nothing is routed until `services` lists targets) | nothing; a target `url` that is not an http(s) origin stops startup | the window store (`LocalRouteWindowStore`) to open local targets — without it the window stays closed |
| `request-routing-jdbc` | off until `skeleton.routing.enabled=true` (then the JDBC store for the local window) | a `DataSource` + one `db-*` module (+ its migration `routing_local_windows`, as above) | — |
| `review` | yes (services stay off until a `ReviewStore` exists; no target type is open until the app lists one) | `review-jdbc` | — |
| `review-jdbc` | yes | a `DataSource` + one `db-*` module (+ its migration `reviews`, as above) | — |
| `scheduler` | yes (no-op lock, single instance; its own `skeletonTaskScheduler`, replaced by a bean of the same name) | nothing | `redis-lock` for several instances |
| `search` | yes (services stay off until a `SearchEngine` exists) | `search-jdbc` | — |
| `search-jdbc` | yes | a `DataSource` + one `db-*` module + `job-queue-jdbc` enabled (+ its migration `search`, as above) | — |
| `storage` | yes | nothing | — |
| `storage-s3` | yes — no bucket, no `PresignedStorage` bean | nothing | bucket (+ endpoint / keys for R2 · MinIO) |
| `storage-image` | off until `skeleton.storage.image.enabled=true` | `storage-image-jdbc` + an engine (`storage-image-imageio`) — enabling without them fails boot with a message naming the missing module | — |
| `storage-image-jdbc` | yes (stays idle until `storage-image` is enabled) | a `DataSource` + one `db-*` module (+ its migration) | — |
| `storage-image-imageio` | yes (the default engine once `storage-image` is enabled) | nothing | headless AWT; native-image: hints built in, copy the shared libraries next to the executable (docs/native-image.md) |
| `storage-image-imgproxy` | off until enabled | an imgproxy container + its address / signing key | the imgproxy server |
| `storage-image-pdfbox` | off until enabled | nothing | — |
| `storage-image-ffmpeg` | off until enabled | `storage-image` enabled + `storage-s3` + `job-queue-jdbc` — enabling without them fails boot naming the missing bean | the `ffmpeg` executable in the image (8.0+ for animated WebP input) |
| `time` | yes | nothing | — |

What changed to make this true (2026-10-05 audit of every `matchIfMissing = true` and `enabled: false` pairing): `redis-lock` used to
connect to Redis during boot (Redisson eager start + a startup check on by default) — now lazy, with the check opt-in;
`config-aws-ssm` used to fail every `dev` / `staging` / `prod` boot that had the module but no `paths` — now it loads only once configured;
`scheduler` used to back off when any other module defined a `TaskScheduler` (`notification-websocket` defines two), which left its registrar
with an ambiguous injection — it now owns a `skeletonTaskScheduler`. The others (`redis-cache`, `redis-rate-limit`, `storage-s3`,
`notification-websocket`, `event-kafka`) already degrade safely; the workbench yml only restated switches.

## 4. What stays without Redis, Kafka, AWS

| Capability | Default without the optional module | Optional module |
|---|---|---|
| Rate limit (`skeleton.web.rate-limit`) | `InMemoryFixedWindowRateLimitStore` (per instance) | `redis-rate-limit` |
| Idempotency | `InMemoryIdempotencyStore` (per instance) | (Redis store: bring your own `IdempotencyStore`) |
| Scheduler lock | `NoopSkeletonScheduledLockManager` — runs locally, fine for a single instance | `redis-lock` |
| Retry queue | `job-queue-jdbc` — `FOR UPDATE SKIP LOCKED` (PostgreSQL / MySQL), safe with several instances | — |
| Notifications | in-memory broker | `notification-jdbc`, `-sse`, `-websocket`, `-slack`, `-mail` |
| Boards (posts · nested comments · typed reactions) | none — there is no in-memory board | `board` + `board-jdbc` |
| Accounts (sign-up · verification · reset · sessions) | in-memory accounts + log-only mail for local/tests (guarded out of stage · prod) | `account` + `account-jdbc`, `auth-session` + `auth-session-jdbc`, `notification-mail`, `auth-magic-link` |
| Operator roles (create a role, pick its permissions) | the yml mapping `skeleton.authz.roles` (fixed; `platform`) | `authz` + `authz-jdbc` |
| Legal documents · consent records | none — consent records are evidence, there is no in-memory store | `legal` + `legal-jdbc` (in the starter) |
| Events | `event-kafka` off unless enabled | — |

## 5. Start a project: one command

```bash
scripts/new-project.sh <target-dir> <root-package> <config-prefix> <ClassPrefix> \
    [--modules a,b,c] [--db postgresql|mysql] [--with-workbench]

scripts/new-project.sh ~/work/acme com.acme.shop acme Acme --modules job-queue-jdbc,notification-mail,storage-s3,scheduler
scripts/new-project.sh ~/work/acme com.acme.shop acme Acme --db mysql --modules job-queue-jdbc
scripts/new-project.sh ~/work/acme com.acme.shop acme Acme --modules board,board-jdbc
```

Add `--dry-run` to see the chosen modules and why each is in without writing anything. Which modules to choose for a product (decision table, worked examples): `llms.txt` · `docs/capabilities.md` · `docs/new-project-recipe.md`.

It copies the repo (without `build`, `.gradle`, `.kotlin`, `.git`, `.superpowers`, `.claude`, `.env`), keeps `apps/api`, and drops `apps/workbench`
unless `--with-workbench`. Then:

1. **Module set** = the starter's modules + `--modules`, closed over `project(":modules:x")` dependencies read from each module's
   `build.gradle.kts` (`api` · `implementation` · `runtimeOnly`; for example `storage-s3` pulls `storage`, `migration-flyway` pulls
   `migration`). A `compileOnly(project(...))` is followed too — the source must compile — but it stays off the app's runtime classpath
   (`storage-s3` → `crypto`: the script prints `crypto (compile-only for storage-s3, not on its runtime classpath)`). A `testImplementation(project(...))`
   is followed because that module's tests would not compile without it (no module has one today). Every step prints why a module is in.
2. **Unselected modules are removed** everywhere they are referenced: the directory, `docs/config/modules/<m>.yml`, the `settings.gradle.kts` include,
   the root `dbTestModules` set, the `postgresTest` / `mysqlTest` suite of a dialect that is gone (and `src/<suite>/` folders), and the classes the
   starter's "optional integrations are absent" test asserts for modules you did select (`S3Client` for `storage-s3`, `jakarta.mail.Session` for
   `notification-mail`, `RedisTemplate` for `redis-*`, …). `persistence-jooq` generates its *test* classes from its own probe DDL plus the sibling `job-queue-jdbc` / `notification-jdbc` migration folders
   (test input only); Gradle ignores a missing `from` directory, so the code generation simply has no module DDL to add when those modules were not selected.
   The per-module pages `docs/modules/<m>.md` (and their index row) of removed modules are deleted too.
3. **`--modules` names** get one `implementation(project(":modules:<m>"))` line in `apps/api/build.gradle.kts`, and their
   `docs/config/modules/<m>.yml` is appended, commented, to a marked section at the end of `apps/api/.../application.yml` (modules that come
   along through the closure and have a block are appended too). The blocks are appended after the rename so their root key already is your prefix.
4. **`--db mysql`**: `db-postgresql` → `db-mysql` in the module set and `apps/api`, datasource URL (`application.yml`, `.env.example`),
   the compose service (`mysql` becomes the default service, `postgres` goes), the Testcontainers configuration (`MySQLContainer`), and the starter's
   first migration (`db/migration/mysql/`, the `postgresql` folder goes). `--with-workbench` is PostgreSQL-only and refuses `--db mysql`.
5. **Rename**: `scripts/rename-skeleton.sh` runs inside the target and fails on any leftover `skeleton` trace.

Invalid input exits 2 and creates nothing: unknown module (the message lists the valid ones), target exists or lies inside the skeleton repo,
unknown option, `--db` other than `postgresql` / `mysql`, a `db-*` name in `--modules`. The script writes only inside the target and runs on
macOS bash 3.2 and GNU bash. `scripts/test-new-project.sh` tests it (`--quick` runs inside `./gradlew check`; `--full` stamps these compositions —
defaults; `--modules job-queue-jdbc,notification-mail,storage-s3,scheduler`; `--db mysql --modules job-queue-jdbc`;
`--modules persistence-jooq,job-queue-jdbc,notification-jdbc`; `--modules board,board-jdbc`; `--with-sample` — and runs `./gradlew build` in each,
needing Docker; CI: `new-project.yml` runs `--quick` on push/PR, `nightly.yml` runs `--full` once a day).

### Rename only

```bash
scripts/rename-skeleton.sh com.acme.shop acme Acme
./gradlew build
```

Rewrites the root package (`dev.sumin.skeleton` → `com.acme.shop`, also the slash form in resource paths and scripts), config prefix (`skeleton.*` → `acme.*`,
including the YAML root key `skeleton:`), env-var placeholders (`SKELETON_*` → `ACME_*`, `.env.example` too),
class/file names (`Skeleton*` → `Acme*`, bean names `skeleton*` → `acme*`), and name strings (`kotlin-skeleton`
→ `acme` for `spring.application.name`, JWT issuer, Redis key prefix, SSM paths, OpenAPI title; `skeleton-*` →
`acme-*` for thread-name prefixes, the Jackson module, Kafka headers, the AWS profile, `skeleton-jooq-schema.sql`).
It ends with a leftover scan and fails if any `skeleton` trace remains — a build cannot catch a leftover `skeleton:`
YAML root key, which silently disables every `acme.*` setting in that file. The leftover scan also fails on any `skeleton_` table / index / constraint name in SQL or Kotlin (module tables have no prefix — `docs/table-names.md`); the refresh cookie `skeleton_refresh` becomes `acme_refresh`. Left alone on purpose: the sample API paths `/api/v1/skeleton/**` (the react-skeleton
workbench calls them), and `kotlin-skeleton` in Markdown titles. Verified by running the script on a copy of this
repo and building it.
