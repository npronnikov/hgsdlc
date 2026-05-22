# Запуск тестового Flow

Перед началом должны быть завершены [проверка платформы](../getting-started/first-run.md) и [импорт тестового каталога](test-catalog.md).

## 1. Создайте тестовый Project

1. Откройте Projects и создайте Project в своей команде.
2. Добавьте Git repository, с которым можно безопасно экспериментировать.
3. Задайте уникальный alias, например `main`.
4. Укажите default branch.
5. Выберите совместимый SCM provider с правами на создание тестовой ветки.
6. Добавьте минимальные Project Rules: команды сборки и тестов, ограничения на секреты и требования к стилю.

Не используйте production-репозиторий для первого запуска.

## 2. Запустите Flow

Платформенный оператор или `TEAM_MEMBER` использует Run Console; `PRODUCT_OWNER` запускает доступный Flow через Product Pipeline.

1. Выберите тестовый Project.
2. Выберите опубликованный smoke Flow текущего agent.
3. Сопоставьте repository aliases, если Flow их требует.
4. Выберите исходную и рабочую ветки.
5. Выберите модель из списка, полученного через ACP.
6. Укажите feature request, например: «Добавь небольшой текстовый файл `hello-hgsdlc.md` с описанием проекта и проверь его наличие командой».
7. Для первого опыта выберите Branch publication mode.
8. Подтвердите model replacements, если preflight предлагает замену.
9. Запустите Run.

## 3. Пройдите граф

Ожидаемый маршрут конкретной ветки может немного отличаться, но должен демонстрировать:

1. AI-нода анализирует запрос и создаёт первый Artifact.
2. Human Input просит дополнить данные; внесите ответ и нажмите Submit.
3. AI-нода со Skill изменяет тестовый repository.
4. Command node выполняет детерминированную проверку.
5. AI reviewer использует Subagent.
6. Dynamic router выбирает успешный путь либо rework.
7. На Human Approval проверьте diff, Artifact и node log.
8. При необходимости отправьте результат на rework с конкретным комментарием.
9. После Approve Run достигает terminal node.

## 4. Проверьте результат

В Run Console проверьте:

- итоговый Run status;
- фактическую модель каждой AI-ноды;
- node executions и число попыток;
- Artifact versions;
- изменения файлов и diff относительно base SHA;
- Audit events;
- token usage, если agent его сообщает;
- отсутствие секретов в logs и artifacts.

В Branch mode ожидается push рабочей ветки без создания PR. В Pull Request mode дополнительно проверяется созданный PR по каждому repository alias; Direct push используйте только в специально подготовленной ветке.

## Если Run остановился

| Ситуация | Где смотреть |
|---|---|
| Flow не виден | Catalog status, agent/branch compatibility |
| Модель заменена или недоступна | Launch summary и Runtime settings |
| Skill/Subagent не найден | Flow validation и Catalog |
| Command завершился с ошибкой | Node stderr/stdout и exit code |
| Artifact не создан | Node validation details |
| Run ожидает человека | Gate inbox / текущий Gate |
| Push или PR не выполнен | Publication status и SCM provider |

Полный список: [Ошибки и диагностика](../reference/errors.md).

[Назад: тестовый каталог](test-catalog.md) · [Далее: создание Flow](../flow-authoring/README.md)
