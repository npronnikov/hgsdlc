# SCM providers

SCM provider дает HG SDLC доступ к clone/fetch, веткам, commit/push и Pull Request. Настройка провайдера отделена от Project, чтобы один credential можно было контролируемо использовать в нескольких проектах.

## Поддерживаемые типы

Конфигурация приложения содержит адаптеры для GitHub, Gitea/GitVerse, Bitbucket Server, Bitbucket Cloud и SourceCraft/source-control. Доступность конкретного типа зависит от сборки и сетевого доступа среды.

## Создание provider

В Settings → Git/SCM providers укажите:

- понятное имя;
- тип провайдера;
- API base URL — для публичного сервиса можно оставить default;
- API token с минимально необходимыми правами.

Токен после сохранения отображается маской. При редактировании не заменяйте его пустым значением случайно.

## Подключение Project

В Project Settings выберите provider и добавьте Git URL репозитория. Убедитесь, что credential имеет:

- read для clone/fetch;
- write для branch/direct push, если эти режимы используются;
- право создавать и читать Pull Request для PR mode.

Для каталога отдельно задаются catalog repository, default branch и SCM provider в Settings.

## Безопасность

- Создавайте machine/service account, а не личный токен разработчика.
- Ограничивайте доступ нужными репозиториями.
- Не вставляйте токен в URL, Flow YAML или Project Rules.
- Ротируйте token и проверяйте audit после замены.
- Используйте защищенное сетевое соединение и корпоративный CA, если требуется.

## Диагностика

Сначала проверьте clone/read, затем push в тестовую ветку и создание PR. Ошибка checkout обычно связана с Git URL, credential или CA; ошибка публикации — с write/PR permissions, branch protection либо конфликтом.

[Назад: Project Rules](project-rules.md) · [К разделу](README.md) · [Далее: справочник](../reference/README.md)
