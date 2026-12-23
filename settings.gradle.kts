plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "reservario"

includeBuild("build-logic")

include(
    ":contracts",
    ":platform:core",
    ":platform:grpc",
    ":platform:security",
    ":platform:identity-client",
    ":platform:messaging",
    ":platform:events",
    ":platform:testing",
    ":services:identity-service",
    ":services:restaurant-service",
    ":services:reservation-service",
    ":services:ordering-service",
    ":services:timeline-service",
    ":services:notification-service",
    ":services:api-gateway",
)

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
