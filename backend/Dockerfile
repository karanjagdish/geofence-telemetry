# syntax=docker/dockerfile:1

FROM eclipse-temurin:21.0.13.1_2-jdk-alpine AS builder
WORKDIR /workspace

COPY gradle ./gradle
COPY gradlew build.gradle settings.gradle ./
RUN chmod +x ./gradlew

COPY src ./src
RUN ./gradlew bootJar -x test --no-daemon \
    && jar_path="$(find build/libs -maxdepth 1 -type f -name '*.jar' ! -name '*-plain.jar' | head -n 1)" \
    && test -n "$jar_path" \
    && cp "$jar_path" /tmp/app.jar

FROM eclipse-temurin:21.0.13.1_2-jre-alpine
WORKDIR /app

# Healthchecks use busybox wget from the base image; no extra packages.
RUN addgroup -S -g 10001 appgroup \
    && adduser -S -u 10001 -G appgroup appuser

COPY --from=builder --chown=appuser:appgroup /tmp/app.jar /app/app.jar

USER appuser

EXPOSE 8080 8081

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
