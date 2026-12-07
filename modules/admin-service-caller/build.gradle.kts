dependencies {
    api(project(":modules:platform"))   // OperatorAccess · OperatorRef 가 이 모듈의 공개 API 에 나온다
    api(project(":modules:auth"))       // AuthPrincipalAuthentication · NonInteractiveAuthentication — 앱의 문(재동의 등)이 이 표지를 읽는다

    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
