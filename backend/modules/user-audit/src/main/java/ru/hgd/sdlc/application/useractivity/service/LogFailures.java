package ru.hgd.sdlc.application.useractivity.service;

import java.sql.SQLException;

/** Сбой для журнала приложения без данных: класс исключения и состояние SQL, но не текст — в нём значения событий. */
public final class LogFailures {

    /** Насколько глубоко ищется состояние SQL: дальше причины повторяются по кругу либо к базе не относятся. */
    private static final int MAX_CAUSES = 8;

    private LogFailures() {
    }

    /** Код сбоя: класс исключения и — если среди его причин есть исключение базы — состояние SQL. */
    public static String code(Throwable failure) {
        if (failure == null) {
            return "none";
        }
        String state = sqlStateOf(failure);
        return state == null ? failure.getClass().getSimpleName()
                : failure.getClass().getSimpleName() + " SQLState " + state;
    }

    /** Сбой последним аргументом {@code log.*}: стек оригинала, сообщение — только код, без причин и текста. */
    public static Throwable safe(Throwable failure) {
        if (failure == null) {
            return null;
        }
        Described described = new Described(code(failure));
        described.setStackTrace(failure.getStackTrace());
        return described;
    }

    /** Состояние SQL ближайшего исключения базы в цепочке причин; null — база в сбое не участвует. */
    private static String sqlStateOf(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < MAX_CAUSES; depth++) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null && !sql.getSQLState().isBlank()) {
                return sql.getSQLState();
            }
            cause = cause.getCause() == cause ? null : cause.getCause();
        }
        return null;
    }

    /** Исключение только с кодом сбоя: без причин, без подавленных и без собственного стека. */
    private static final class Described extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private Described(String code) {
            super(code, null, false, false);
        }
    }
}
