package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fикстуры readable-validation-errors 11.1 (O02): repair сохраняет статусы и
 * счётчики, а ошибки элементов — safe-проекция с кодом и относительным путём
 * без SQL/секретов/абсолютных путей.
 */
class CatalogServiceRepairTest {

    @TempDir
    Path temp;

    private void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Test
    void repairReportsSafeStructuredErrorsForMixedCatalogItems() throws Exception {
        Path mirror = Files.createDirectories(temp.resolve("mirror"));
        write(mirror, "skills/alpha/1.0/metadata.yaml", """
                entity_type: skill
                id: alpha
                version: "1.0"
                canonical_name: alpha@1.0
                """);
        write(mirror, "skills/alpha/1.0/SKILL.md", "# alpha\n");
        write(mirror, "skills/broken/1.0/metadata.yaml", "entity_type: [unclosed\n  bad: : :\n");
        write(mirror, "skills/boom/1.0/metadata.yaml", """
                entity_type: skill
                id: boom
                version: "1.0"
                canonical_name: boom@1.0
                """);
        write(mirror, "skills/boom/1.0/SKILL.md", "# boom\n");

        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getCatalogRepoUrl()).thenReturn("https://example.invalid/catalog.git");
        Mockito.when(settings.getCatalogDefaultBranch()).thenReturn("main");
        Mockito.when(settings.getWorkspaceRoot()).thenReturn(temp.toString());
        Mockito.when(settings.isCatalogVerifyChecksum()).thenReturn(false);

        CatalogGitService git = Mockito.mock(CatalogGitService.class);
        Mockito.when(git.syncAndGetMirrorPath(Mockito.anyString(), Mockito.anyString(), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(mirror);

        CatalogUpsertService upsert = Mockito.mock(CatalogUpsertService.class);
        Mockito.when(upsert.upsertSkill(Mockito.any(), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    ParsedMetadata metadata = invocation.getArgument(0);
                    if ("boom".equals(metadata.id())) {
                        throw new IllegalStateException("jdbc connect password=hunter2 to db:5432 failed");
                    }
                    return new UpsertOutcome(1, 0, 0);
                });

        SkillPackageService skillPackages = Mockito.mock(SkillPackageService.class);
        Mockito.when(skillPackages.computePackageChecksum(Mockito.anyList())).thenReturn("checksum");
        Mockito.when(skillPackages.normalizeText(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(skillPackages.normalizePath(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        CatalogService service = new CatalogService(settings, git, upsert, skillPackages, Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));

        CatalogService.RepairResult result = service.repairCatalog("tester", "pull_remote");

        assertThat(result.status()).isEqualTo("completed_with_errors");
        assertThat(result.inserted()).isEqualTo(1);
        assertThat(result.scannedSkills()).isEqualTo(2);
        assertThat(result.errors()).hasSize(2);

        CatalogService.RepairError yamlError = result.errors().stream()
                .filter(error -> error.path().startsWith("skills/broken"))
                .findFirst().orElseThrow();
        assertThat(yamlError.path()).isEqualTo("skills/broken/1.0/metadata.yaml");
        assertThat(yamlError.code()).isEqualTo(ViolationCodes.VALIDATION_FAILED);
        assertThat(yamlError.message()).isEqualTo("metadata.yaml is not valid");
        // относительный путь без внутреннего абсолютного пути зеркала
        assertThat(yamlError.path()).doesNotContain(temp.toString());

        CatalogService.RepairError technicalError = result.errors().stream()
                .filter(error -> error.path().startsWith("skills/boom"))
                .findFirst().orElseThrow();
        assertThat(technicalError.code()).isEqualTo("internal_error");
        assertThat(technicalError.message()).isEqualTo("Internal error while processing this item");
        String serialized = String.valueOf(technicalError).toLowerCase(Locale.ROOT);
        assertThat(serialized).doesNotContain("hunter2").doesNotContain("jdbc");
        assertThat(yamlError.violations()).isNotNull();
    }

    @Test
    void repairKeepsCountersAndCompletedStatusWithoutErrors() throws Exception {
        Path mirror = Files.createDirectories(temp.resolve("mirror2"));
        write(mirror, "skills/alpha/1.0/metadata.yaml", """
                entity_type: skill
                id: alpha
                version: "1.0"
                canonical_name: alpha@1.0
                """);
        write(mirror, "skills/alpha/1.0/SKILL.md", "# alpha\n");

        SettingsService settings = Mockito.mock(SettingsService.class);
        Mockito.when(settings.getCatalogRepoUrl()).thenReturn("https://example.invalid/catalog.git");
        Mockito.when(settings.getCatalogDefaultBranch()).thenReturn("main");
        Mockito.when(settings.getWorkspaceRoot()).thenReturn(temp.toString());
        Mockito.when(settings.isCatalogVerifyChecksum()).thenReturn(false);
        CatalogGitService git = Mockito.mock(CatalogGitService.class);
        Mockito.when(git.syncAndGetMirrorPath(Mockito.anyString(), Mockito.anyString(), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(mirror);
        CatalogUpsertService upsert = Mockito.mock(CatalogUpsertService.class);
        Mockito.when(upsert.upsertSkill(Mockito.any(), Mockito.anyString()))
                .thenReturn(new UpsertOutcome(1, 0, 0));
        SkillPackageService skillPackages = Mockito.mock(SkillPackageService.class);
        Mockito.when(skillPackages.computePackageChecksum(Mockito.anyList())).thenReturn("checksum");
        Mockito.when(skillPackages.normalizeText(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(skillPackages.normalizePath(Mockito.anyString()))
                .thenAnswer(invocation -> invocation.getArgument(0));

        CatalogService service = new CatalogService(settings, git, upsert, skillPackages, Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class));
        CatalogService.RepairResult result = service.repairCatalog("tester", "pull_remote");

        assertThat(result.status()).isEqualTo("completed");
        assertThat(result.errors()).isEmpty();
        assertThat(Map.of("inserted", result.inserted())).containsEntry("inserted", 1);
    }
}
