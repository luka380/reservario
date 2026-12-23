plugins {
    id("reservario.spring-service")
}

dependencies {
    implementation(project(":contracts"))
    implementation(project(":platform:core"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))

    // Reactive all the way through: the gateway does nothing but wait on other services and
    // hold SSE connections open, which is exactly what a small event-loop pool is for.
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.springframework.boot:spring-boot-starter-data-redis-reactive")
    implementation(libs.coroutines.reactor)
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation(libs.grpc.netty.shaded)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.grpc.inprocess)
    testImplementation("org.springframework.boot:spring-boot-starter-webflux-test")
    testImplementation("io.projectreactor:reactor-test")
}

tasks.withType<Test>().configureEach {
    // TranslationsTest reads what the services say to people from their sources.
    inputs
        .files(rootProject.fileTree(rootDir) { include("services/*/src/main/kotlin/**", "platform/*/src/main/kotlin/**") })
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
