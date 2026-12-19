package ru.hgd.sdlc.adapters.rest.catalog.skill;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.adapters.rest.catalog.CatalogSaveFacade;
import ru.hgd.sdlc.adapters.rest.idempotency.Idempotent;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillCommandUseCase;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;

@RestController
@RequestMapping("/api/skills")
public class SkillController {
    private final SkillQueryUseCase skillQueryUseCase;
    private final SkillCommandUseCase skillCommandUseCase;
    private final SkillRestMapper mapper;
    private final CatalogSaveFacade saves;

    public SkillController(
            SkillQueryUseCase skillQueryUseCase,
            SkillCommandUseCase skillCommandUseCase,
            SkillRestMapper mapper,
            CatalogSaveFacade saves
    ) {
        this.skillQueryUseCase = skillQueryUseCase;
        this.skillCommandUseCase = skillCommandUseCase;
        this.mapper = mapper;
        this.saves = saves;
    }

    @GetMapping
    public List<SkillSummaryResponse> list(
            @RequestParam(name = "include_drafts", required = false, defaultValue = "false") boolean includeDrafts,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSkillSummaryResponseList(skillQueryUseCase.listLatest(includeDrafts, user));
    }

    @GetMapping("/query")
    public SkillCatalogQueryResponse query(
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String codingAgent,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String teamCode,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String platformCode,
            @RequestParam(required = false) String skillKind,
            @RequestParam(required = false) String lifecycleStatus,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String tag,
            @RequestParam(required = false) Boolean hasDescription
    ) {
        return mapper.toCatalogQueryResponse(
                skillQueryUseCase.queryLatestForCatalog(
                        mapper.toCatalogQuery(
                                cursor,
                                limit,
                                search,
                                codingAgent,
                                status,
                                teamCode,
                                scope,
                                platformCode,
                                skillKind,
                                lifecycleStatus,
                                version,
                                tag,
                                hasDescription
                        )
                )
        );
    }

    @GetMapping("/tags")
    public List<String> tags() {
        return skillQueryUseCase.listTags();
    }

    @GetMapping("/pending-publication")
    public List<SkillSummaryResponse> pendingPublication(@AuthenticationPrincipal User user) {
        return mapper.toSkillSummaryResponseList(
                skillQueryUseCase.listPendingPublication(mapper.toPendingPublicationQuery(user))
        );
    }

    @PostMapping("/{skillId}/versions/{version}/approve")
    public SkillResponse approve(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSkillResponse(
                skillCommandUseCase.approvePublication(mapper.toApprovePublicationCommand(skillId, version, user))
        );
    }

    @PostMapping("/{skillId}/versions/{version}/reject")
    public SkillResponse reject(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSkillResponse(
                skillCommandUseCase.rejectPublication(mapper.toRejectPublicationCommand(skillId, version, user))
        );
    }

    @DeleteMapping("/{skillId}/versions/{version}/draft")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public ResponseEntity<Void> deleteDraft(
            @PathVariable String skillId,
            @PathVariable String version,
            @AuthenticationPrincipal User user
    ) {
        skillCommandUseCase.deleteDraft(mapper.toDeleteDraftCommand(skillId, version, user));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{skillId}")
    public SkillResponse get(@PathVariable String skillId) {
        return mapper.toSkillResponse(skillQueryUseCase.getLatest(skillId));
    }

    @GetMapping("/{skillId}/versions")
    public List<SkillSummaryResponse> versions(@PathVariable String skillId) {
        return mapper.toSkillSummaryResponseList(skillQueryUseCase.getVersions(skillId));
    }

    @GetMapping("/{skillId}/versions/{version}")
    public SkillResponse getVersion(@PathVariable String skillId, @PathVariable String version) {
        return mapper.toSkillResponse(skillQueryUseCase.getVersion(skillId, version));
    }

    @GetMapping("/{skillId}/versions/{version}/files")
    public List<SkillFileMetadataResponse> listFiles(@PathVariable String skillId, @PathVariable String version) {
        return mapper.toSkillFileMetadataResponses(skillQueryUseCase.listFiles(skillId, version));
    }

    @PostMapping("/{skillId}/versions/{version}/files/content")
    public SkillFileContentResponse fileContent(
            @PathVariable String skillId,
            @PathVariable String version,
            @RequestBody SkillFileContentRequest request
    ) {
        if (request == null || request.path() == null || request.path().isBlank()) {
            throw new ValidationException("path is required");
        }
        return mapper.toSkillFileContentResponse(
                skillQueryUseCase.getFileContent(skillId, version, request.path())
        );
    }

    @PostMapping("/{skillId}/save")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    @Idempotent(scope = "skills.save")
    public SkillResponse save(
            @PathVariable String skillId,
            @RequestBody SkillSaveRequest request,
            @AuthenticationPrincipal User user
    ) {
        return saves.saveSkill(skillId, request, user);
    }

    @PostMapping("/{skillId}/deprecate")
    @PreAuthorize("hasAnyRole('ADMIN','FLOW_CONFIGURATOR')")
    public SkillResponse deprecate(
            @PathVariable String skillId,
            @AuthenticationPrincipal User user
    ) {
        return mapper.toSkillResponse(skillCommandUseCase.requestDeprecation(mapper.toDeprecationCommand(skillId, user)));
    }
    public record SkillFileContentRequest(
            @JsonProperty("path") String path
    ) {
    }
}
