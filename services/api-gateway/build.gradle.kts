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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor:1.10.2")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation(libs.spring.kafka)
    implementation(libs.grpc.netty.shaded)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.grpc.inprocess)
    testImplementation("io.projectreactor:reactor-test")
}
