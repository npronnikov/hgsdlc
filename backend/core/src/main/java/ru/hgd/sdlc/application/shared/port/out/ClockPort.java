package ru.hgd.sdlc.application.shared.port.out;

import java.time.Instant;

public interface ClockPort {
    Instant now();
}
