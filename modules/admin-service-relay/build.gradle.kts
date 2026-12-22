dependencies {
    api(project(":modules:platform"))   // OperatorAccess · OperatorAuditLog 가 이 모듈의 공개 API 에 나온다
    api("org.springframework.security:spring-security-core")   // handle(Authentication)
    api("org.springframework.boot:spring-boot-starter-webmvc")   // handle 이 HttpServletRequest 를 받고 ResponseEntity 를 돌려준다

    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
