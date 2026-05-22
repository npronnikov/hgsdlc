package ru.hgd.sdlc.application.catalog.skill.query;

import ru.hgd.sdlc.domain.auth.User;

public record ListPendingPublicationQuery(
        User user
) {
}
