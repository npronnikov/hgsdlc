package ru.hgd.sdlc.benchmark;

import org.mockito.Mockito;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Consumer;

/** pass-through мок TransactionTemplate для юнит-тестов сервисов с мини-tx. */
public final class TxMocks {

    private TxMocks() {
    }

    public static TransactionTemplate passthrough() {
        TransactionTemplate template = Mockito.mock(TransactionTemplate.class);
        Mockito.when(template.execute(Mockito.any()))
                .thenAnswer(invocation -> ((TransactionCallback<?>) invocation.getArgument(0))
                        .doInTransaction(Mockito.mock(TransactionStatus.class)));
        Mockito.doAnswer(invocation -> {
            ((Consumer<TransactionStatus>) invocation.getArgument(0)).accept(Mockito.mock(TransactionStatus.class));
            return null;
        }).when(template).executeWithoutResult(Mockito.any());
        return template;
    }
}
