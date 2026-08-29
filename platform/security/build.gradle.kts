plugins {
    id("reservario.kotlin-base")
}

dependencies {
    api(project(":platform:core"))
    api(libs.nimbus.jose.jwt)
    implementation("org.slf4j:slf4j-api:2.0.17")
}
