plugins {
    id("reservario.spring-service")
}

// No application class yet — Phase 2 onwards enables this per service.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    enabled = false
}
tasks.named<Jar>("jar") {
    enabled = true
}
