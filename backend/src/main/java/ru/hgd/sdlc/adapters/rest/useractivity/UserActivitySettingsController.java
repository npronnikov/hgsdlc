package ru.hgd.sdlc.adapters.rest.useractivity;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.useractivity.model.CategorySettings;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;

/**
 * Переключатели журнала действий: включение и срок хранения на каждый тип.
 * Только администратор; аудитор журнал читает, но не настраивает.
 */
@RestController
@RequestMapping("/api/settings/user-activity")
public class UserActivitySettingsController {

    private final UserActivitySettingsService settingsService;
    private final AuthorizationService authorization;
    private final UserActivityRestMapper mapper;

    public UserActivitySettingsController(UserActivitySettingsService settingsService,
                                          AuthorizationService authorization,
                                          UserActivityRestMapper mapper) {
        this.settingsService = settingsService;
        this.authorization = authorization;
        this.mapper = mapper;
    }

    @GetMapping
    public List<UserActivityRestMapper.CategorySettingsResponse> list(@AuthenticationPrincipal User user) {
        authorization.requireUserActivitySettingsManage(user);
        return mapper.toCategoryResponses(settingsService.view());
    }

    @PatchMapping("/{category}")
    public UserActivityRestMapper.CategorySettingsResponse update(
            @PathVariable String category,
            @RequestBody UserActivityRestMapper.UpdateCategoryRequest request,
            @AuthenticationPrincipal User user) {
        authorization.requireUserActivitySettingsManage(user);
        return mapper.toCategoryResponse(settingsService.update(
                category,
                request == null ? null : request.enabled(),
                request == null ? null : request.retentionDays(),
                user == null ? "system" : user.getUsername()));
    }
}
