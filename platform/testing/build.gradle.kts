plugins {
    id("reservario.kotlin-base")
}

// Consumed as testImplementation by other modules, so these are api dependencies of
// this module's main source set, not test dependencies.
dependencies {
    api(project(":platform:security"))
    api(platform(libs.spring.boot.bom))
    api(platform(libs.testcontainers.bom))
    api(libs.testcontainers.postgres)
    api(libs.testcontainers.mongodb)
    api(libs.testcontainers.kafka)
    api(libs.postgresql)
    api(libs.flyway.core)
    api(libs.flyway.postgres)
    implementation(libs.slf4j.api)
}
