import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    java
    id("org.springframework.boot") version "4.1.3"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.dndprep"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
}

val modulithVersion = "2.1.3"
val springdocVersion = "3.2.1"
val googleGenAiVersion = "2.6.0"
val bucket4jVersion = "8.23.0"

dependencyManagement {
    imports {
        mavenBom("org.springframework.modulith:spring-modulith-bom:$modulithVersion")
    }
}

sourceSets {
    main {
        java {
            srcDir("src/generated/jooq")
        }
    }
    create("codegen") {
        java {
            srcDir("src/codegen/java")
        }
        compileClasspath += sourceSets.main.get().compileClasspath
        runtimeClasspath += sourceSets.main.get().runtimeClasspath
    }
}

configurations.named("codegenImplementation") {
    extendsFrom(configurations.implementation.get())
}

dependencies {
    // Web, WebSocket & Validation
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")

    // Security, OAuth2 & JDBC Sessions + Caffeine Cache
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-session-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("com.github.ben-manes.caffeine:caffeine")

    // Data: jOOQ + Flyway + PostgreSQL
    implementation("org.springframework.boot:spring-boot-starter-jooq")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    // Spring Modulith (JDBC Transactional Outbox + ArchUnit verification)
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springframework.modulith:spring-modulith-starter-jdbc")
    implementation("org.springframework.modulith:spring-modulith-events-jackson")

    // OpenAPI 3.1, Rate Limiting, Null-Safety & Google GenAI SDK
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:$springdocVersion")
    implementation("com.bucket4j:bucket4j_jdk17-core:$bucket4jVersion")
    implementation("com.google.genai:google-genai:$googleGenAiVersion")
    implementation("org.jspecify:jspecify")

    // jOOQ Codegen Runner (uses Testcontainers pgvector/pgvector:0.8.7-pg18 + Flyway)
    add("codegenImplementation", "org.jooq:jooq-codegen")
    add("codegenImplementation", "org.postgresql:postgresql")
    add("codegenImplementation", "org.testcontainers:testcontainers-postgresql")

    // Testing (Spring Boot 4 modular test starters + Testcontainers 2.x + Modulith Test)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-jooq-test")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Keep Spring Boot's managed jackson-annotations compatible with Jackson 3 even though google-genai uses Jackson 2.x
configurations.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "com.fasterxml.jackson.core" && requested.name == "jackson-annotations") {
            useVersion(dependencyManagement.importedProperties["jackson-annotations.version"] ?: "2.21")
        }
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("spring.profiles.active", System.getProperty("spring.profiles.active", "test"))
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

tasks.register<JavaExec>("jooqCodegen") {
    group = "code generation"
    description = "Runs Flyway migrations on ephemeral Testcontainers PostgreSQL 18 + pgvector and generates jOOQ classes."
    classpath = sourceSets["codegen"].runtimeClasspath
    mainClass.set("com.dndprep.codegen.JooqCodegenRunner")
    workingDir = projectDir
    args("src/main/resources/db/migration", "src/generated/jooq")
}

tasks.register<Test>("exportOpenApi") {
    group = "documentation"
    description = "Exports the compiled SpringDoc OpenAPI 3.1 contract to ../frontend/src/api/openapi.json."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("com.dndprep.OpenApiContractExportTest")
    }
    systemProperty("openapi.export.enabled", "true")
    systemProperty("openapi.export.path", file("../frontend/src/api/openapi.json").absolutePath)
    outputs.upToDateWhen { false }
}
