plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":contracts"))
    api(project(":platform:messaging"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation(libs.slf4j.api)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation(libs.logback.classic)
}
