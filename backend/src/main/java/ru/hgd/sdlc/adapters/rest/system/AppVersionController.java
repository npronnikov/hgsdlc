package ru.hgd.sdlc.adapters.rest.system;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.system.AppVersionResult;
import ru.hgd.sdlc.application.system.AppVersionService;

@RestController
public class AppVersionController {
    private final AppVersionService appVersionService;

    public AppVersionController(AppVersionService appVersionService) {
        this.appVersionService = appVersionService;
    }

    @GetMapping("/api/system/version")
    public AppVersionResponse version() {
        return AppVersionResponse.from(appVersionService.getVersion());
    }

    public record AppVersionResponse(
            @JsonProperty("version") String version,
            @JsonProperty("nightly") boolean nightly,
            @JsonProperty("release_notes") String releaseNotes,
            @JsonProperty("commit_sha") String commitSha,
            @JsonProperty("commit_sha_short") String commitShaShort
    ) {
        public static AppVersionResponse from(AppVersionResult result) {
            return new AppVersionResponse(
                    result.version(),
                    result.nightly(),
                    result.releaseNotes(),
                    result.commitSha(),
                    result.commitShaShort()
            );
        }
    }
}
