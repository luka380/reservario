plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":platform:core"))
    api("org.springframework:spring-jdbc")
    api("org.springframework:spring-tx")
    api("org.springframework.kafka:spring-kafka")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.slf4j:slf4j-api:2.0.17")

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation("ch.qos.logback:logback-classic:1.5.18")
}
