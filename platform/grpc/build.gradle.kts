plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":platform:core"))
    api(platform(libs.grpc.bom))
    api(libs.grpc.stub)
    api(libs.grpc.kotlin.stub)
    api(libs.grpc.services)
    api("org.springframework:spring-context")
    implementation("org.springframework:spring-tx")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation(libs.slf4j.api)
    implementation(libs.coroutines.core)

    testImplementation(testFixtures(project(":contracts")))
    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.logback.classic)
}
