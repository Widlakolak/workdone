package com.workdone.backend.maintenance;

import java.util.Objects;
import org.flywaydb.core.Flyway;

/** Runs the packaged migrations against the network-isolated rehearsal database. */
public final class RehearsalFlyway {
    private RehearsalFlyway() {}

    public static void main(String[] args) {
        Flyway flyway = Flyway.configure(RehearsalFlyway.class.getClassLoader())
                .dataSource("jdbc:postgresql://127.0.0.1:5432/workdone_rehearsal",
                        Objects.requireNonNull(System.getenv("REHEARSAL_ROLE")),
                        Objects.requireNonNull(System.getenv("REHEARSAL_PASSWORD")))
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .load();
        var before = flyway.info().current();
        if (before == null || before.getVersion() == null) {
            throw new IllegalStateException("Rehearsal requires restored Flyway history");
        }
        System.out.println("Flyway before: " + before.getVersion());
        flyway.migrate();
        flyway.validate();
        var after = flyway.info();
        if (after.pending().length != 0) {
            throw new IllegalStateException("Pending migrations remain after rehearsal");
        }
        System.out.println("Flyway validated through: " + after.current().getVersion());
    }
}
