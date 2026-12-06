package ru.hgd.sdlc.lab.runtime;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class ClusterRoleService {
    private final JdbcTemplate db;
    private final java.util.concurrent.locks.ReentrantLock catalogLock = new java.util.concurrent.locks.ReentrantLock(true);
    @Value("${lab.catalog.owner-id:}") private String configuredCatalogOwner;

    public void initialize() {
        db.update("""
                INSERT INTO lab_cluster_role(role_key,worker_id)
                SELECT 'catalog',worker_id FROM run_workers
                WHERE (?='' OR worker_id=?) ORDER BY worker_id LIMIT 1
                ON CONFLICT(role_key) DO NOTHING
                """, configuredCatalogOwner, configuredCatalogOwner);
    }

    public String catalogOwner() {
        return db.queryForList("SELECT worker_id FROM lab_cluster_role WHERE role_key='catalog'", String.class)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Catalog owner is not registered"));
    }

    public Guard enterCatalogOperation() {
        catalogLock.lock();
        return new Guard();
    }

    public final class Guard implements AutoCloseable {
        @Override public void close() { catalogLock.unlock(); }
    }
}
