plugins {
    id("reservario.kotlin-base")
}

// Consumed as testImplementation by other modules, so these are api dependencies of
// this module's main source set, not test dependencies.
dependencies {
    api(platform(libs.testcontainers.bom))
    api(libs.testcontainers.junit)
    api(libs.testcontainers.postgres)
    api(libs.testcontainers.mongodb)
    api(libs.testcontainers.kafka)
    api(libs.postgresql)
    api(libs.flyway.core)
    api(libs.flyway.postgres)
    implementation("org.slf4j:slf4j-api:2.0.17")
}
