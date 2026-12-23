# One Dockerfile for every service. The first stage builds all of them once and is shared; each
# image then takes its own jar.
# Build from the repository root, e.g.
#   docker build -f deploy/Dockerfile --build-arg SERVICE=identity-service .

# glibc, not Alpine: protoc's grpc-java plugin ships as a prebuilt glibc binary and will
# not execute against musl.
FROM eclipse-temurin:21.0.13.1_2-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle gradle
COPY build-logic build-logic
COPY config config
COPY contracts contracts
COPY platform platform
COPY services services
# One compiler at a time inside one process, so that this fits in the memory Docker Desktop
# gives its machine by default. The cache is kept between builds.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon --no-parallel \
    -Dorg.gradle.jvmargs="-Xmx3g -XX:MaxMetaspaceSize=1g" \
    -Pkotlin.compiler.execution.strategy=in-process bootJar

FROM eclipse-temurin:21.0.13.1_2-jre-alpine
ARG SERVICE
RUN addgroup -S reservario && adduser -S reservario -G reservario
WORKDIR /app
COPY --from=build /src/services/${SERVICE}/build/libs/app.jar app.jar
USER reservario
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
