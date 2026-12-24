plugins {
    `java-test-fixtures`   // 시험 도우미(RegexBlowupGuard)를 다른 모듈의 시험이 다시 쓴다 — main 에는 없다 (src/testFixtures)
}

dependencies {
    testFixturesApi("org.jetbrains.kotlin:kotlin-test-junit5")

    implementation("org.springdoc:springdoc-openapi-starter-webmvc-api:3.0.3")
    implementation("org.springframework:spring-tx")   // JobWake.requestAfterCommit — 커밋 뒤 깨우기
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("tools.jackson.module:jackson-module-kotlin")
    // CRaC 체크포인트 직전 예열(common/crac). 실행 클래스패스에는 앱의 -Pcrac 빌드만 올린다(루트 build.gradle.kts) — 일반 시험 클래스패스에 org.crac 를 올리지 않는다
    compileOnly("org.crac:crac")
    compileOnly("org.springframework:spring-test")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // ModuleRegistrationRulesTest 가 모든 모듈의 main 소스를 훑는다 — 다른 모듈 소스가 바뀌면 이 테스트도 다시 돈다
    systemProperty("skeleton.repoRoot", rootDir.absolutePath)
    inputs.files(fileTree(rootDir) {
        include("modules/*/src/main/**/*.kt", "modules/*/src/main/resources/**/*.sql", "modules/*/build.gradle.kts", "settings.gradle.kts")
        exclude("**/build/**")
    })
    // ModuleDocumentationTest 는 docs/modules/<module>.md 를 코드와 맞춰 본다
    inputs.files(fileTree(rootDir.resolve("docs/modules")))
    // ConfigPrefixDocumentationTest 는 문서의 접두사 표를 코드와 맞춰 본다
    inputs.file(rootDir.resolve("docs/minimal-composition.md"))
    inputs.dir(rootDir.resolve("docs/config/modules")).optional()
    // Capabilities*Test 는 capabilities.json 을 모듈 · 앱 · 문서 · 배포 선언과 맞춰 본다
    inputs.files(fileTree(rootDir) {
        include("capabilities.json", "llms.txt", "docs/capabilities*", "docs/new-project-recipe.md", "docs/deploy.md", "scripts/build-capabilities.pl")
        include("apps/*/build.gradle.kts", "apps/*/src/main/**/*.kt")
        exclude("**/build/**")
    })
    // TestContainerRulesTest · TestServerRulesTest 는 모든 앱 · 모듈의 시험 소스 세트를 훑는다
    inputs.files(fileTree(rootDir) {
        include("modules/*/src/test/**/*.kt", "modules/*/src/*Test/**/*.kt", "apps/*/src/test/**/*.kt", "apps/*/src/*Test/**/*.kt")
        exclude("**/build/**")
    })
    // CapabilitiesCatalogTest 는 형제 레포가 옆에 있으면 그 카탈로그와도 맞춘다
    inputs.files(rootDir.resolve("../react-skeleton/capabilities.json"), rootDir.resolve("../react-skeleton/docs/new-project-recipe.md"))
    // Capabilities*Test 의 스크립트 목록, PostDeployCheckScriptTest, DeployImageLocaleTest
    inputs.files(fileTree(rootDir) {
        include("scripts/**", "Dockerfile*", "deploy/**", ".github/workflows/**")
        exclude("**/build/**")
    })
}
