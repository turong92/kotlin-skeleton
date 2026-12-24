dependencies {
    implementation(project(":modules:platform"))

    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.springframework.boot:spring-boot-jdbc")
    compileOnly("org.springframework.boot:spring-boot-starter-webmvc")   // isolation(503 · 읽기 전용 GET) — 웹 앱에만 있으면 된다

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")

    testImplementation("org.assertj:assertj-core")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.springframework.boot:spring-boot-autoconfigure")
    testImplementation("org.springframework.boot:spring-boot-health")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // WritingGetMarkTest 가 다른 모듈의 컨트롤러 소스를 읽는다
    inputs.files(fileTree(rootDir) {
        include("modules/*/src/main/**/web/*Controller.kt")
        exclude("**/build/**")
    })
}
