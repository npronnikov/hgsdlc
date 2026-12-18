package ru.hgd.sdlc.domain.serverstate;

import java.time.Duration;
import java.time.ZoneId;

public record SystemJobSchedule(String name, Timing timing) {
    public record Timing(Long intervalMillis, Long initialDelayMillis, boolean fixedRate, String cron, String zone) {
        public static Timing fixedDelay(Duration interval, Duration initialDelay) {
            return new Timing(interval == null ? null : interval.toMillis(),
                    initialDelay == null ? null : initialDelay.toMillis(), false, null, null);
        }

        public static Timing fixedRate(Duration interval) {
            return new Timing(interval.toMillis(), null, true, null, null);
        }

        public static Timing cron(String expression, ZoneId zone) {
            return new Timing(null, null, false, expression, zone == null ? null : zone.getId());
        }

        public String description() {
            if (cron != null) {
                return zone == null ? cron : cron + " / " + zone;
            }
            if (intervalMillis == null) {
                return "first tick immediately";
            }
            var interval = Duration.ofMillis(intervalMillis).toString();
            return initialDelayMillis == null ? interval
                    : interval + " / initial delay " + Duration.ofMillis(initialDelayMillis);
        }
    }
}
