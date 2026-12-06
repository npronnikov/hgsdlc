package ru.hgd.sdlc.application.repochat.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

/** Закрывает заброшенные чаты с тем же сроком хранения, что у рабочих копий завершённых прогонов. */
@Slf4j
@Component
public class RepoChatCleanupJob {
    private final RepoChatService chatService;
    private final SystemSettingStore settingStore;

    public RepoChatCleanupJob(RepoChatService chatService, SystemSettingStore settingStore) {
        this.chatService = chatService;
        this.settingStore = settingStore;
    }

    /** После рестарта сервиса прерванные подготовки песочниц некому завершить — помечаем их ошибкой. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedPreparations() {
        try {
            int failed = chatService.failInterruptedPreparations();
            if (failed > 0) {
                log.info("repo_chat_interrupted_preparations failed={}", failed);
            }
        } catch (RuntimeException ex) {
            log.warn("repo chat preparation recovery failed: {}", ex.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${repo-chat.cleanup-interval-ms:3600000}", initialDelay = 300_000L)
    public void closeIdleChats() {
        try {
            int closed = chatService.closeIdle(settingStore.getWorkspaceRetentionDaysTerminal());
            chatService.retryReleasedSandboxes();
            if (closed > 0) {
                log.info("repo_chat_cleanup closed={}", closed);
            }
        } catch (RuntimeException ex) {
            log.warn("repo chat cleanup failed: {}", ex.getMessage());
        }
    }
}
