plugins {
    id("reservario.spring-service")
}

dependencies {
    implementation(project(":contracts"))
    implementation(project(":platform:core"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))
    implementation(project(":platform:identity-client"))
    implementation(project(":platform:messaging"))
    implementation(project(":platform:events"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly(libs.flyway.postgres)
    runtimeOnly(libs.postgresql)
    implementation(libs.grpc.netty.shaded)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation(libs.grpc.inprocess)
}
