package com.dndprep.codegen;

import java.nio.file.Path;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.ForcedType;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Jdbc;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.jooq.meta.jaxb.Target;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Generates deterministic jOOQ schema classes from real Flyway migrations
 * executed against an ephemeral pgvector/pgvector:0.8.7-pg18 container.
 */
public final class JooqCodegenRunner {

    private static final DockerImageName PGVECTOR_IMAGE =
        DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres");

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("Usage: JooqCodegenRunner <migrationsDir> <outputDir>");
        }
        Path migrationsDir = Path.of(args[0]).toAbsolutePath().normalize();
        Path outputDir = Path.of(args[1]).toAbsolutePath().normalize();

        try (PostgreSQLContainer postgres = new PostgreSQLContainer(PGVECTOR_IMAGE)) {
            postgres.start();

            Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("filesystem:" + migrationsDir)
                .cleanDisabled(true)
                .load()
                .migrate();

            Configuration config = new Configuration()
                .withJdbc(new Jdbc()
                    .withDriver("org.postgresql.Driver")
                    .withUrl(postgres.getJdbcUrl())
                    .withUser(postgres.getUsername())
                    .withPassword(postgres.getPassword()))
                .withGenerator(new Generator()
                    .withName("org.jooq.codegen.JavaGenerator")
                    .withDatabase(new Database()
                        .withName("org.jooq.meta.postgres.PostgresDatabase")
                        .withSchemata(
                            new SchemaMappingType().withInputSchema("identity"),
                            new SchemaMappingType().withInputSchema("campaign"),
                            new SchemaMappingType().withInputSchema("character"),
                            new SchemaMappingType().withInputSchema("prep"),
                            new SchemaMappingType().withInputSchema("ai"))
                        .withForcedTypes(List.of(
                            new ForcedType()
                                .withUserType("float[]")
                                .withBinding("com.dndprep.shared.jooq.PgVectorBinding")
                                .withIncludeTypes(".*vector.*"))))
                    .withGenerate(new Generate()
                        .withJavaTimeTypes(true)
                        .withRecords(true)
                        .withPojos(false)
                        .withDaos(false)
                        .withFluentSetters(false)
                        .withGeneratedAnnotation(false))
                    .withTarget(new Target()
                        .withPackageName("com.dndprep.shared.jooq.generated")
                        .withDirectory(outputDir.toString())));

            GenerationTool.generate(config);
        }
    }
}
