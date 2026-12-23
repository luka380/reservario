plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":contracts"))
    api(project(":platform:security"))
    api(project(":platform:grpc"))
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation(libs.slf4j.api)
    implementation(libs.coroutines.core)

    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.logback.classic)
}
