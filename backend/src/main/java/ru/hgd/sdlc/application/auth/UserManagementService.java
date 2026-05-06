package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.command.ChangePasswordCommand;
import ru.hgd.sdlc.application.auth.command.CreateUserCommand;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.command.UpdateUserCommand;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.UserManagementQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.auth.result.UserResult;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.*;

@Service
public class UserManagementService implements UserManagementQueryUseCase, UserManagementCommandUseCase {

    private static final Logger log = LoggerFactory.getLogger(UserManagementService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public UserManagementService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional(readOnly = true)
    public List<UserResult> listAll() {
        return userRepository.findAllByOrderByCreatedAtAsc().stream()
                .map(UserResult::new)
                .toList();
    }

    @Transactional
    public UserResult createUser(CreateUserCommand command) {
        String username = command.username();
        String displayName = command.displayName();
        String password = command.password();
        Set<Role> roles = command.roles();
        if (username == null || username.isBlank()) {
            throw new ValidationException("Username is required");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new ValidationException("Display name is required");
        }
        if (password == null || password.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (password.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }
        if (roles == null || roles.isEmpty()) {
            throw new ValidationException("At least one role is required");
        }

        String normalizedUsername = username.trim().toLowerCase();
        if (userRepository.findByUsername(normalizedUsername).isPresent()) {
            throw new ConflictException("Username '" + normalizedUsername + "' is already taken");
        }

        User user = User.builder()
                .id(UUID.randomUUID())
                .username(normalizedUsername)
                .displayName(displayName.trim())
                .passwordHash(passwordEncoder.encode(password))
                .roles(new HashSet<>(roles))
                .role(syncLegacyRole(roles))
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        User saved = userRepository.save(user);
        log.info("User created: username={}, roles={}", saved.getUsername(), saved.getRoles());
        return new UserResult(saved);
    }

    @Transactional
    public UserResult updateUser(UpdateUserCommand command) {
        UUID targetId = command.targetId();
        String callerUsername = command.callerUsername();
        String displayName = command.displayName();
        Set<Role> roles = command.roles();
        Boolean enabled = command.enabled();
        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        if (Boolean.FALSE.equals(enabled) && user.getUsername().equals(callerUsername)) {
            throw new ForbiddenException("You cannot disable your own account");
        }

        if (displayName != null) {
            if (displayName.isBlank()) {
                throw new ValidationException("Display name cannot be blank");
            }
            user.setDisplayName(displayName.trim());
        }

        if (roles != null) {
            if (roles.isEmpty()) {
                throw new ValidationException("At least one role is required");
            }
            user.setRoles(new HashSet<>(roles));
            user.setRole(syncLegacyRole(roles));
        }

        if (enabled != null) {
            user.setEnabled(enabled);
        }

        User saved = userRepository.save(user);
        log.info("User updated: id={}, username={}", saved.getId(), saved.getUsername());
        return new UserResult(saved);
    }

    @Transactional
    public void changePassword(ChangePasswordCommand command) {
        UUID targetId = command.targetId();
        String newPassword = command.newPassword();
        if (newPassword == null || newPassword.isBlank()) {
            throw new ValidationException("Password is required");
        }
        if (newPassword.length() < 6) {
            throw new ValidationException("Password must be at least 6 characters");
        }

        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        log.info("Password changed for user: id={}", targetId);
    }

    @Transactional
    public void deleteUser(DeleteUserCommand command) {
        UUID targetId = command.targetId();
        String callerUsername = command.callerUsername();
        User user = userRepository.findById(targetId)
                .orElseThrow(() -> new NotFoundException("User not found: " + targetId));

        if (user.getUsername().equals(callerUsername)) {
            throw new ForbiddenException("You cannot delete your own account");
        }

        userRepository.delete(user);
        log.info("User deleted: id={}, username={}", targetId, user.getUsername());
    }

    private Role syncLegacyRole(Set<Role> roles) {
        if (roles.contains(Role.ADMIN)) {
            return Role.ADMIN;
        }
        return roles.stream()
                .min(Comparator.comparing(Role::name))
                .orElse(Role.FLOW_CONFIGURATOR);
    }
}
