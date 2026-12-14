# Qwen Flow с задачей из MCP-тикета

[`ticket-over-mcp@1.0`](1.0/FLOW.yaml) читает `env.ticket_number`, вызывает инструмент `get_ticket` MCP-сервера `demo-ticket`, записывает ответ в `docs/ticket-result.txt` проекта и ждёт решения `human_approval`. [Метаданные](1.0/metadata.yaml) соответствуют агенту Qwen и оставляют Flow в статусе draft до публикации.

## Подготовка

1. Настройте Qwen и проект с Git-репозиторием.
2. Запустите удалённый MCP endpoint через [`mcp-http.sh`](../../../../testing/tools/mcp-server/mcp-http.sh). В Project Settings → MCP servers создайте включённый сервер с именем `demo-ticket` и вставьте [HTTP-конфиг](../../../../testing/tools/mcp-server/project-config.json) в поле Configuration JSON. Если Qwen работает на другой машине или в контейнере, замените URL на адрес, доступный агенту. Для `get_ticket` токен backend не требуется. [Описание запуска и защиты HTTP-сервера](../../../../testing/tools/mcp-server/README.md).
3. Импортируйте [`FLOW.yaml`](1.0/FLOW.yaml) вместе с [`metadata.yaml`](1.0/metadata.yaml). При необходимости замените в метаданных `team_code: Demo` и `platform_code: BACK` на значения вашей организации.
4. При запуске задайте `env`:

   ```json
   {"ticket_number":"DEMO-101"}
   ```

Сервер содержит демонстрационные тикеты `DEMO-101` и `DEMO-102`. Каждый возвращает задачу записать свой текст в `docs/ticket-result.txt`. Неизвестный номер возвращает ошибку инструмента; отсутствие `env.ticket_number` останавливает выполнение инструкции до вызова Qwen.

После выполнения проверьте файл в гейте и нажмите **Approve**. При **Rework** AI-нода повторно получает тот же тикет и перезаписывает файл.
