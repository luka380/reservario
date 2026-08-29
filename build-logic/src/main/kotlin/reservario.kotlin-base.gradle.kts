plugins {
    id("org.jetbrains.kotlin.jvm")
    id("io.gitlab.arturbosch.detekt")
    id("org.jlleitschuh.gradle.ktlint")
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict")
    }
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    basePath = rootProject.projectDir.absolutePath
}

ktlint {
    version.set("1.6.0")
    filter {
        // Generated protobuf/gRPC sources are not ours to format.
        exclude { it.file.path.contains("/generated/") }
    }
}

dependencies {
    add("testImplementation", kotlin("test"))
}

tasks.withType<Test>().configureEach {
    testLogging { events("passed", "skipped", "failed") }
}

// `test` is the fast suite and must stay runnable without Docker; `integrationTest` runs
// exactly the Testcontainers-backed tests, which are tagged.
tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("integration") }
}

val integrationTest =
    tasks.register<Test>("integrationTest") {
        description = "Runs Testcontainers-backed tests. Requires a running Docker daemon."
        group = "verification"
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        useJUnitPlatform { includeTags("integration") }
        shouldRunAfter(tasks.named("test"))

        // Docker Engine 29 refuses API versions below 1.40, while the docker-java bundled with
        // Testcontainers 1.21 still negotiates 1.32 — every connection strategy then fails with
        // an opaque HTTP 400 from /info. 1.43 is accepted by every daemon this project targets.
        if (System.getenv("DOCKER_API_VERSION") == null) {
            environment("DOCKER_API_VERSION", "1.43")
            systemProperty("api.version", "1.43")
        }

        // Docker Desktop on macOS listens on a per-user socket, which Testcontainers only finds
        // when the "default Docker socket" option is enabled — often it is not.
        if (System.getenv("DOCKER_HOST") == null) {
            val userSocket = File(System.getProperty("user.home"), ".docker/run/docker.sock")
            if (userSocket.exists()) {
                environment("DOCKER_HOST", "unix://" + userSocket.absolutePath)
            }
        }
    }

tasks.named("check") { dependsOn(integrationTest) }
