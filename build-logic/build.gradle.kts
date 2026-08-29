plugins {
    `kotlin-dsl`
}

// The only place in the repo where versions are duplicated: plugin markers must be resolvable
// before the version catalog is available to this build. Keep these in step with
// ../gradle/libs.versions.toml.
val kotlinVersion = "2.2.0"
val springBootVersion = "3.5.3"
val springDepMgmtVersion = "1.1.7"
val detektVersion = "1.23.8"
val ktlintPluginVersion = "12.3.0"

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
    implementation("org.jetbrains.kotlin:kotlin-allopen:$kotlinVersion")
    implementation("org.springframework.boot:spring-boot-gradle-plugin:$springBootVersion")
    implementation("io.spring.gradle:dependency-management-plugin:$springDepMgmtVersion")
    implementation("io.gitlab.arturbosch.detekt:detekt-gradle-plugin:$detektVersion")
    implementation("org.jlleitschuh.gradle:ktlint-gradle:$ktlintPluginVersion")
}
