plugins {
    id("reservario.kotlin-base")
    alias(libs.plugins.protobuf)
}

dependencies {
    api(platform(libs.grpc.bom))
    api(libs.protobuf.java)
    api(libs.protobuf.kotlin)
    // JsonFormat: the timeline stores each event as readable JSON, not as opaque bytes.
    api("com.google.protobuf:protobuf-java-util:4.34.2")
    api(libs.grpc.protobuf)
    api(libs.grpc.stub)
    api(libs.grpc.kotlin.stub)
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // grpc-java's generated code references javax.annotation.Generated, which left the JDK in 11.
    compileOnly("org.apache.tomcat:annotations-api:6.0.53")

    testImplementation(libs.grpc.inprocess)
    testImplementation(libs.grpc.testing)
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:${libs.versions.grpc.get()}"
        }
        create("grpckt") {
            artifact = "io.grpc:protoc-gen-grpc-kotlin:${libs.versions.grpcKotlin.get()}:jdk8@jar"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.plugins {
                create("grpc")
                create("grpckt")
            }
            task.builtins {
                create("kotlin")
            }
        }
    }
}

// Generated sources are not ours to lint or analyse.
tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    exclude("**/generated/**")
}
