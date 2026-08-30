plugins {
    id("reservario.spring-service")
}

dependencies {
    implementation(project(":contracts"))
    implementation(project(":platform:core"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))
    implementation(project(":platform:messaging"))

    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation(libs.spring.kafka)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgres)
    runtimeOnly(libs.postgresql)
    implementation(libs.grpc.netty.shaded)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation(libs.grpc.inprocess)
}

// No application class yet: the service's gRPC surface and wiring land in the next slice of
// Phase 4. The domain, schema and booking transaction below it are complete and tested.
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    enabled = false
}
tasks.named<Jar>("jar") {
    enabled = true
}
