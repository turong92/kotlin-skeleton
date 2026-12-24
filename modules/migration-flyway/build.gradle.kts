// 마이그레이션 Flyway 구현: 옵트인 로컬 clean 전략, V<UTC 14자리> 이름 규칙 검사. 가드 · 설정은 공통 migration 모듈. Flyway 설정값은 바꾸지 않는다 (앱의 선택)
dependencies {
    api(project(":modules:migration"))
    implementation(project(":modules:platform"))   // Project — 프로젝트별 스키마 마이그레이션
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // RepositoryMigrationsTest 가 레포 전체의 db/migration 을 훑는다 — MigrationFileRules 가 건너뛰는 주요 폴더는 입력에서도 뺀다
    systemProperty("skeleton.repoRoot", rootDir.absolutePath)
    inputs.files(fileTree(rootDir) {
        include("**/src/*/resources/db/migration/**")
        exclude("**/build/**", "**/node_modules/**", ".claude/**", "**/.git/**")
    })
    // MigrationLockTest — 동결된 잠금과 그것을 검사하는 도구 (docs/schema-management.md)
    inputs.files(rootDir.resolve("migrations.lock"), rootDir.resolve("scripts/migrations-lock.pl"))
    inputs.file(rootDir.resolve("scripts/migration-risk.pl"))   // MigrationRiskTest
}
