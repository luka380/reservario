plugins {
    id("reservario.kotlin-base")
    id("org.jetbrains.kotlin.plugin.spring")
}

// Spring's dependency versions via Gradle's own BOM support rather than the
// io.spring.dependency-management plugin. That plugin manages *every* configuration,
// including detekt's, where it pins a Kotlin version detekt was not compiled against.
// A platform dependency only affects the configurations it is declared on.
dependencies {
    add("api", platform("org.springframework.boot:spring-boot-dependencies:3.5.3"))
}
