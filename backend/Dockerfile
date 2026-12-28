# syntax=docker/dockerfile:1.7

# ==============================================================================
# Stage 1: Hermetic Gradle Build (compiles committed jOOQ sources + Java 25)
# ==============================================================================
FROM gradle:9-jdk25 AS build
WORKDIR /workspace

COPY gradlew settings.gradle.kts gradle.properties build.gradle.kts ./
COPY gradle ./gradle

RUN --mount=type=cache,target=/root/.gradle/caches \
    gradle dependencies --no-daemon

COPY src ./src

RUN --mount=type=cache,target=/root/.gradle/caches \
    gradle bootJar -x jooqCodegen --no-daemon

# ==============================================================================
# Stage 2: Extract Spring Boot 4 layered JAR (required for Leyden AOTCache)
# ==============================================================================
FROM eclipse-temurin:25-jre-noble AS extract
WORKDIR /extract
COPY --from=build /workspace/build/libs/*-SNAPSHOT.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --destination /layers

# ==============================================================================
# Stage 3: Project Leyden AOT Cache Training Run (no live DB needed)
# ==============================================================================
FROM eclipse-temurin:25-jre-noble AS aot
WORKDIR /app
COPY --from=extract /layers/dependencies/ ./
COPY --from=extract /layers/spring-boot-loader/ ./
COPY --from=extract /layers/snapshot-dependencies/ ./
COPY --from=extract /layers/application/ ./

RUN java -XX:+UseCompactObjectHeaders \
         -XX:AOTCacheOutput=/app/app.aot \
         -Dspring.context.exit=onRefresh \
         -Dspring.profiles.active=aot-training \
         -jar app.jar

# ==============================================================================
# Stage 4: Local Dev Runtime (JDWP enabled, no AOT lock-in)
# ==============================================================================
FROM eclipse-temurin:25-jre-noble AS dev
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 1001 appgroup \
    && useradd --system --uid 1001 --gid appgroup appuser

WORKDIR /app
COPY --from=extract --chown=1001:1001 /layers/dependencies/ ./
COPY --from=extract --chown=1001:1001 /layers/spring-boot-loader/ ./
COPY --from=extract --chown=1001:1001 /layers/snapshot-dependencies/ ./
COPY --from=extract --chown=1001:1001 /layers/application/ ./

USER 1001:1001
EXPOSE 8080 5005
HEALTHCHECK --interval=15s --timeout=5s --start-period=25s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health/readiness || exit 1

ENTRYPOINT ["java", "-XX:+UseCompactObjectHeaders", "-jar", "app.jar"]

# ==============================================================================
# Stage 5: Production Runtime (non-root, Leyden AOT cache, Compact Headers)
# ==============================================================================
FROM eclipse-temurin:25-jre-noble AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 1001 appgroup \
    && useradd --system --uid 1001 --gid appgroup appuser

WORKDIR /app
COPY --from=extract --chown=1001:1001 /layers/dependencies/ ./
COPY --from=extract --chown=1001:1001 /layers/spring-boot-loader/ ./
COPY --from=extract --chown=1001:1001 /layers/snapshot-dependencies/ ./
COPY --from=extract --chown=1001:1001 /layers/application/ ./
COPY --from=aot --chown=1001:1001 /app/app.aot /app/app.aot

USER 1001:1001
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=20s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health/readiness || exit 1

ENTRYPOINT ["java", "-XX:+UseCompactObjectHeaders", "-XX:AOTCache=/app/app.aot", "-jar", "app.jar"]
