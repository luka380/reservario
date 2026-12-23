plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":contracts"))
    api(project(":platform:messaging"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation(libs.logback.classic)
}
