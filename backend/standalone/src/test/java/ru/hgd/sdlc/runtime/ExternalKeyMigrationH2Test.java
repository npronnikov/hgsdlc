package ru.hgd.sdlc.runtime;

import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.command.core.UpdateCommandStep;
import liquibase.command.core.helpers.DbUrlConnectionArgumentsCommandStep;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.resource.CompositeResourceAccessor;
import liquibase.resource.DirectoryResourceAccessor;
import liquibase.resource.ResourceAccessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExternalKeyMigrationH2Test extends ExternalKeyMigrationContract {
    @Override
    DriverManagerDataSource database() {
        return new DriverManagerDataSource("jdbc:h2:mem:actor-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }
}

abstract class ExternalKeyMigrationContract extends ExternalMigrationFixture {
    @Test
    void upgradeRevokesOnlyLegacyKeysAndRetainsLinksAndDatesAcrossRestart() throws Exception {
        var ds = database();
        var jdbc = new JdbcTemplate(ds);
        before("168-external-key-actors.sql");
        try (var resources = new CompositeResourceAccessor(new DirectoryResourceAccessor(temp), new ClassLoaderResourceAccessor())) {
            migrate(ds, "prior.yaml", resources);
            for (int i = 0; i < 3; i++) {
                UUID id = UUID.randomUUID();
                jdbc.update("""
                        insert into api_keys(id, name, key_prefix, key_hash, expires_at, created_at, created_by)
                        values (?, 'fixture', ?, 'fixture', '2099-01-01', now(), 'issuer')
                        """, id, "old" + i);
                jdbc.update("insert into api_key_allowed_projects(api_key_id,project_id) values (?,?)",
                        id, UUID.randomUUID().toString());
            }
            jdbc.update("update api_keys set expires_at='2001-01-01' where key_prefix='old1'");
            jdbc.update("update api_keys set revoked_at='2002-01-01' where key_prefix='old2'");
            String links = "select k.id,k.key_hash,p.project_id from api_keys k join api_key_allowed_projects p"
                    + " on k.id=p.api_key_id order by k.key_prefix";
            var before = jdbc.queryForList(links);
            String date = "select revoked_at from api_keys where key_prefix='old2'";
            var prior = jdbc.queryForObject(date, java.sql.Timestamp.class);
            migrate(ds, MASTER, resources);
            assertThat(jdbc.queryForList(links)).isEqualTo(before).hasSize(3);
            assertThat(jdbc.queryForObject(date, java.sql.Timestamp.class)).isEqualTo(prior);
            assertThat(jdbc.queryForObject("select count(*) from api_keys where revoked_at is not null and key_type is null",
                    Integer.class)).isEqualTo(3);
            assertThatThrownBy(() -> jdbc.update("update api_keys set revoked_at=null where key_prefix='old1'"))
                    .isInstanceOf(DataAccessException.class);
            for (var type : java.util.List.of("SYSTEM", "USER")) {
                jdbc.update("""
                        insert into api_keys(id,name,key_prefix,key_hash,expires_at,created_at,created_by,key_type,actor_user_id)
                        values (?, 'fixture', ?, 'fixture', '2099-01-01', now(), 'issuer', ?, ?)
                        """, UUID.randomUUID(), type, type, type.equals("USER") ? UUID.randomUUID() : null);
            }
            migrate(ds, MASTER, resources);
            assertThat(jdbc.queryForObject("select count(*) from api_keys where revoked_at is null", Integer.class))
                    .isEqualTo(2);

            // Rehearse the key fence before a project-only binary can be started again.
            jdbc.update("update api_keys set expires_at='2001-01-01' where key_type='USER'");
            assertThat(jdbc.update("update api_keys set revoked_at=now() where revoked_at is null")).isEqualTo(2);
            assertThatThrownBy(() -> jdbc.update("""
                    insert into api_keys(id,name,key_prefix,key_hash,expires_at,created_at,created_by)
                    values (?, 'fixture','rollback','fixture','2099-01-01',now(),'issuer')
                    """, UUID.randomUUID())).isInstanceOf(DataAccessException.class);
            migrate(ds, MASTER, resources);
            assertThat(jdbc.queryForObject("select count(*) from api_keys where revoked_at is null", Integer.class))
                    .isZero();
            assertThat(jdbc.queryForObject("select count(*) from api_keys", Integer.class)).isEqualTo(5);
            assertThat(jdbc.queryForList(links)).isEqualTo(before);
            assertThat(jdbc.queryForObject(date, java.sql.Timestamp.class)).isEqualTo(prior);
        }
    }

}

abstract class ExternalMigrationFixture {
    static final String MASTER = "db/changelog/db.changelog-master.yaml";
    @TempDir Path temp;

    abstract DriverManagerDataSource database();

    void before(String migration) throws Exception {
        try (var input = getClass().getClassLoader().getResourceAsStream(MASTER)) {
            String master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            int index = master.indexOf("  - include:\n      file: db/changelog/" + migration);
            assertThat(index).isPositive();
            Files.writeString(temp.resolve("prior.yaml"), master.substring(0, index));
        }
    }

    void migrate(DriverManagerDataSource ds, String changelog, ResourceAccessor resources) throws Exception {
        try (var connection = ds.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Map.of(Scope.Attr.database.name(), database, Scope.Attr.resourceAccessor.name(), resources), () -> {
                var update = new CommandScope(UpdateCommandStep.COMMAND_NAME);
                update.addArgumentValue(DbUrlConnectionArgumentsCommandStep.DATABASE_ARG, database);
                update.addArgumentValue(UpdateCommandStep.CHANGELOG_FILE_ARG, changelog);
                update.execute();
            });
        }
    }
}
