package ru.hgd.sdlc.domain.settings;

import lombok.*;

import java.time.Instant;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor

public class SystemSetting {

    private String settingKey;

    private String settingValue;

    private Instant updatedAt;

    private String updatedBy;
}
