package ru.hgd.sdlc.application.catalog.skill.port.in;

import ru.hgd.sdlc.application.catalog.skill.query.ListPendingPublicationQuery;
import ru.hgd.sdlc.application.catalog.skill.query.SkillCatalogQuery;
import ru.hgd.sdlc.application.catalog.skill.result.*;

import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

public interface SkillQueryUseCase {
    List<SkillSummaryResult> listLatest();

    List<SkillSummaryResult> listLatest(boolean includeDrafts, User user);

    SkillCatalogPageResult queryLatestForCatalog(SkillCatalogQuery query);

    List<String> listTags();

    List<SkillSummaryResult> listPendingPublication(ListPendingPublicationQuery query);

    SkillResult getLatest(String skillId);

    List<SkillSummaryResult> getVersions(String skillId);

    SkillResult getVersion(String skillId, String version);

    List<SkillFileResult> listFiles(String skillId, String version);

    SkillFileContentResult getFileContent(String skillId, String version, String path);
}
