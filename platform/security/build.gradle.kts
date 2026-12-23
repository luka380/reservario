plugins {
    id("reservario.spring-library")
}

dependencies {
    api(project(":platform:core"))
    api(libs.nimbus.jose.jwt)
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation(libs.slf4j.api)
}
