plugins {
    base
}

tasks.register("integrationTest") {
    description = "Runs every module's Testcontainers-backed tests."
    group = "verification"
    dependsOn(subprojects.mapNotNull { it.tasks.findByName("integrationTest") })
}
