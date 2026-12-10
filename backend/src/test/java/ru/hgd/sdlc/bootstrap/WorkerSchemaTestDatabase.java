package ru.hgd.sdlc.bootstrap;

import java.util.List;

final class WorkerSchemaTestDatabase {
    private WorkerSchemaTestDatabase() {}

    static void migrate(String jdbcUrl, String username, String password) {
        for (String target : List.of(WorkerSchemaMigration.CUTOVER, WorkerSchemaMigration.SCHEMA)) {
            HgdSdlcApplication.main(new String[] {
                    "--hgsdlc.schema-migrate-only=true", "--hgsdlc.schema-target=" + target,
                    "--spring.datasource.url=" + jdbcUrl,
                    "--spring.datasource.username=" + username,
                    "--spring.datasource.password=" + password
            });
        }
    }
}
