package ru.hgd.sdlc.application.shared.conflict;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * P01/P02: классификация integrity-конфликта вставки по факту, а не по широкому
 * catch: если строка уже появилась у конкурента (повторное чтение в отдельной
 * транзакции — из rollback-only контекста читать нельзя), это известный
 * duplicate-conflict 409; неизвестный DB fault пробрасывается как есть (5xx).
 */
@Component
public class ConcurrentInsertConflictClassifier {
    private final TransactionTemplate independentTx;

    public ConcurrentInsertConflictClassifier(PlatformTransactionManager transactionManager) {
        this.independentTx = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.independentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Возвращает {@link ConflictException}, если {@code existingNow} (вне текущей
     * транзакции) видит конкурентную запись; {@code null} — причина неизвестна,
     * вызывающий обязан пробросить исходное исключение.
     */
    public ConflictException asConflictIfConcurrentlyCreated(Supplier<Optional<?>> existingNow,
                                                             String conflictMessage) {
        boolean appeared = independentTx.execute(status -> existingNow.get()).isPresent();
        if (appeared) {
            return new ConflictException(conflictMessage);
        }
        return null;
    }
}
