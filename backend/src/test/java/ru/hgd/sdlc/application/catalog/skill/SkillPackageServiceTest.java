package ru.hgd.sdlc.application.catalog.skill;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SkillPackageServiceTest {
    private final SkillPackageService service = new SkillPackageService();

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
}
