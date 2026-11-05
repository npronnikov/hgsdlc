package ru.hgd.sdlc.adapters.persistence.catalog;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.catalog.skill.TagJpaRepository;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * P01: get-or-create тегов при конкурентных save(). Вставка выполняется в
 * отдельной транзакции (REQUIRES_NEW): коллизия PK {@code tags.code} у
 * конкурента откатывает только транзакцию provisioning, а не save вызывающего;
 * повторное чтение выполняется вне rollback-only контекста. Если недостающие
 * коды появились — гонку выиграл конкурент, это не ошибка. Неизвестные
 * integrity-сбои не маскируются и пробрасываются как есть.
 */
@Component
public class TagProvisioningAdapter {
    private final TagJpaRepository tagRepository;
    private final TransactionTemplate independentTx;

    public TagProvisioningAdapter(TagJpaRepository tagRepository, PlatformTransactionManager transactionManager) {
        this.tagRepository = tagRepository;
        this.independentTx = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.independentTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void createTags(List<TagEntity> toCreate) {
        if (toCreate == null || toCreate.isEmpty()) {
            return;
        }
        try {
            independentTx.executeWithoutResult(status -> tagRepository.saveAllAndFlush(toCreate));
        } catch (DataIntegrityViolationException race) {
            List<String> codes = toCreate.stream().map(TagEntity::getCode).toList();
            Set<String> nowPresent = independentTx
                    .execute(status -> tagRepository.findByCodeIn(codes)).stream()
                    .map(TagEntity::getCode)
                    .collect(Collectors.toSet());
            if (nowPresent.containsAll(codes)) {
                // конкурентный insert уже закоммичен — тег на месте, гонка закрыта
                return;
            }
            throw race;
        }
    }
}
