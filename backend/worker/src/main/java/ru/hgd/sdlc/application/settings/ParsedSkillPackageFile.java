package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.catalog.skill.SkillFileRole;

/**
 * Package-private: used in ParsedMetadata and CatalogUpsertService.
 */
record ParsedSkillPackageFile(
        String path,
        SkillFileRole role,
        String mediaType,
        boolean executable,
        String content,
        long sizeBytes
) {}
