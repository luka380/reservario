plugins {
    id("reservario.kotlin-base")
    id("org.jetbrains.kotlin.plugin.spring")
    id("io.spring.dependency-management")
}

// Spring's dependency versions without the Boot plugin: these modules are libraries,
// not applications, and must not produce a bootJar.
dependencyManagement {
    imports {
        mavenBom("org.springframework.boot:spring-boot-dependencies:3.5.3")
    }
}
