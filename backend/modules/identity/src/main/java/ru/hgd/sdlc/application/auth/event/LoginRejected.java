package ru.hgd.sdlc.application.auth.event;

/**
 * Вход по паролю отклонён. Пароля в событии нет.
 *
 * @param typedLogin   введённый логин в том виде, как его ввели
 * @param accountLogin сохранённый логин учётной записи, которую назвал введённый; null — записи нет
 * @param reason       стабильный код причины отказа
 */
public record LoginRejected(String typedLogin, String accountLogin, String reason) {
}
