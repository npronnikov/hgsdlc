package ru.hgd.sdlc.leakrepro;

import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.settings.SettingsService;

import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationLookup;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import java.lang.reflect.Field;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Репро + фикс (wf_68069663 #10): SessionDedupState.offsets рос без капа каждый turn.
 *
 * Лик: AssistantAcpSessionStore — синглтон, на каждый turn ассистента PageDataFence/PromptAssembler
 * пишут в ContextDedup.record() хэши блоков контекста. SessionDedup.record() делал
 * offsets.put(hash, cumulative) БЕЗ капа и без per-entry expiry: записи жили, пока не заменено
 * состояние ВСЕГО разговора (resetDedup/evict/переспавн сессии). Долгоживущий активный разговор
 * накапливал десятки тысяч hash->Long.
 *
 * Фикс: offsets — LRU-capped synchronized LinkedHashMap (access-order, removeEldestEntry),
 * константа MAX_DEDUP_OFFSET_ENTRIES. Вытеснение старейших записей семантически безопасно:
 * если вытесненный хэш снова появится, блок просто переотправится один раз (дубликат блока
 * контекста) — безвредно; часто повторяющиеся блоки LRU не вытесняет вовсе.
 *
 * Пинниннг фикса: cap+500 уникальных хэшей -> размер ровно cap; самый старый хэш вытеснен
 * (seen() == false), граница вытеснения точная (последний вытесненный / первый выживший),
 * свежие хэши по-прежнему seen(). Перезапись того же хэша рост не даёт.
 *
 * Структурное репро: реальные sha-подобные хэши через ContextDedup.blockHash, агент не
 * поднимается — dedupFor(key) создаёт SessionDedupState через computeIfAbsent без спавна.
 * Состояние и константа капа читаются рефлексией (оба приватны).
 */
class AssistantDedupOffsetsRetainedLeakReproTest {

    private static final String CONVERSATION = java.util.UUID.randomUUID().toString();

    private static AssistantAcpSessionStore newStore() {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getAssistantStalenessMarginTokens()).thenReturn(130000);
        when(settings.getAssistantCharsPerToken()).thenReturn(3);
        when(settings.getAssistantMaxSessions()).thenReturn(2);
        when(settings.getAssistantTurnTimeoutSeconds()).thenReturn(180);
        return new AssistantAcpSessionStore(
                mock(AcpProcessLauncher.class),
                mock(SkillMaterializerPort.class),
                settings,
                mock(AcpProcessManager.class),
                mock(AppLogTailService.class),
                mock(WorkerRegistrationSession.class),
                mock(AssistantConversationLookup.class),
                new RunActivityRegistry());
    }

    // dedupStates (private) -> SessionDedupState (package-private) -> offsets (package-private)
    @SuppressWarnings("unchecked")
    private static Map<String, Long> offsetsOf(AssistantAcpSessionStore store, String key) throws Exception {
        Field statesField = AssistantAcpSessionStore.class.getDeclaredField("dedupStates");
        statesField.setAccessible(true);
        Map<String, ?> states = (Map<String, ?>) statesField.get(store);
        Object state = states.get(key);
        assertNotNull(state, "dedupFor() должен был создать состояние разговора");
        Field offsetsField = state.getClass().getDeclaredField("offsets");
        offsetsField.setAccessible(true);
        return (Map<String, Long>) offsetsField.get(state);
    }

    // Кап читаем рефлексией, а не дублируем числом: тест остаётся честным пином при тюнинге капа.
    private static int dedupCap() throws Exception {
        Field capField = AssistantAcpSessionStore.class.getDeclaredField("MAX_DEDUP_OFFSET_ENTRIES");
        capField.setAccessible(true);
        return capField.getInt(null);
    }

    @Test
    void offsetsAreCappedOldestEvictedRecentRetained_boundedNotRetained() throws Exception {
        AssistantAcpSessionStore store = newStore();
        int cap = dedupCap();
        final int overflow = 500;

        String firstHash = null;
        String lastEvicted = null;
        String firstRetained = null;
        String latestHash = null;
        for (int turn = 0; turn < cap + overflow; turn++) {
            // Как в проде: на каждый turn достаём свежий ContextDedup для того же разговора.
            ContextDedup dedup = store.dedupFor(CONVERSATION);
            // Новый/изменившийся блок контекста -> уникальный sha-подобный хэш.
            String hash = ContextDedup.blockHash("page_data", "block-" + turn, "body-v" + turn);
            if (turn == 0) {
                firstHash = hash;
            } else if (turn == overflow - 1) {
                lastEvicted = hash;
            } else if (turn == overflow) {
                firstRetained = hash;
            }
            latestHash = hash;
            dedup.record(hash, 512);
        }

        Map<String, Long> offsets = offsetsOf(store, CONVERSATION);
        // ФИКС: cap+overflow уникальных хэшей -> размер ограничен капом, а не числом turn-ов.
        assertEquals(cap, offsets.size(),
                "offsets ограничен сверху MAX_DEDUP_OFFSET_ENTRIES, рост остановлен на капе");

        // Самый первый хэш вытеснен: seen() == false, записи больше нет в карте.
        assertFalse(offsets.containsKey(firstHash),
                "старейший хэш вытеснен из offsets (раньше жил весь разговор — лики №10)");
        assertFalse(store.dedupFor(CONVERSATION).seen(firstHash),
                "seen() подтверждает вытеснение: блок переотправится один раз — безопасно");

        // Точная граница выселения: ровно overflow старейших записей вытеснено.
        assertFalse(offsets.containsKey(lastEvicted),
                "последняя вытесненная запись (№" + (overflow - 1) + ") за границей капа");
        assertTrue(store.dedupFor(CONVERSATION).seen(firstRetained),
                "первая выжившая запись (№" + overflow + ") ещё в пределах капа");

        // Свежие хэши продолжают дедупиться.
        assertTrue(store.dedupFor(CONVERSATION).seen(latestHash),
                "самый свежий хэш записан и консультируется");
    }

    @Test
    void repeatedSameHashDoesNotGrow_growthIsPerDistinctBlock() throws Exception {
        AssistantAcpSessionStore store = newStore();
        ContextDedup dedup = store.dedupFor(CONVERSATION + "-stable");
        String unchanged = ContextDedup.blockHash("page_data", "stable-block", "unchanged-body");

        dedup.record(unchanged, 512);
        dedup.record(unchanged, 512);
        dedup.record(unchanged, 512);

        Map<String, Long> offsets = offsetsOf(store, CONVERSATION + "-stable");
        assertEquals(1, offsets.size(),
                "повтор того же хэша перезаписывает запись -> растёт именно число УНИКАЛЬНЫХ блоков");
        assertTrue(store.dedupFor(CONVERSATION + "-stable").seen(unchanged),
                "единственный блок остаётся под дедупом");
    }
}
