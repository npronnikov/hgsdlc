package ru.hgd.sdlc.adapters.rest.auth;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/users")
public class UserManagementController {

    private final UserManagementQueryUseCase userManagementQueryUseCase;
    private final UserManagementCommandUseCase userManagementCommandUseCase;
    private final UserManagementRestMapper mapper;

    public UserManagementController(
            UserManagementQueryUseCase userManagementQueryUseCase,
            UserManagementCommandUseCase userManagementCommandUseCase,
            UserManagementRestMapper mapper
    ) {
        this.userManagementQueryUseCase = userManagementQueryUseCase;
        this.userManagementCommandUseCase = userManagementCommandUseCase;
        this.mapper = mapper;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public List<UserResponse> list() {
        return userManagementQueryUseCase.listAll().stream()
                .map(mapper::toUserResponse)
                .toList();
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse create(@RequestBody CreateUserRequest request) {
        return mapper.toUserResponse(
                userManagementCommandUseCase.createUser(mapper.toCreateCommand(request))
        );
    }

    @PatchMapping("/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    public UserResponse update(
            @PathVariable UUID userId,
            @RequestBody UpdateUserRequest request,
            @AuthenticationPrincipal User caller
    ) {
        return mapper.toUserResponse(
                userManagementCommandUseCase.updateUser(
                        mapper.toUpdateCommand(userId, request, caller.getUsername())
                )
        );
    }

    @PutMapping("/{userId}/password")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(
            @PathVariable UUID userId,
            @RequestBody ChangePasswordRequest request
    ) {
        userManagementCommandUseCase.changePassword(mapper.toChangePasswordCommand(userId, request));
    }

    @DeleteMapping("/{userId}")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable UUID userId,
            @AuthenticationPrincipal User caller
    ) {
        userManagementCommandUseCase.deleteUser(mapper.toDeleteCommand(userId, caller.getUsername()));
    }
}
