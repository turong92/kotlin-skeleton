dependencies {
    api(project(":modules:platform"))   // OperatorAccess · OperatorRef
    api(project(":modules:auth"))       // AuthPrincipalAuthentication · NonInteractiveAuthentication

    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.security:spring-security-oauth2-jose")   // Access 토큰(RS256) · 팀 공개키(JWKS)
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
