// Each service adds its own web stack: spring-boot-starter-webmvc for the blocking services,
// spring-boot-starter-webflux for the gateway. Even a gRPC-only service needs one of them —
// it is where health, readiness and metrics live, and without an HTTP port there is no
// non-daemon thread to keep the process alive.
plugins {
    id("reservario.kotlin-base")
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.springframework.boot")
}

// Precompiled script plugins get no `libs` accessor of their own.
val catalog = the<VersionCatalogsExtension>().named("libs")

dependencies {
    add("implementation", platform(catalog.findLibrary("spring-boot-bom").get()))
    add("implementation", "org.springframework.boot:spring-boot-starter")
    add("implementation", "org.springframework.boot:spring-boot-starter-actuator")
    add("implementation", "io.micrometer:micrometer-registry-prometheus")
    add("runtimeOnly", catalog.findLibrary("logstash-encoder").get())
    add("testImplementation", "org.springframework.boot:spring-boot-starter-test")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("app.jar")
}
