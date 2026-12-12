package ru.hgd.sdlc.application.catalog.skill;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileRole;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillPackageServiceTest {
    private final SkillPackageService service = new SkillPackageService(CatalogTextLength.CODE_POINTS);

    @Test
    void supplementaryCharactersFitPostgresPathLimit() {
        String path = "assets/" + "💡".repeat(513) + ".txt";
        var prepared = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload(path, "text", false)
        ));
        assertEquals(path, prepared.files().get(1).path());
    }

    @Test
    void prepareForSaveAllowsAdditionalFilesBesideSkillMarkdown() {
        SkillPackageService.PreparedPackage preparedPackage = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload("reference.md", "# Reference\n", false),
                new SkillFilePayload("run.sh", "echo run\n", true)
        ));

        assertEquals(List.of("SKILL.md", "reference.md", "run.sh"), preparedPackage.files().stream()
                .map(SkillPackageService.PreparedSkillFile::path)
                .toList());
        assertEquals(SkillFileRole.INSTRUCTION, roleOf(preparedPackage, "SKILL.md"));
        assertEquals(SkillFileRole.ASSET, roleOf(preparedPackage, "reference.md"));
        SkillPackageService.PreparedSkillFile rootScript = preparedPackage.files().get(2);
        assertEquals("echo run\n", rootScript.textContent());
        assertEquals("text/x-shellscript", rootScript.mediaType());
        assertTrue(rootScript.executable());
    }

    @Test
    void prepareForSaveRejectsReservedRootCatalogMetadataFile() {
        ValidationException exception = assertThrows(ValidationException.class, () -> service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload(" metadata.yaml ", "name: attachment\n", false)
        )));

        assertEquals("metadata.yaml in the package root is reserved for catalog metadata", exception.getMessage());
    }

    @Test
    void prepareForSaveAllowsMoreThanSixFiles() {
        SkillPackageService.PreparedPackage preparedPackage = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload("scripts/one.sh", "echo one\n", true),
                new SkillFilePayload("scripts/two.sh", "echo two\n", true),
                new SkillFilePayload("templates/a.md", "template a\n", false),
                new SkillFilePayload("templates/b.md", "template b\n", false),
                new SkillFilePayload("assets/a.txt", "asset a\n", false),
                new SkillFilePayload("assets/b.json", "{\"name\":\"b\"}\n", false)
        ));

        assertEquals(7, preparedPackage.files().size());
    }

    @Test
    void prepareForSaveAllowsPackagesLargerThanPreviousTotalLimit() {
        String largeContent = "a".repeat(300 * 1024);

        SkillPackageService.PreparedPackage preparedPackage = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload("scripts/one.sh", largeContent, true),
                new SkillFilePayload("scripts/two.sh", largeContent, true),
                new SkillFilePayload("scripts/three.sh", largeContent, true),
                new SkillFilePayload("templates/a.md", largeContent, false),
                new SkillFilePayload("templates/b.md", largeContent, false),
                new SkillFilePayload("assets/a.txt", largeContent, false),
                new SkillFilePayload("assets/b.json", largeContent, false)
        ));

        assertEquals(8, preparedPackage.files().size());
    }

    @Test
    void prepareForSavePreservesLegacyFolderRolesAndAllowsCustomFolders() {
        SkillPackageService.PreparedPackage preparedPackage = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload("scripts/run.sh", "echo run\n", true),
                new SkillFilePayload("templates/prompt.md", "prompt\n", false),
                new SkillFilePayload("assets/data.json", "{}\n", false),
                new SkillFilePayload("references/context.md", "context\n", false)
        ));

        assertEquals(SkillFileRole.SCRIPT, roleOf(preparedPackage, "scripts/run.sh"));
        assertEquals(SkillFileRole.TEMPLATE, roleOf(preparedPackage, "templates/prompt.md"));
        assertEquals(SkillFileRole.ASSET, roleOf(preparedPackage, "assets/data.json"));
        assertEquals(SkillFileRole.ASSET, roleOf(preparedPackage, "references/context.md"));
    }

    @Test
    void prepareForSaveAllowsCustomFolderNames() {
        SkillPackageService.PreparedPackage preparedPackage = service.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", "# Skill\n", false),
                new SkillFilePayload("references/run.sh", "echo run\n", true),
                new SkillFilePayload("docs/faq.txt", "faq\n", false)
        ));

        assertEquals(3, preparedPackage.files().size());
        assertEquals(
                SkillFileRole.ASSET,
                preparedPackage.files().stream()
                        .filter((file) -> file.path().equals("references/run.sh"))
                        .findFirst()
                        .orElseThrow()
                        .role()
        );
        assertTrue(
                preparedPackage.files().stream()
                        .filter((file) -> file.path().equals("references/run.sh"))
                        .findFirst()
                        .orElseThrow()
                        .executable()
        );
    }

    private SkillFileRole roleOf(SkillPackageService.PreparedPackage preparedPackage, String path) {
        return preparedPackage.files().stream()
                .filter((file) -> file.path().equals(path))
                .findFirst()
                .orElseThrow()
                .role();
    }
}
