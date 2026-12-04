# Контрольная точка одноворкерного режима

Проверка пройдена 3 декабря 2026 года на PostgreSQL 16.6 и Java 21. Ревизия backend — `8c63d0349703325a1c5160e1beeb89ec57939f0c`. Дерево `backend/src/main` — `301e8d84e7683c41e0442264b3c8386fb3752ea9`. Проверены пути и байты всех 1 195 файлов в checkout и в отдельно собранной копии. SHA-256 исходного YAML — `04515b8394db851a4e554282f14b93d435353bd4414b00c595a35776843b9e23`.

| Цепочка | Реализации из закреплённого дерева |
|---|---|
| Импорт и сохранение Flow | `FlowService`, `FlowYamlParser`, `FlowValidator` |
| Создание и исполнение Run | `RunCreationFacade`, `RuntimeCommandService`, `RunLifecycleService`, `RunStepService`, оригинальные обработчики нод |
| Gate, обсуждения и артефакты | `GateDecisionService`, сервисы review, `RunStateTxService`, `GateTxService`, оригинальные сущности и репозитории |
| Workspace, Git и ACP | `RunWorkspaceBootstrap`, `RunPublishService`, `QwenCodingAgentStrategy`, `AcpRuntimeAdapter`, `AcpProcessManager`, планировщики и лимиты backend |
| PostgreSQL | Полная история Liquibase обеих сборок с одинаковыми маппингами `RunEntity` и связанных сущностей |

На обеих JVM выполнены `ai1 → requirements → ai2 → approval → ai2 → approval → verify-a → terminal`. Все восемь попыток имеют статус `SUCCEEDED`. Gate завершились с `SUBMITTED`, `REWORK_REQUESTED` и `APPROVED`. Совпали нормализованные строки Run, попыток, Gate, версий артефактов, Git-привязок и 82 событий аудита. Вторая версия YAML запущена на той же JVM и создала `app/src/command-b.txt` через `verify-b`. Обе команды проверили SHA-256 принятого `requirements.md` — `18fce51bfcd60da04065685061c2180592311b945863abb292c87d3dad190fdb`.

В корне checkout с Java 21 и `LAB_TEST_PG_BIN`, указывающей на `bin` PostgreSQL 16, воспроизведите проверку командами:

```bash
(cd backend && ./gradlew bootJar -PskipFrontend=true)
bash tools/run-worker-lab/runtime/build.sh baseline
python3 tools/run-worker-lab/runtime/verify.py --out tools/run-worker-lab/build/runtime-parity.json
```

Тестовый ACP-процесс обслуживает JSON-RPC по stdio. Импорт, пулы, процессы, команды, workspace, Git и PostgreSQL работают через оригинальный код. Отдельный прогон `verify.py --qwen` с установленным Qwen Code также завершился успешно. [Команда запуска и результаты](VERIFICATION.md#реальный-qwen-code)
