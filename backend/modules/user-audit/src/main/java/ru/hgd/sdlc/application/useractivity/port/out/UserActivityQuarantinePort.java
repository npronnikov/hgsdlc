package ru.hgd.sdlc.application.useractivity.port.out;

/**
 * Карантин читателя топика: запись, которую не принимает схема или которую база отвергла по содержимому,
 * сохраняется здесь, а смещение подтверждается.
 */
public interface UserActivityQuarantinePort {

    /**
     * Отвергнутая запись: где она лежит в топике, код причины и тело как есть — байтами, как оно пришло.
     * Текстовая колонка не годится: PostgreSQL не хранит в тексте нулевой знак, а такое тело тоже
     * приходится сохранять.
     */
    record Rejected(String topic, int partition, long offset, String reason, byte[] payload) {
    }

    /** Повтор той же записи (повторная доставка батча) второго ряда не создаёт. */
    void quarantine(Rejected record);
}
