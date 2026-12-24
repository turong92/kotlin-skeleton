// 샘플 앱 "Notes": 스타터(apps/api)에 모듈 몇 줄과 작은 도메인 하나(notes)만 얹은 실제 제품 모양의 예시 — docs/sample.md.
// 모듈 한 줄 = 기능 하나. 이 앱이 하는 선택(허용 파일 · 폴링 간격 …)은 application.yml 에 있고 모듈 내부는 건드리지 않는다.
plugins {
    id("org.springframework.boot")
}

dependencies {
    // 스타터와 같은 바탕
    implementation(project(":modules:platform"))
    implementation(project(":modules:auth"))
    implementation(project(":modules:account-jdbc"))       // 진짜 계정: 가입 · 이메일 확인 · 재설정 · 삭제 (+ account). 시드 계정은 application-local.yml
    implementation(project(":modules:account-password"))   // 이메일 + 비밀번호 가입 · 확인 · 찾기 · 재설정 · 변경 (+ account). 소셜 · 링크만 쓰는 앱은 auth-password 와 같이 뺀다
    implementation(project(":modules:auth-password"))      // 비밀번호 로그인 POST /api/v1/auth/login (+ auth). 소셜 · 링크만 쓰는 앱은 이 줄을 뺀다 — auth-password 와 account-password 는 같이 뺀다
    implementation(project(":modules:auth-session-jdbc"))  // 리프레시 토큰 · 세션 목록 (+ auth-session)
    implementation(project(":modules:auth-magic-link"))    // 메일 링크 로그인 — 같은 계정 위의 로그인 수단 하나
    implementation(project(":modules:legal-jdbc"))         // 약관 · 개인정보 처리방침 · 마케팅 동의 + 가입 동의 기록 + 재동의 (+ legal). 문서는 src/main/resources/legal/ (지금은 TEMPLATE) — docs/legal.md
    implementation(project(":modules:persistence-jdbc"))
    implementation(project(":modules:db-postgresql"))      // 방언은 정확히 하나
    implementation(project(":modules:migration-flyway"))
    implementation(project(":modules:time"))
    // 이 샘플이 더한 기능 — 한 줄에 하나
    implementation(project(":modules:idempotency"))        // 만들기 두 번 눌러도 한 번 (Idempotency-Key)
    implementation(project(":modules:idempotency-jdbc"))   // 멱등 키를 DB 에 둔다 - 인스턴스가 여럿이어도 같은 키는 한 번만 실행된다 (보호 환경에서는 인메모리 저장소면 기동 실패). docs/modules/idempotency-jdbc.md
    implementation(project(":modules:notification-jdbc"))  // 받은편지함 저장 (+ notification: 계약 · /api/v1/notifications)
    implementation(project(":modules:notification-sse"))   // 실시간 전달 (/api/v1/notifications/sse)
    implementation(project(":modules:storage-s3"))         // 첨부 업로드 (+ storage: /api/v1/storage)
    implementation(project(":modules:storage-image"))      // 올린 이미지의 변환본(thumb · display, EXIF 제거) - 공개 영역 · 리뷰 사진은 원본 대신 변환본을 준다. 켜기 skeleton.storage.image.enabled. docs/modules/storage-image.md
    implementation(project(":modules:storage-image-jdbc")) // 변환 상태 표 + 변환 작업(job-queue) (storage-image 는 저장소를 모른다)
    implementation(project(":modules:storage-image-imageio")) // 변환 엔진 - JVM 의 ImageIO(기본). HEIC/AVIF 입력이 필요하면 storage-image-imgproxy(컨테이너) - 이 앱은 쓰지 않는다
    implementation(project(":modules:video"))              // 영상 올리기 · 재생: 저장소로 직접 멀티파트 올리기 · 이어 올리기 · 일꾼 API · 비공개 재생 출입증 (+ video: /api/v1/videos). 노트의 영상 한 편 - notes/NoteVideoPolicy. 켜기 skeleton.video.enabled, docs/modules/video.md
    implementation(project(":modules:video-jdbc"))         // 영상 저장소 (video 는 저장소를 모른다) - 표 셋 + 후속 작업을 job-queue-jdbc 에 얹는다. 변환은 별도 일꾼(apps/video-worker, 로컬은 compose 의 video 프로필)이 한다
    implementation(project(":modules:scheduler"))          // 비회원 업로드 고아 회수의 주기 작업(@SkeletonScheduled) - storage.web.guest.cleanup
    implementation(project(":modules:job-queue-jdbc"))     // 내보내기 같은 오래 걸리는 일 (재시도 큐)
    implementation(project(":modules:board"))              // 게시판: 글 · 대댓글 · 종류가 있는 반응 (/api/v1/boards). 댓글 알림은 위 notification 이 있어서 켜진다
    implementation(project(":modules:board-jdbc"))         // 게시판 저장소 (board 는 저장소를 모른다)
    implementation(project(":modules:author-profile"))     // 작성자 프로필: 한 계정이 닉네임을 여러 개 만들어 글 · 댓글마다 골라 쓴다 (+ /api/v1/author-profiles). board 가 이것을 보고 공개 작성자 id 를 prf_… 로 낸다 — docs/modules/author-profile.md
    implementation(project(":modules:author-profile-jdbc")) // 프로필 저장소 (author-profile 은 저장소를 모른다)
    implementation(project(":modules:authz"))              // 운영자 역할 관리: 역할 만들기 · 권한 고르기 (/api/v1/admin/roles) — 켜기 skeleton.authz.admin.enabled. 문서 docs/modules/authz.md
    implementation(project(":modules:authz-jdbc"))         // 역할 → 권한 표 (authz 는 저장소를 모른다). 첫 기동에 yml 매핑을 한 번 옮긴다
    implementation(project(":modules:dashboard"))          // 관리자 대시보드: 가입 · 활성 · 순매출 · 결제 · 퍼널 카드를 모아 준다 (/api/v1/admin/dashboard) — 켜기 skeleton.dashboard.admin.enabled. 카드는 account-jdbc · auth-session-jdbc · payment-jdbc 가 기여한다. 문서 docs/modules/dashboard.md
    implementation(project(":modules:dashboard-jdbc"))     // 대시보드 일별 집계 · 화면 설정 표 + 일별 적재 작업 (dashboard 는 저장소를 모른다)
    implementation(project(":modules:dashboard-cloudflare")) // 대시보드의 방문 · 페이지뷰 · 유입 카드 (Cloudflare Web Analytics) — 키(SKELETON_DASHBOARD_CLOUDFLARE_*)가 없으면 그 카드만 비어 있다. 문서 docs/modules/dashboard-cloudflare.md
    implementation(project(":modules:dashboard-ga"))        // 대시보드의 유입 채널 · 캠페인 · 첫 페이지 · 페이지 이동 · 재방문 순위와 현재 방문자 (GA4) — 키(SKELETON_DASHBOARD_GA_*)가 없으면 그 카드만 비어 있다. 문서 docs/modules/dashboard-ga.md
    implementation(project(":modules:auth-social-google")) // 소셜 로그인 — 꺼진 채 시작한다: 제공자마다 SKELETON_AUTH_SOCIAL_PROVIDERS_<X>_ENABLED=true + client id/secret (docs/real-provider-setup.md)
    implementation(project(":modules:auth-social-kakao"))
    implementation(project(":modules:auth-social-naver"))
    implementation(project(":modules:auth-social-oidc"))   // 범용 OpenID Connect (LINE 프리셋 포함)
    implementation(project(":modules:auth-social-x"))      // X(Twitter) OAuth 2.0 + PKCE
    implementation(project(":modules:auth-social-apple"))  // Apple 로그인(iOS 앱) — 꺼진 채 시작한다: SKELETON_AUTH_SOCIAL_APPLE_{CLIENT_ID,TEAM_ID,KEY_ID,PRIVATE_KEY}
    implementation(project(":modules:notification-push"))      // 푸시 알림: 알림이 받는 사람의 기기로도 간다 (+ push: /api/v1/push). 켜기·종류는 application.yml - 문서 docs/modules/notification-push.md
    implementation(project(":modules:notification-push-jdbc")) // 푸시 기기 · 「푸시만 끄기」 저장 + 발송 작업을 job-queue-jdbc 에 얹는다 (notification-push 는 저장소를 모른다)
    implementation(project(":modules:notification-webpush"))   // 웹 푸시(VAPID) 전달 수단 - 브라우저 구독. 키(SKELETON_NOTIFICATION_WEBPUSH_VAPID_*)가 없으면 로컬은 센더가 없고, 보호 환경은 기동 실패. docs/modules/notification-webpush.md
    implementation(project(":modules:notification-fcm"))       // 모바일 푸시(FCM) 전달 수단 - 꺼진 채 시작한다: SKELETON_NOTIFICATION_FCM_ENABLED=true + SKELETON_NOTIFICATION_FCM_CREDENTIALS (docs/real-provider-setup.md)
    implementation(project(":modules:notification-push-legal")) // 광고성 푸시의 동의 어댑터 - legal 동의 기록을 읽는다. 견본은 광고 종류 promo.notes-tips 를 둔다(보내는 화면은 없다). docs/modules/notification-push-legal.md
    implementation(project(":modules:notification-broadcast-jdbc")) // 공지 발송: 서비스 운영자가 전체 · 역할 · 워크스페이스에게 공지를 알림함 + 푸시로 (+ notification-broadcast: /api/v1/admin/broadcasts). 켜기 · 종류는 application.yml - 문서 docs/modules/notification-broadcast.md
    implementation(project(":modules:notification-mail")) // 계정 메일(인증 · 재설정 · 매직 링크). 로컬은 compose mail 프로필(mailpit)이 받는다
    implementation(project(":modules:payment-jdbc"))       // 결제 장부: 주문 · 승인 · 환불 · 웹훅 수신함 (+ payment: /api/v1/payments, 운영자 /api/v1/admin/payments). 상품은 cheer/ 의 PaymentCatalog — docs/sample.md
    implementation(project(":modules:crypto"))             // 구독의 빌링키를 암호화해 저장한다 (payment 가 TextEncryptor 를 쓴다) — 키: SKELETON_CRYPTO_KEYS_MAIN (docs/sample.md)
    implementation(project(":modules:payment-toss"))       // 토스페이먼츠 — 꺼진 채 시작한다: SKELETON_PAYMENT_TOSS_ENABLED=true + 키 둘 (docs/real-provider-setup.md). 안 켜면 결제 화면은 "지금은 결제할 수 없어요"
    implementation(project(":modules:payment-kakaopay"))   // 카카오페이 직접 연동(토스 계약 없이) — 꺼진 채 시작한다: SKELETON_PAYMENT_KAKAOPAY_ENABLED=true + SECRET_KEY · CID · RETURN_URL (docs/real-provider-setup.md). 토스와 함께 켜면 결제 화면에서 고른다
    implementation(project(":modules:payment-naverpay"))   // 네이버페이 직접 연동(토스 계약 없이) — 꺼진 채 시작한다: SKELETON_PAYMENT_NAVERPAY_ENABLED=true + MODE · CLIENT_ID · CLIENT_SECRET · CHAIN_ID · RETURN_URL (docs/real-provider-setup.md). 카카오페이 · 토스와 함께 켜면 결제 화면에서 고른다
    implementation(project(":modules:payment-paddle"))     // Paddle(해외 결제) — 꺼진 채 시작한다: SKELETON_PAYMENT_PADDLE_ENABLED=true + PADDLE_API_KEY · PADDLE_CLIENT_TOKEN · PADDLE_WEBHOOK_SECRET. 세 비밀 중 하나라도 비면 이 결제사만 없다
    implementation(project(":modules:payment-iap"))        // 앱 인앱결제의 서버 HTTP(GET /api/v1/payments/iap/config · POST …/{store}/purchases) - 켜진 채 시작하고 지역 스위치는 IAP_ONLY. 상품 지도 = 응원 cheer-3000 + 광고 제거(비소모성) ads-removal + 월 구독 standard (application.yml). docs/modules/payment-iap.md
    implementation(project(":modules:payment-appstore"))    // App Store 구매 확인 + 서버 알림 V2 - 꺼진 채 시작한다: SKELETON_PAYMENT_APPSTORE_ENABLED=true + PRIVATE_KEY · ISSUER_ID · KEY_ID · BUNDLE_ID · APP_APPLE_ID. 하나라도 비면 이 스토어만 없다(GET /iap/config 의 store 가 null)
    implementation(project(":modules:payment-googleplay"))  // Google Play 구매 확인 + 실시간 개발자 알림 - 꺼진 채 시작한다: SKELETON_PAYMENT_GOOGLEPLAY_ENABLED=true + SERVICE_ACCOUNT · PACKAGE_NAME · PUBSUB_AUDIENCE · PUBSUB_SERVICE_ACCOUNT_EMAIL
    implementation(project(":modules:auth-web-handoff"))    // 앱 -> 웹 한 번 쓰는 자동 로그인 코드(POST /api/v1/auth/web-handoff/redeem) - 채널이 IAP_ONLY 면 코드를 내는 쪽(web-checkout-link)이 404 라 쓰이지 않는다. docs/modules/auth-web-handoff.md
    implementation(project(":modules:reward-jdbc"))        // 보상 지급의 허리: 이벤트가 기록한 지급 건을 일꾼이 지급기(쿠폰 · 포인트)로 준다 (+ reward: /api/v1/admin/reward-grants) - docs/modules/reward.md
    implementation(project(":modules:catalog-jdbc"))        // 상품 · 가격 표(월 · 연 · 통화별)와 결제 계약 구현 - docs/modules/catalog.md
    implementation(project(":modules:coupon-jdbc"))        // 쿠폰: 단계 목록 정의 · 쿠폰함 · 공용 코드, 결제 할인 수단 (+ coupon: /api/v1/coupons) - docs/modules/coupon.md
    implementation(project(":modules:badge-jdbc"))         // 배지: 정의 · 수여/회수 · 내 배지 · 프로필 배지(비로그인 공개), 보상 지급기 `badge` (+ badge: /api/v1/badges). 노트 개수 업적 - notes/NoteService, docs/modules/badge.md
    implementation(project(":modules:point-jdbc"))         // 포인트: 적립 · 차감 · 소멸 (+ point: /api/v1/points) - docs/modules/point.md
    implementation(project(":modules:campaign-jdbc"))      // 이벤트: 출석 · 친구초대 (+ campaign: /api/v1/campaigns). 첫 응원 결제가 초대자 보상을 연다 - cheer/CheerOrderListener, docs/modules/campaign.md
    implementation(project(":modules:review-jdbc"))        // 리뷰 · 평점: 상품(`catalog`) 리뷰 - 산 사람만 쓴다(결제 리스너가 구매 신호), 비로그인 읽기, 사진, 운영 큐 · 답글 (+ review: /api/v1/reviews). 보상 - reviews/ReviewRewards, 구매 신호 - orders/SampleOrderListener, docs/modules/review.md
    implementation(project(":modules:search-jdbc"))        // 전문 검색 (한국어 2글자 조각, PostgreSQL tsvector) (+ search: /api/v1/search). 노트(notes/NoteService)와 catalog 상품이 색인에 들어온다 - 검색은 로그인만, 운영 경로(재색인)는 켠다. docs/modules/search.md
    implementation(project(":modules:alert-jdbc"))         // 주인 경보 (+ alert) — 5xx 몰림 · 죽은 작업을 Discord 웹훅으로. 웹훅 주소가 없으면 아무것도 안 보낸다
    implementation(project(":modules:workspace"))          // 워크스페이스(팀): 역할 · slug · 멤버 · 메일 링크 초대 · 운영자 읽기 (+ workspace: /api/v1/workspaces). 노트가 헤더 X-Workspace-Id 로 팀 노트가 된다 - 좌석 상한은 workspace/SubscriptionSeatPolicy, docs/modules/workspace.md
    implementation(project(":modules:workspace-jdbc"))     // 워크스페이스 저장소 (workspace 는 저장소를 모른다)
    implementation(project(":modules:api-key"))            // API 키: 사용자가 범위 · 만료를 골라 발급(다시 인증)하고, 키로 온 요청은 @ApiKeyScope 표시한 노트 경로에만 닿는다 (/api/v1/api-keys, 운영자 /api/v1/admin/api-keys). 범위 선언 - notes/NoteApiKeyScopes, 문서 docs/modules/api-key.md
    implementation(project(":modules:api-key-jdbc"))       // 키 저장소 (api-key 는 저장소를 모른다) - 해시만 저장
    implementation(project(":modules:inquiry"))            // 문의 · 의견 받기: 로그인 없이도 보낼 수 있는 한 줄 폼 (/api/v1/inquiries) — captcha-turnstile 이 있으면 로그인하지 않은 호출의 사람 확인을 그 검증기로, alert 가 있으면 접수 경보. 운영자 경로(/api/v1/admin/inquiries)는 켠다
    implementation(project(":modules:inquiry-jdbc"))       // 문의 저장소 (inquiry 는 저장소를 모른다)
    implementation(project(":modules:moderation-jdbc"))    // 신고 · 자동 숨김과 그 저장소: 게시판 글 · 댓글을 신고한다 (/api/v1/reports, 운영자 /api/v1/admin/moderation)
    implementation(project(":modules:user-block-jdbc"))    // 사용자 차단과 그 저장소: 차단한 작성자의 글 · 댓글이 내 게시판에서 빠진다 (/api/v1/blocks)
    implementation(project(":modules:auth-mfa"))           // 2단계 인증(TOTP): 로그인 뒤 인증 앱의 6자리 코드 (/api/v1/auth/mfa, 운영자 해제 /api/v1/admin/mfa/accounts). 운영자는 필수(OPERATORS) - 등록 전엔 다른 API 가 403. 암호화 키(crypto) 필요 - 문서 docs/modules/auth-mfa.md
    implementation(project(":modules:auth-mfa-jdbc"))      // 2단계 저장소 (auth-mfa 는 저장소를 모른다) - 비밀은 암호화 봉투, 복구 코드는 해시만
    implementation(project(":modules:booking-jdbc"))       // 예약(좌석 지정 · 선착순): 풀 · 배치도 · 자리 잡기 · 보류 시간 자동 반환 · 결제 확정 · 늦은 결제 자동 환불 (+ booking: /api/v1/booking, 운영자 /api/v1/admin/booking). 상품 분기 - catalog/SampleCatalog · orders/SampleOrderListener, 씨앗 - booking/BookingSeed, docs/modules/booking.md
    implementation(project(":modules:waiting-room-jdbc"))  // 대기열: 로그인한 사람만 줄 서고 입장권이 있어야 자리를 잡는다 (+ waiting-room: /api/v1/waiting-rooms). 예약 풀이 대기실 id 를 달면 booking 이 입장권을 검사한다. docs/modules/waiting-room.md
    implementation(project(":modules:redis-core"))         // 여러 대일 때 배치도 사건을 Redis pub/sub 로 잇는다 (booking 이 저절로 쓴다). Redis 가 없어도 앱은 뜨고 한 대 안의 반영은 그대로다 - 로컬은 docker compose --profile redis

    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // 컨트롤러를 쓰는 데 필요한 것 — 모듈의 implementation 의존은 앱 컴파일에 보이지 않는다: @Valid · Authentication(호출자) · @Operation(OpenAPI)
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.security:spring-security-core")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-api:3.0.3")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")

    developmentOnly("org.springframework.boot:spring-boot-devtools")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation(testFixtures(project(":modules:payment")))   // ScriptedGateway — 결제 통합 시험의 가짜 결제사 (시험 소스에만 있다)
    testImplementation(testFixtures(project(":modules:payment-appstore")))     // 가짜 App Store 서버 · 시험용 인증서 체인 - 앱 인앱결제 통합 시험
    testImplementation(testFixtures(project(":modules:payment-googleplay")))   // 가짜 Google Play 서버 · 시험용 OIDC 키
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    // MigrationUpgrade 시험: MySQL 마이그레이션도 같은 방식으로 올려 본다 (앱 자체는 PostgreSQL — modules:db-mysql 은 끌어오지 않는다)
    testImplementation("org.testcontainers:testcontainers-mysql")
    testImplementation("org.flywaydb:flyway-mysql")
    testRuntimeOnly("com.mysql:mysql-connector-j")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // MigrationUpgrade 시험이 잠금 파일과 두 방언의 마이그레이션 파일을 레포에서 직접 읽는다
    inputs.files(rootDir.resolve("migrations.lock"), fileTree(rootDir) {
        include("modules/*/src/main/resources/db/migration/**", "apps/*/src/main/resources/db/migration/**")
    })
}
