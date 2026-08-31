// Each service adds its own web stack: spring-boot-starter-web for the blocking services,
// spring-boot-starter-webflux for the gateway. Even a gRPC-only service needs one of them —
// it is where health, readiness and metrics live, and without an HTTP port there is no
// non-daemon thread to keep the process alive.
plugins {
    id("reservario.kotlin-base")
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.springframework.boot")
}

dependencies {
    add("implementation", platform("org.springframework.boot:spring-boot-dependencies:3.5.3"))
    add("implementation", "org.springframework.boot:spring-boot-starter")
    add("implementation", "org.springframework.boot:spring-boot-starter-actuator")
    add("implementation", "io.micrometer:micrometer-registry-prometheus")
    add("implementation", "io.github.oshai:kotlin-logging-jvm:7.0.7")
    add("implementation", "net.logstash.logback:logstash-logback-encoder:8.0")
    add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("app.jar")
}
