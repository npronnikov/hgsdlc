package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.project.service.ProjectLaunchProfileService;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.Map;

/**
 * Общий кросс-проектный поиск конфигураций запуска — адрес, который вызывает
 * консоль запуска. Область доступных проектов и правила сопоставления целиком
 * остаются в сервисе, формат строки — общий с {@link ProjectLaunchProfileController},
 * поэтому результат можно применить в форму без повторного чтения.
 */
@RestController
@RequestMapping("/api/launch-profiles")
public class LaunchProfileSearchController {

    private final ProjectLaunchProfileService service;

    public LaunchProfileSearchController(ProjectLaunchProfileService service) {
        this.service = service;
    }

    @GetMapping
    public List<Map<String, Object>> list(@AuthenticationPrincipal User actor) {
        return service.listAccessible(actor).stream()
                .map(ProjectLaunchProfileController::toView)
                .toList();
    }

    /** Пустой, пробельный и слишком длинный запрос сервис трактует как «нет
     *  результатов», а не как ошибку: поиск печатается посимвольно. */
    @GetMapping("/search")
    public List<Map<String, Object>> search(
            @RequestParam(name = "q", required = false, defaultValue = "") String query,
            @AuthenticationPrincipal User actor
    ) {
        return service.search(query, actor).stream()
                .map(ProjectLaunchProfileController::toView)
                .toList();
    }
}
