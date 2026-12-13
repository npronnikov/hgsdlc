package ru.hgd.sdlc.adapters.persistence.settings;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.settings.port.out.FirstRunCatalogReader;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;

@Repository
public class FirstRunCatalogReaderImpl implements FirstRunCatalogReader {
    private final JdbcTemplate jdbc;

    public FirstRunCatalogReaderImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Status read(String codingAgent) {
        return jdbc.queryForObject("""
                SELECT NOT (EXISTS (SELECT 1 FROM flows)
                         OR EXISTS (SELECT 1 FROM skills)
                         OR EXISTS (SELECT 1 FROM subagents)) AS catalog_empty,
                       EXISTS (SELECT 1 FROM flows
                               WHERE coding_agent = ? AND status = ? AND lifecycle_status = ?) AS compatible_flow
                """, (rs, row) -> new Status(rs.getBoolean("catalog_empty"), rs.getBoolean("compatible_flow")),
                codingAgent, FlowStatus.PUBLISHED.name(), FlowLifecycleStatus.ACTIVE.name());
    }
}
