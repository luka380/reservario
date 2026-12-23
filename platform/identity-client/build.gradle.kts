plugins {
    id("reservario.kotlin-base")
}

dependencies {
    api(project(":contracts"))
    api(project(":platform:security"))
    api(project(":platform:grpc"))
    implementation(libs.slf4j.api)
    implementation(libs.coroutines.core)

    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.logback.classic)
}
