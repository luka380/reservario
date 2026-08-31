plugins {
    id("reservario.spring-service")
}

dependencies {
    implementation(project(":contracts"))
    implementation(project(":platform:core"))
    implementation(project(":platform:grpc"))
    implementation(project(":platform:security"))
    implementation(project(":platform:messaging"))

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-data-mongodb")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation(libs.spring.kafka)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgres)
    runtimeOnly(libs.postgresql)
    implementation(libs.grpc.netty.shaded)

    testImplementation(project(":platform:testing"))
    testImplementation(libs.postgresql)
    testImplementation(libs.grpc.inprocess)
    testImplementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    testImplementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
}
