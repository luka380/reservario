plugins {
    id("reservario.kotlin-base")
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.springframework.boot")
    id("io.spring.dependency-management")
}

dependencies {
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
