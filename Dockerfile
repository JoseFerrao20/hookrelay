# syntax=docker/dockerfile:1

# ---- Build stage: compile, extract layers, compute a slim JRE with jlink ----
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace

# Copy wrapper and build scripts first so the Gradle distribution and
# dependencies are cached in their own layers.
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
RUN chmod +x gradlew && (./gradlew --no-daemon dependencies >/dev/null 2>&1 || true)

COPY src ./src
RUN ./gradlew bootJar --no-daemon -x test \
    && java -Djarmode=tools -jar build/libs/hookrelay.jar extract --layers --destination build/extracted

# Modules: computed by jdeps over the application and its dependencies, plus
# modules that jdeps cannot see (reflection, ServiceLoader, JMX, TLS, DNS).
RUN set -eux; \
    DEPS="$(jdeps --ignore-missing-deps --print-module-deps --multi-release 21 \
        --class-path 'build/extracted/dependencies/lib/*' \
        build/extracted/application/hookrelay.jar)"; \
    EXTRA="jdk.crypto.ec,jdk.unsupported,java.instrument,jdk.management,jdk.naming.dns,java.net.http,java.management.rmi,java.security.jgss,java.sql.rowset,jdk.zipfs"; \
    echo "jdeps modules: $DEPS"; \
    jlink --add-modules "$DEPS,$EXTRA" \
        --strip-debug --no-man-pages --no-header-files --compress=zip-6 \
        --output /opt/jre; \
    /opt/jre/bin/java --list-modules | wc -l

# ---- Runtime stage ----
FROM alpine:3.24.4

ARG VERSION=0.3.0
LABEL org.opencontainers.image.title="hookrelay" \
      org.opencontainers.image.description="Reliable webhook delivery service" \
      org.opencontainers.image.source="https://github.com/joseferrao20/hookrelay" \
      org.opencontainers.image.version="${VERSION}"

RUN addgroup -g 10001 -S hookrelay && adduser -u 10001 -S -G hookrelay hookrelay
ENV JAVA_HOME=/opt/jre
ENV PATH="${JAVA_HOME}/bin:${PATH}"
COPY --from=build /opt/jre /opt/jre
WORKDIR /app

COPY --from=build --chown=hookrelay:hookrelay /workspace/build/extracted/dependencies/ ./
COPY --from=build --chown=hookrelay:hookrelay /workspace/build/extracted/spring-boot-loader/ ./
COPY --from=build --chown=hookrelay:hookrelay /workspace/build/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=hookrelay:hookrelay /workspace/build/extracted/application/ ./

USER 10001:10001
EXPOSE 8080
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "hookrelay.jar"]
