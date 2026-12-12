# Проверка готовности к тестовому запуску

Пройдите этот checklist после настройки coding agent, SCM provider, тестового Project и каталога, но до запуска первого Flow.

## Платформа

- Backend readiness (`/actuator/health/readiness`) возвращает `UP`.
- Frontend открывается и выполняет login.
- В «Настройки → Мониторинг» есть воркер со статусом «Готов» (`READY`). Для стандартного локального запуска это `Worker Solo`.
- В `Overview` нет ошибки недоступности backend.
- Для production использован bootstrap-администратор; `admin / admin` не ожидается.

## Runtime

- В `Settings → Runtime` выбран нужный `coding_agent`.
- Launch command соответствует выбранному агенту.
- Команда запускается от имени пользователя процесса `standalone` или worker.
- Кнопка «Проверить агента» показала успешный запуск и хотя бы одну доступную модель.
- Workspace существует и доступен воркеру для записи.

## Каталог и проект

- Catalog repository настроен и импорт/repair завершён без ошибок.
- Ветка каталога совпадает с Runtime ID агента.
- Есть опубликованный совместимый Flow.
- Создана команда и Project либо используется доступный тестовый Project.
- Repository URL, default branch и SCM provider согласованы.

Следующий шаг: [выполнить тестовый Flow](../tutorials/run-sample-flow.md).

[Назад: тестовый каталог](../tutorials/test-catalog.md) · [К разделу](README.md)
