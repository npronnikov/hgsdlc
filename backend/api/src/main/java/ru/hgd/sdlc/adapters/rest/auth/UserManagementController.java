package ru.hgd.sdlc.adapters.rest.auth;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.team.port.in.TeamIdentityQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
public class UserManagementController {

    private final UserManagementQueryUseCase userManagementQueryUseCase;
    private final UserManagementCommandUseCase userManagementCommandUseCase;
    private final UserManagementRestMapper mapper;
    private final AuthorizationService authorizationService;
    private final TeamIdentityQueries teamRepository;

    public UserManagementController(
            UserManagementQueryUseCase userManagementQueryUseCase,
            UserManagementCommandUseCase userManagementCommandUseCase,
            UserManagementRestMapper mapper,
            AuthorizationService authorizationService,
            TeamIdentityQueries teamRepository
    ) {
        this.userManagementQueryUseCase = userManagementQueryUseCase;
        this.userManagementCommandUseCase = userManagementCommandUseCase;
        this.mapper = mapper;
        this.authorizationService = authorizationService;
        this.teamRepository = teamRepository;
    }

    @GetMapping
    public List<UserResponse> list(@AuthenticationPrincipal User caller) {
        authorizationService.requireUsersManage(caller);
        return userManagementQueryUseCase.listAll().stream()
                .map(this::toResponse)
                .toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse create(
            @RequestBody CreateUserRequest request,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        return toResponse(userManagementCommandUseCase.createUser(mapper.toCreateCommand(request)));
    }

    @PatchMapping("/{userId}")
    public UserResponse update(
            @PathVariable UUID userId,
            @RequestBody UpdateUserRequest request,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        return toResponse(
                userManagementCommandUseCase.updateUser(
                        mapper.toUpdateCommand(userId, request, caller.getUsername())
                )
        );
    }

    @PutMapping("/{userId}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(
            @PathVariable UUID userId,
            @RequestBody ChangePasswordRequest request,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        userManagementCommandUseCase.changePassword(mapper.toChangePasswordCommand(userId, request));
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable UUID userId,
            @AuthenticationPrincipal User caller
    ) {
        authorizationService.requireUsersManage(caller);
        userManagementCommandUseCase.deleteUser(mapper.toDeleteCommand(userId, caller.getUsername()));
    }

    private UserResponse toResponse(UserResult result) {
        return mapper.toUserResponse(
                result,
                result.user().getTeamId() == null ? null : teamRepository.findById(result.user().getTeamId()).orElse(null)
        );
    }
}
