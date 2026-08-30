plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":platform:core"))
    api(platform(libs.grpc.bom))
    api(libs.grpc.stub)
    api(libs.grpc.kotlin.stub)
    api("io.grpc:grpc-services")
    api("org.springframework:spring-context")
    implementation("org.slf4j:slf4j-api:2.0.17")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")

    testImplementation(project(":contracts"))
    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.grpc.testing)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("ch.qos.logback:logback-classic:1.5.18")
}
