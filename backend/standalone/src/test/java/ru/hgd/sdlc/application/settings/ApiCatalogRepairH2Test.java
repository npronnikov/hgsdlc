package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.publication.CatalogGitClient;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApiCatalogRepairH2Test {
    @TempDir
    Path source;
    private JdbcTemplate jdbc;
    private CatalogService catalog;
    private CatalogGitClient git;
    private boolean failInsert;
    private final UUID pending = UUID.randomUUID();
    private final UUID completed = UUID.randomUUID();
    private final String definition = "# Reviewer\n";

    protected DataSource createDataSource() {
        return new DriverManagerDataSource("jdbc:h2:mem:catalog-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @BeforeEach
    void prepare() throws Exception {
        DataSource dataSource = createDataSource();
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE skills(id UUID PRIMARY KEY, skill_id VARCHAR NOT NULL, version VARCHAR NOT NULL, checksum VARCHAR, status VARCHAR)");
        jdbc.execute("CREATE TABLE subagents(id UUID PRIMARY KEY, subagent_id VARCHAR NOT NULL, version VARCHAR NOT NULL, checksum VARCHAR, status VARCHAR, definition_content VARCHAR)");
        jdbc.execute("CREATE TABLE flows(id UUID PRIMARY KEY, flow_id VARCHAR NOT NULL, version VARCHAR NOT NULL, checksum VARCHAR, status VARCHAR)");
        jdbc.execute("CREATE TABLE skill_files(skill_version_id UUID NOT NULL REFERENCES skills(id), path VARCHAR, is_executable BOOLEAN)");
        jdbc.execute("CREATE TABLE publication_requests(id UUID PRIMARY KEY, entity_type VARCHAR, entity_id VARCHAR, version VARCHAR, status VARCHAR)");
        jdbc.execute("CREATE TABLE publication_approvals(id UUID PRIMARY KEY, request_id UUID REFERENCES publication_requests(id) ON DELETE CASCADE)");
        jdbc.execute("CREATE TABLE publication_jobs(id UUID PRIMARY KEY, request_id UUID REFERENCES publication_requests(id) ON DELETE CASCADE, entity_type VARCHAR, entity_id VARCHAR, version VARCHAR, status VARCHAR, pr_number INT, pr_url VARCHAR)");
        jdbc.update("INSERT INTO subagents VALUES(?, 'local-draft', '1.0', 'draft', 'DRAFT', 'local edits')", UUID.randomUUID());
        jdbc.update("INSERT INTO subagents VALUES(?, 'retained', '1.0', ?, 'PUBLISHED', ?)", UUID.randomUUID(), ChecksumUtil.sha256(definition), definition);
        jdbc.update("INSERT INTO publication_requests VALUES(?, 'SUBAGENT','local-draft','1.0','PUBLISHING')", pending);
        jdbc.update("INSERT INTO publication_requests VALUES(?, 'SUBAGENT','retained','1.0','PUBLISHED')", completed);
        jdbc.update("INSERT INTO publication_approvals VALUES(?, ?)", UUID.randomUUID(), pending);
        jdbc.update("INSERT INTO publication_jobs VALUES(?, ?, 'SUBAGENT','local-draft','1.0','RUNNING',42,'https://scm.test/repo/pulls/42')", UUID.randomUUID(), pending);
        var operations = mock(CatalogOperations.class);
        when(operations.tryAcquire(any(Kind.class))).thenReturn(Optional.of(mock(CatalogOperations.Lease.class)));
        git = new CatalogGitClient(mock(RuntimeSettingsAssembler.class), new CatalogGitCommands(operations));
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "init", "-b", "main"));
        writeSubagent("retained");
        writeSubagent("remote-new");
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "add", "."));
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "-c", "user.name=test", "-c", "user.email=test@example.test", "commit", "-m", "catalog"));
        var settings = mock(SystemSettingStore.class);
        when(settings.getCatalogRepoUrl()).thenReturn(source.toString());
        when(settings.getCatalogDefaultBranch()).thenReturn("main");
        var subagents = mock(SubagentRepository.class);
        when(subagents.findFirstByCanonicalName(anyString())).thenAnswer(invocation -> {
            String canonical = invocation.getArgument(0);
            int split = canonical.lastIndexOf('@');
            return jdbc.query("SELECT id, subagent_id, version, checksum, status, definition_content FROM subagents WHERE subagent_id=? AND version=?",
                    (rs, row) -> SubagentVersion.builder().id(rs.getObject(1, UUID.class)).subagentId(rs.getString(2))
                            .version(rs.getString(3)).checksum(rs.getString(4)).status(SubagentStatus.valueOf(rs.getString(5)))
                            .definitionContent(rs.getString(6)).build(), canonical.substring(0, split), canonical.substring(split + 1))
                    .stream().findFirst();
        });
        when(subagents.save(any(SubagentVersion.class))).thenAnswer(invocation -> {
            SubagentVersion version = invocation.getArgument(0);
            jdbc.update("INSERT INTO subagents VALUES(?,?,?,?,?,?)", version.getId(), version.getSubagentId(),
                    version.getVersion(), version.getChecksum(), version.getStatus().name(), version.getDefinitionContent());
            if (failInsert && version.getSubagentId().equals("remote-new")) {
                throw new ValidationException("simulated insertion failure");
            }
            return version;
        });
        var upsert = new CatalogUpsertService(mock(SkillRepository.class), subagents, mock(WorkflowRepository.class),
                mock(SkillPackageService.class), new CatalogValidationService(mock(FlowYamlParser.class), mock(JsonSchemaValidator.class)));
        catalog = new CatalogService(settings, git, upsert, mock(SkillPackageService.class), jdbc, operations,
                mock(CatalogScmProviderResolver.class), new DataSourceTransactionManager(dataSource), mock(CatalogExecutionSnapshots.class));
    }

    @Test
    void pullAddsMissingVersionsAndFullRepairResetsPendingRequests() {
        assertThat(catalog.repairCatalog(new RepairCatalogCommand("operator", "pull_remote")).status()).isEqualTo("completed");
        assertThat(catalogIds()).containsExactly("local-draft", "remote-new", "retained");
        assertThat(requestIds()).containsExactlyInAnyOrder(pending, completed);
        var result = catalog.repairCatalog(new RepairCatalogCommand("operator", "full_repair"));
        assertThat(result.status()).isEqualTo("completed");
        assertThat(result.message()).contains("reset_publications=1");
        assertThat(catalogIds()).containsExactly("remote-new", "retained");
        assertThat(requestIds()).containsExactly(completed);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM publication_jobs", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM publication_approvals", Integer.class)).isZero();
    }

    @Test
    void fullRepairRollsBackCatalogAndRequestsAfterInsertFailure() {
        failInsert = true;
        var result = catalog.repairCatalog(new RepairCatalogCommand("operator", "full_repair"));
        assertThat(result.status()).isEqualTo("failed");
        assertThat(catalogIds()).containsExactly("local-draft", "retained");
        assertThat(requestIds()).containsExactlyInAnyOrder(pending, completed);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM publication_jobs", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM publication_approvals", Integer.class)).isEqualTo(1);
    }

    @Test
    void pullRemoteReportsPendingCanonicalCollisionWithoutChangingLocalVersion() throws Exception {
        writeSubagent("local-draft");
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "add", "."));
        git.runGitWithOutput(List.of("git", "-C", source.toString(), "-c", "user.name=test", "-c", "user.email=test@example.test", "commit", "-m", "conflicting version"));
        var result = catalog.repairCatalog(new RepairCatalogCommand("operator", "pull_remote"));
        assertThat(result.status()).isEqualTo("completed_with_errors");
        assertThat(result.errors()).anySatisfy(error -> assertThat(error.message()).contains("local-draft@1.0"));
        assertThat(jdbc.queryForObject("SELECT definition_content FROM subagents WHERE subagent_id='local-draft'", String.class)).isEqualTo("local edits");
        assertThat(requestIds()).containsExactlyInAnyOrder(pending, completed);
        assertThat(catalogIds()).containsExactly("local-draft", "remote-new", "retained");
    }

    private List<String> catalogIds() {
        return jdbc.queryForList("SELECT subagent_id FROM subagents ORDER BY subagent_id", String.class);
    }

    private List<UUID> requestIds() {
        return jdbc.queryForList("SELECT id FROM publication_requests", UUID.class);
    }

    private void writeSubagent(String id) throws Exception {
        Path version = Files.createDirectories(source.resolve("subagents").resolve(id).resolve("1.0"));
        Files.writeString(version.resolve("metadata.yaml"), "entity_type: subagent\nid: " + id
                + "\nversion: '1.0'\ncanonical_name: " + id + "@1.0\ncoding_agent: claude\n");
        Files.writeString(version.resolve(id + ".md"), definition);
    }
}
