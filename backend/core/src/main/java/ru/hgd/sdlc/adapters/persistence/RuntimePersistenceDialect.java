package ru.hgd.sdlc.adapters.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;

import java.sql.DatabaseMetaData;

public enum RuntimePersistenceDialect {
    POSTGRESQL, H2;

    public static RuntimePersistenceDialect from(JdbcTemplate jdbc) {
        try {
            String product = JdbcUtils.extractDatabaseMetaData(jdbc.getDataSource(), DatabaseMetaData::getDatabaseProductName);
            return "H2".equals(product) ? H2 : POSTGRESQL;
        } catch (MetaDataAccessException failure) {
            throw new IllegalStateException("Could not identify the runtime database", failure);
        }
    }

    public String shareLock() {
        return this == H2 ? "FOR UPDATE" : "FOR SHARE";
    }
}
