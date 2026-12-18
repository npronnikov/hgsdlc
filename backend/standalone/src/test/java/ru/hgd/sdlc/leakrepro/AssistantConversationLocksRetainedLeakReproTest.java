package ru.hgd.sdlc.leakrepro;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.port.out.AssistantChatMessageRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.service.AssistantChatProperties;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantPromptBuilder;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;

import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationCleanup;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Репро + фикс (wf_68069663 #8): пер-ключевая карта мониторов createConversationLocks → полосатые локи.
 *
 * <p>ЛИК (как было): синглтон-бин AssistantChatService держал поле {@code ConcurrentMap<UUID,Object>
 * createConversationLocks}, в которое {@code createConversation()} клал один монитор-объект на каждого
 * distinct-владельца через {@code computeIfAbsent}. Пути удаления (remove/clear) в src/main не было
 * вовсе: запись переживала удаление пользователя и всех его диалогов и жила до конца жизни бина —
 * unbounded per-key retention, монотонный рост по числу уникальных пользователей.</p>
 *
 * <p>ФИКС (как стало): карта заменена фиксированным массивом из 64 предвыделенных мониторов;
 * полоса выбирается как {@code floorMod(owner.hashCode(), 64)}. Тот же владелец всегда попадает
 * на ту же полосу → взаимное исключение count-check-save сохранено; разные владельцы изредка
 * делят полосу — только избыточная сериализация; память константна при любом числе владельцев.</p>
 *
 * <p>Тесты пиннят фикс: (1) параллельные createConversation одного владельца сериализуются —
 * max-конкурентность в критической секции равна 1; (2) 30 distinct-владельцев создают диалоги
 * корректно, а массив полос остаётся длиной 64 и не пересоздаётся; (3) после удаления диалога
 * per-key следа не остаётся; (4) поля createConversationLocks больше не существует.</p>
 */
class AssistantConversationLocksRetainedLeakReproTest {

    private static final int DISTINCT_OWNERS = 30;
    private static final int EXPECTED_LOCK_STRIPE_COUNT = 64;

    private AssistantConversationRepository conversationRepository;
    private AssistantChatService service;

    @BeforeEach
    void setUp() {
        conversationRepository = mock(AssistantConversationRepository.class);
        // Капа не достигнута: 0 активных диалогов у каждого владельца.
        when(conversationRepository.countByOwnerUserIdAndConversationKind(any(), any())).thenReturn(0L);
        // save возвращает тот же аргумент — метод доходит до конца.
        when(conversationRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service = new AssistantChatService(
                conversationRepository,
                mock(AssistantChatMessageRepository.class),
                mock(AssistantPromptBuilder.class),
                mock(AuthSessionRepository.class),
                new AssistantChatProperties(),
                mock(AssistantProposalService.class),
                mock(AssistantConversationOwnerStore.class),
                mock(AssistantConversationCleanup.class));
    }

    private static Object[] lockStripesOf(AssistantChatService target) throws Exception {
        Field field = AssistantChatService.class.getDeclaredField("createConversationLockStripes");
        field.setAccessible(true);
        Object[] stripes = (Object[]) field.get(target);
        assertNotNull(stripes, "поле createConversationLockStripes должно существовать в AssistantChatService");
        return stripes;
    }

    /** ФИКС: параллельные createConversation одного владельца сериализуются на одной полосе. */
    @Test
    void sameOwnerCreatesSerializeOnTheStripedLock() throws Exception {
        // Проба конкурентности внутри критической секции: заходим в count-стаб, меряем максимум.
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        when(conversationRepository.countByOwnerUserIdAndConversationKind(any(), any())).thenAnswer(inv -> {
            maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
            Thread.sleep(50); // окно для гонки: без лока оба потока оказались бы внутри одновременно
            inside.decrementAndGet();
            return 0L;
        });

        UUID owner = UUID.randomUUID();
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<AssistantConversationEntity> created = new ArrayList<>();
        try {
            List<Future<AssistantConversationEntity>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> service.createConversation(owner, "token", null)));
            }
            for (Future<AssistantConversationEntity> future : futures) {
                created.add(future.get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        // Сервис работает корректно: все вызовы завершились, каждый вернул владельца и уникальный диалог.
        assertEquals(threads, created.size());
        for (AssistantConversationEntity conversation : created) {
            assertEquals(owner, conversation.getOwnerUserId());
        }
        assertEquals(threads, created.stream().map(AssistantConversationEntity::getId).distinct().count(),
                "каждый параллельный вызов создаёт свой диалог");

        // Суть взаимного исключения: count-check-save одного владельца не выполняется concurrently.
        assertEquals(1, maxInside.get(),
                "параллельные createConversation одного владельца обязаны сериализоваться (max-конкурентность 1)");
    }

    /** ФИКС: 30 distinct-владельцев не растят память локов — массив полос константен (64). */
    @Test
    void distinctOwnersDoNotGrowTheFixedStripeArray() throws Exception {
        Object[] stripes = lockStripesOf(service);
        assertEquals(EXPECTED_LOCK_STRIPE_COUNT, stripes.length, "фиксированное число полос");
        for (Object stripe : stripes) {
            assertNotNull(stripe, "полосы предвыделены — null-элементов нет");
        }

        for (int i = 0; i < DISTINCT_OWNERS; i++) {
            AssistantConversationEntity conversation =
                    service.createConversation(UUID.randomUUID(), "token-" + i, null);
            assertNotNull(conversation, "createConversation работает для каждого владельца");
        }

        Object[] stripesAfter = lockStripesOf(service);
        assertSame(stripes, stripesAfter, "массив полос не пересоздаётся");
        assertEquals(EXPECTED_LOCK_STRIPE_COUNT, stripesAfter.length,
                "30 distinct-владельцев не меняют число полос — per-key роста больше нет");
    }

    /** ФИКС: удаление диалога (и самого владельца) не оставляет per-key следа — удерживать нечего. */
    @Test
    void deletingUserConversationLeavesNoPerKeyLockState() throws Exception {
        UUID owner = UUID.randomUUID();
        AssistantConversationEntity conversation = service.createConversation(owner, "token", null);

        // soft-delete проходит полный happy-path удаления...
        when(conversationRepository.findById(conversation.getId())).thenReturn(Optional.of(conversation));
        service.deleteConversation(conversation.getId(), owner);

        // ...и ничего не должно остаться: состояние локов — константный массив, per-key записей нет.
        Object[] stripes = lockStripesOf(service);
        assertEquals(EXPECTED_LOCK_STRIPE_COUNT, stripes.length,
                "после удаления диалога число полос неизменно — удаляемого per-key состояния не существует");
        assertTrue(stripes[Math.floorMod(owner.hashCode(), stripes.length)] != null,
                "полоса владельца — предвыделенный монитор, а не запись в карте");
    }

    /** ФИКС (структура): пер-ключевой карты мониторов больше не существует. */
    @Test
    void perKeyLockMapNoLongerExists() {
        assertThrows(NoSuchFieldException.class,
                () -> AssistantChatService.class.getDeclaredField("createConversationLocks"),
                "пер-ключевая карта createConversationLocks должна быть удалена (источник утечки)");
    }
}
