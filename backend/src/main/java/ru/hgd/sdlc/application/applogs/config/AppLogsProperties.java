package ru.hgd.sdlc.application.applogs.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Настройки чтения логов приложения (runtime.app-logs.*).
 *
 * <p>Дефолты зашиты в поля: application.yml не меняем. Путь к файлу лога
 * читается из стандартного {@code logging.file.name} — отдельный ключ не заводим.
 */
@Component
@ConfigurationProperties(prefix = "runtime.app-logs")
public class AppLogsProperties {

    /** Размер хвоста для снапшота (GET /api/app-logs и первый SSE-кадр). */
    private int tailBytes = 262144;

    /** Максимум байт в одном SSE-кадре дельты; остаток дочитывается следующим тиком. */
    private int maxDeltaBytes = 262144;

    /** Период опроса файла при стриминге, мс. */
    private long pollMillis = 1000;

    /** Размер среза хвоста для снимка в воркспейс ассистента (больше UI-хвоста). */
    private int workspaceTailBytes = 524288;

    public int getTailBytes() {
        return tailBytes;
    }

    public void setTailBytes(int tailBytes) {
        this.tailBytes = tailBytes;
    }

    public int getMaxDeltaBytes() {
        return maxDeltaBytes;
    }

    public void setMaxDeltaBytes(int maxDeltaBytes) {
        this.maxDeltaBytes = maxDeltaBytes;
    }

    public long getPollMillis() {
        return pollMillis;
    }

    public void setPollMillis(long pollMillis) {
        this.pollMillis = pollMillis;
    }

    public int getWorkspaceTailBytes() {
        return workspaceTailBytes;
    }

    public void setWorkspaceTailBytes(int workspaceTailBytes) {
        this.workspaceTailBytes = workspaceTailBytes;
    }
}
