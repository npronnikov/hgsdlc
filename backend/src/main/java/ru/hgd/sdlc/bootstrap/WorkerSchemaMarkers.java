package ru.hgd.sdlc.bootstrap;

import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;

final class WorkerSchemaMarkers {
    static final String CUTOVER = "_internal.worker_execution_v2_cutover";
    static final String SCHEMA = "_internal.worker_execution_v2_schema";

    private WorkerSchemaMarkers() {
    }

    static boolean cutoverComplete(DataSource dataSource) {
        return markerKeys(dataSource, true).contains(CUTOVER);
    }

    static boolean schemaComplete(DataSource dataSource) {
        if (!markerKeys(dataSource, true).containsAll(List.of(CUTOVER, SCHEMA))) {
            return false;
        }
        try {
            new JdbcTemplate(dataSource).queryForList("SELECT workspace_binding_id FROM run_workers WHERE 1=0");
            return true;
        } catch (BadSqlGrammarException failure) {
            String state = failure.getSQLException().getSQLState();
            if ("42703".equals(state) || "42S22".equals(state) || "42122".equals(state)) {
                return false;
            }
            throw failure;
        }
    }

    static boolean migrationStarted(DataSource dataSource) {
        return !markerKeys(dataSource, false).isEmpty();
    }

    private static List<String> markerKeys(DataSource dataSource, boolean completedOnly) {
        var jdbc = new JdbcTemplate(dataSource);
        try {
            return jdbc.queryForList("""
                    SELECT setting_key FROM system_settings
                    WHERE setting_key IN (?, ?) AND (? = FALSE OR setting_value = '1')
                    """, String.class, CUTOVER, SCHEMA, completedOnly);
        } catch (BadSqlGrammarException ex) {
            String state = ex.getSQLException().getSQLState();
            // The first migration can be invoked on a database without any application tables.
            if ("42P01".equals(state) || "42S02".equals(state) || "42S04".equals(state)) {
                return List.of();
            }
            throw ex;
        }
    }
}
