# SCM providers

SCM provider дает HG SDLC доступ к clone/fetch, веткам, commit/push и Pull Request. Настройка провайдера отделена от Project, чтобы один credential можно было контролируемо использовать в нескольких проектах.

## Поддерживаемые типы

Конфигурация приложения содержит адаптеры для GitHub, GitLab, Gitea/GitVerse, Bitbucket Server, Bitbucket Cloud и SourceCraft/source-control. Доступность конкретного типа зависит от сборки и сетевого доступа среды.

## Создание provider

В Settings → Git/SCM providers укажите:

- понятное имя;
- тип провайдера;
- API base URL — для публичного сервиса можно оставить default;
- API token с минимально необходимыми правами.

Токен после сохранения отображается маской. При редактировании не заменяйте его пустым значением случайно.

## GitLab

В Settings → Git/SCM providers выберите **GitLab**. Для GitLab.com используется API base URL `https://gitlab.com`; для собственного сервера укажите `https://gitlab.example.com`. Суффикс `/api/v4` добавляет адаптер при построении запросов. Если GitLab установлен под префиксом, укажите, например, `https://example.com/gitlab` и настройте `scm.providers.gitlab.ui-pr-path` и `api-pr-path` с этим префиксом, сохранив именованные группы `project` и `number`. HTTPS URL репозитория берите из GitLab; SSH URL сохраняет namespace проекта без веб-префикса установки.

Укажите username сервисной учетной записи и personal/project/group access token с правом `api` и доступом к нужному проекту. Username и token используются также для Git по HTTPS, поэтому учетная запись должна иметь права на чтение и push в рабочие ветки. Для SSH настройте ключ в среде выполнения; API token все равно нужен для Merge Request.

Поддерживаются репозитории во вложенных группах, например `https://gitlab.example.com/group/subgroup/project.git` и `git@gitlab.example.com:group/subgroup/project.git`. В режиме PR провайдер создает Merge Request, а при конфликте повторной публикации ищет открытый MR из того же проекта с теми же исходной и целевой ветками. После слияния или закрытия MR приложение обновляет статус публикации. Перенаправления после переноса проекта и ссылки пагинации обрабатываются только в пределах настроенного сервера и API-пути.

Если при fast-forward merge GitLab не возвращает merge/squash SHA, приложение проверяет, входит ли SHA исходной ветки в историю целевой ветки через `repository/merge_base`. Если подтвердить SHA нельзя (например, после автоматического rebase или удаления целевой ветки), публикация отмечается завершенной, а существующая общая логика сохраняет прежний `publishedCommitSha`. В таком случае это значение не гарантирует соответствие итоговому коммиту.

Тип включен в стандартной конфигурации. Чтобы отключить его, задайте `scm.providers.gitlab.enabled=false` (переменная окружения `SCM_PROVIDERS_GITLAB_ENABLED=false`).

Контракт запросов: [GitLab Merge requests API](https://docs.gitlab.com/api/merge_requests/); поддерживаемые токены: [REST API authentication](https://docs.gitlab.com/api/rest/authentication/); проверка SHA: [Repositories API — Get merge base](https://docs.gitlab.com/api/repositories/#get-merge-base).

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
