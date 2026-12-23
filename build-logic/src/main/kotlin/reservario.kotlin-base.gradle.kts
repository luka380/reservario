plugins {
    id("org.jetbrains.kotlin.jvm")
    id("io.gitlab.arturbosch.detekt")
    id("org.jlleitschuh.gradle.ktlint")
}

// Precompiled script plugins get no `libs` accessor of their own.
val catalog = the<VersionCatalogsExtension>().named("libs")

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(catalog.findVersion("java").get().requiredVersion.toInt())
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
    version.set(catalog.findVersion("ktlint").get().requiredVersion)
    filter {
        // Generated protobuf/gRPC sources are not ours to format.
        exclude { it.file.path.contains("/generated/") }
    }
}

dependencies {
    add("testImplementation", kotlin("test"))
    // Only where something already brings them in.
    constraints {
        add("implementation", catalog.findLibrary("lz4").get())
        add("implementation", catalog.findLibrary("snappy").get())
    }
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
