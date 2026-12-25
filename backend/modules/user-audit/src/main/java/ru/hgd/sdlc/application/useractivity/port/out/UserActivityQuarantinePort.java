package ru.hgd.sdlc.application.useractivity.port.out;

/** Карантин читателя топика: запись, которую не принимает схема, сохраняется здесь, а смещение подтверждается. */
public interface UserActivityQuarantinePort {

    /** Отвергнутая запись: где она лежит в топике, код причины и тело как есть. */
    record Rejected(String topic, int partition, long offset, String reason, String payload) {
    }

    /** Повтор той же записи (повторная доставка батча) второго ряда не создаёт. */
    void quarantine(Rejected record);
}
