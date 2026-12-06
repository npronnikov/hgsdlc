package ru.hgd.sdlc.lab.runtime;

import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.Map;

/** Local listeners read one committed snapshot even when another settings save happens concurrently. */
public final class ClusterSettingsSnapshotContext implements AutoCloseable {
    private static final ThreadLocal<Map<String, SystemSetting>> CURRENT = new ThreadLocal<>();
    private final Map<String, SystemSetting> previous;

    public ClusterSettingsSnapshotContext(Map<String, SystemSetting> values) {
        previous = CURRENT.get();
        CURRENT.set(Map.copyOf(values));
    }

    public static Map<String, SystemSetting> current() { return CURRENT.get(); }

    @Override public void close() {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }
}
