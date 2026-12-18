package ru.hgd.sdlc.bootstrap;

import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.List;

final class WorkerSchemaMarkers {
    static final String CUTOVER = "_internal.worker_execution_v2_cutover";
    static final String SCHEMA = "_internal.worker_execution_v2_schema";
    static final String COMPATIBILITY = "_internal.worker_execution_v2_compatibility";

    private WorkerSchemaMarkers() {
    }

    static boolean schemaComplete(DataSource dataSource) {
        return markerKeys(dataSource).containsAll(List.of(CUTOVER, SCHEMA, COMPATIBILITY));
    }

    private static List<String> markerKeys(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        try {
            return jdbc.queryForList("""
                    SELECT setting_key FROM system_settings
                    WHERE setting_key IN (?, ?, ?) AND setting_value = '1'
                    """, String.class, CUTOVER, SCHEMA, COMPATIBILITY);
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
