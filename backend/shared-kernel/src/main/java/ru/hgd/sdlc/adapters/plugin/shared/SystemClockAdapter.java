package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.ClockPort;

import java.time.Instant;
public class SystemClockAdapter implements ClockPort {
    @Override
    public Instant now() {
        return Instant.now();
    }
}
