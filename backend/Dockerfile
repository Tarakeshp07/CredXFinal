# syntax=docker/dockerfile:1.7
#
# Multi-stage build for the DispatchHub API.
#
# The build runs entirely inside the builder image, so it does not care what
# JDK or Maven the host has (this repo has no Maven wrapper, and the toolchain
# on a dev machine may well not be Java 21).

# ---- dependency layer ---------------------------------------------------
# Resolving dependencies against only pom.xml means this layer is reused for
# every build where the dependencies have not changed, even when src/ has.
FROM maven:3.9-eclipse-temurin-21 AS deps
WORKDIR /build
COPY pom.xml .
# go-offline is known to miss a few plugin artifacts, so the package step below
# may still reach the network; the BuildKit cache mount is what actually makes
# rebuilds fast.
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline

# ---- build --------------------------------------------------------------
FROM deps AS build
WORKDIR /build
COPY src ./src
# -DskipTests is REQUIRED, not a shortcut: the integration suite is backed by
# Testcontainers, which needs a Docker socket that does not exist inside a
# `docker build`. Removing this flag will hard-fail the image build. Tests run
# on a dev machine or in CI (`mvn test -Pintegration`).
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests clean package

# ---- layer extraction ---------------------------------------------------
# Splitting the fat jar means a code-only change pushes ~2MB to the registry
# instead of the whole ~60MB jar - which is the entire point of shipping via
# GHCR and pulling on another machine.
FROM eclipse-temurin:21-jre-jammy AS extract
WORKDIR /app
# Glob rather than the literal dispatchhub-0.1.0.jar so a version bump does not
# break the build. `.jar.original` left by spring-boot-maven-plugin does not
# match the pattern.
COPY --from=build /build/target/*.jar app.jar
RUN java -Djarmode=layertools -jar app.jar extract

# ---- runtime ------------------------------------------------------------
FROM eclipse-temurin:21-jre-jammy AS runtime

# Jammy ships neither curl nor wget, and the healthcheck needs one of them.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Numeric UID in USER so Kubernetes runAsNonRoot can verify it without having
# to resolve /etc/passwd.
RUN useradd --uid 10001 --system --create-home --shell /usr/sbin/nologin appuser
WORKDIR /app

# Ordered least- to most-frequently changed, so Docker's layer cache does the
# most good.
COPY --from=extract --chown=10001:10001 /app/dependencies/ ./
COPY --from=extract --chown=10001:10001 /app/spring-boot-loader/ ./
COPY --from=extract --chown=10001:10001 /app/snapshot-dependencies/ ./
COPY --from=extract --chown=10001:10001 /app/application/ ./

USER 10001

# MaxRAMPercentage matters: without a container-aware heap cap the JVM sizes
# its heap from the HOST's memory when no container limit is set, and gets
# OOM-killed with no Java-side stack trace to explain it.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError"

EXPOSE 8080

# start-period is generous on purpose: Spring Boot plus Hibernate ddl-auto
# against a cold Postgres takes 25-45s. A shorter window marks the container
# unhealthy and, under `restart: unless-stopped`, produces a restart loop that
# never converges.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 \
    CMD curl -fsS http://localhost:8080/actuator/health || exit 1

# Shell form so $JAVA_OPTS expands; `exec` so java becomes PID 1 and actually
# receives SIGTERM. Without exec, `docker compose down` waits out the full
# timeout and then SIGKILLs the JVM mid-transaction.
# Note the loader package: Boot 3.2+ moved JarLauncher to ...loader.launch.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
