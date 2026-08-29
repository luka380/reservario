plugins {
    id("reservario.kotlin-base")
}

dependencies {
    add("testImplementation", platform("org.testcontainers:testcontainers-bom:1.21.3"))
    add("testImplementation", "org.testcontainers:junit-jupiter")
    add("testImplementation", "io.mockk:mockk:1.14.3")
}

// Unit tests exclude anything tagged 'integration'; integrationTest runs exactly those.
tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("integration") }
}

val integrationTest = tasks.register<Test>("integrationTest") {
    description = "Runs Testcontainers-backed tests. Requires a running Docker daemon."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    shouldRunAfter(tasks.named("test"))
}

tasks.named("check") { dependsOn(integrationTest) }
