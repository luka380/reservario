plugins {
    id("reservario.kotlin-base")
}

dependencies {
    api(project(":platform:core"))
    api(libs.nimbus.jose.jwt)
    implementation(libs.slf4j.api)
}
