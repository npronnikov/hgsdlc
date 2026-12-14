package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.settings.CatalogRepairResult;
import ru.hgd.sdlc.application.settings.command.RepairCatalogCommand;
import ru.hgd.sdlc.application.settings.port.in.CatalogRepairUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/settings")
public class CatalogRepairController {
    private final CatalogRepairUseCase catalogRepairUseCase;
    private final AuthorizationService authorizationService;

    public CatalogRepairController(CatalogRepairUseCase catalogRepairUseCase, AuthorizationService authorizationService) {
        this.catalogRepairUseCase = catalogRepairUseCase;
        this.authorizationService = authorizationService;
    }

    @PutMapping("/catalog/repair")
    public ResponseEntity<RepairResponse> repairCatalog(
            @RequestBody(required = false) RepairRequest request,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireSettingsEdit(user);
        return ResponseEntity.status(HttpStatus.OK).body(CatalogRepairController.toRepairResponse(catalogRepairUseCase.repairCatalog(
                CatalogRepairController.toRepairCatalogCommand(user == null ? "system" : user.getUsername(), request)
        )));
    }

    static RepairCatalogCommand toRepairCatalogCommand(String actorId, RepairRequest request) {
        return new RepairCatalogCommand(actorId, request == null ? null : request.mode());
    }

    static RepairResponse toRepairResponse(CatalogRepairResult result) {
        return new RepairResponse(
                result.status(),
                result.message(),
                result.startedAt(),
                result.finishedAt(),
                result.mode(),
                result.requestedBy(),
                result.scannedSkills(),
                result.scannedSubagents(),
                result.scannedFlows(),
                result.inserted(),
                result.updated(),
                result.skipped(),
                result.errors() == null ? List.of() : result.errors().stream()
                        .map(err -> new RepairErrorItem(err.path(), err.message()))
                        .toList()
        );
    }
    public record RepairResponse(
            @JsonProperty("status") String status,
            @JsonProperty("message") String message,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("finished_at") Instant finishedAt,
            @JsonProperty("mode") String mode,
            @JsonProperty("requested_by") String requestedBy,
            @JsonProperty("scanned_skills") int scannedSkills,
            @JsonProperty("scanned_subagents") int scannedSubagents,
            @JsonProperty("scanned_flows") int scannedFlows,
            @JsonProperty("inserted") int inserted,
            @JsonProperty("updated") int updated,
            @JsonProperty("skipped") int skipped,
            @JsonProperty("errors") List<RepairErrorItem> errors
    ) {}

    public record RepairRequest(
            @JsonProperty("mode") String mode
    ) {}

    public record RepairErrorItem(
            @JsonProperty("path") String path,
            @JsonProperty("message") String message
    ) {}
}
