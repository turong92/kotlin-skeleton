dependencies {
    // JDBC 읽기는 선택 — `inquiry` 가 모델 타입 때문에 이 모듈을 끌어오므로, 저장소 없이 쓰는 앱에 jdbc 를 얹지 않는다(`inquiry` 의 noOptionalTest 가 없는 쪽을 증명).
    // 읽기만 쓰는 앱은 db-* 모듈 하나를 이미 갖고 있고 그것이 persistence-jdbc 를 데려온다
    compileOnly(project(":modules:persistence-jdbc"))   // SqlDialect
    compileOnly("org.springframework:spring-jdbc")

    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation(project(":modules:persistence-jdbc"))   // compileOnly 는 시험 클래스패스에 실리지 않는다 — JDBC 읽기 시험이 SqlDialect 를 쓴다
    testImplementation("org.springframework:spring-jdbc")
    testImplementation("org.springframework.boot:spring-boot-test")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
