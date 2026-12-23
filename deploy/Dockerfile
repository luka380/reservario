# One Dockerfile for every service: they are built the same way and differ only by module.
# Build from the repository root, e.g.
#   docker build -f deploy/Dockerfile --build-arg SERVICE=identity-service .

# glibc, not Alpine: protoc's grpc-java plugin ships as a prebuilt glibc binary and will
# not execute against musl.
FROM eclipse-temurin:21.0.13.1_2-jdk AS build
ARG SERVICE
WORKDIR /src

# Copy the build definition first so dependency resolution is cached independently of source.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY build-logic build-logic
COPY config config
RUN ./gradlew --no-daemon --version

COPY contracts contracts
COPY platform platform
COPY services services
RUN ./gradlew --no-daemon ":services:${SERVICE}:bootJar" -x test -x ktlintMainSourceSetCheck \
    -x ktlintTestSourceSetCheck -x detekt

FROM eclipse-temurin:21.0.13.1_2-jre-alpine
ARG SERVICE
RUN addgroup -S reservario && adduser -S reservario -G reservario
WORKDIR /app
COPY --from=build /src/services/${SERVICE}/build/libs/app.jar app.jar
USER reservario
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
