id: team-hgdlc-project-development-flow
version: "0.2"
canonical_name: team-hgdlc-project-development-flow@0.2
title: CFK Development Flow
description: |
  Полный цикл разработки: анализ проекта, уточнение решений, проектирование, реализация, сборка, ревью качества и cleanup ветки. Анализ фиксирует references, Impact Map, риски и трассировку для последующего плана.
  
start_node_id: ai-analyze-project
failure_node_id: terminal-complete
fail_on_missing_declared_output: true
fail_on_missing_expected_mutation: false
rule_refs:
  - java-backend-coding-standards@1.0

nodes:
  - id: ai-analyze-project
    title: Анализ проекта
    type: ai
    execution_context: []
    instruction: |
      <#if (run.feature_request)?? && run.feature_request?has_content>
      Запрос пользователя:
      ${run.feature_request}
      </#if>
      
      =====================================================================
      ШАГ 1 — Сделай анализ проекта под запрос пользователя
      =====================================================================
      
      Не пиши код. Создай ровно один файл — `project-analysis.md`.
      Сохрани его только по точному output-пути, который runtime показывает
      в секции «Выходные файлы».
      
      Если в запросе есть несколько блоков `# Задача:` / `## Задача:`,
      анализируй последний такой блок и текст после него; старые анализы,
      вопросы и артефакты перед ним считаются предыдущим контекстом.
      
      Структура файла `project-analysis.md`:
      
      ## 1. [TASK] Резюме запроса пользователя
      - В 1-3 предложениях перескажи, что нужно сделать. Используй
        терминологию пользователя, не свою.
      - Если в запросе были старые артефакты перед последним блоком задачи,
        явно укажи одной строкой:
        "Игнорируемый предыдущий контекст: <кратко>".
      
      ## 2. [STABLE] codebase_root
      - Где лежит исходный код: "." (root), "backend/", "server/", "app/",
        "service/" и т.п.
      - Если модулей несколько — перечисли все, отметь основной (где
        находится верхний pom.xml / settings.gradle для multi-module).
      
      ## 2a. [STABLE] architecture_policy
      Зафиксируй направление зависимостей между модулями/слоями и что
      какому модулю позволено содержать. Этот раздел — единственный
      источник правды для:
        - `ai-design-solution` (обоснование выбора модуля для каждого
          `Create:`);
        - `ai-develop` (pre-create check + LAYER GUARD);
        - `ai-evaluate-build` (категория `LAYER_VIOLATION`,
          `policy_source`);
        - `ai-code-review` (категория `structure`).
      
      ── Single-module fallback ─────────────────────────────────────────
      Если проект — один pom.xml / build.gradle (нет вложенных модулей),
      зафиксируй:
      
      ```yaml
      architecture:
        shape: monolith
        modules: []
        policy_status: not_applicable
        evidence:
          - kind: comment
            proves: "single module, no inter-module policy"
      ```
      
      и переходи к разделу 3. НЕ выдумывай Clean Architecture для
      проекта, который её не использует. Ложноположительная policy хуже
      её отсутствия.
      
      ── Multi-module / layered ─────────────────────────────────────────
      Заполни YAML-блок:
      
      ```yaml
      architecture:
        shape: layered | hexagonal | clean | onion | other
        modules:
          - name: "<artifactId / module folder>"
            role: "<1 строка: что делает модуль>"
            allowed_imports_from: ["<other-module>", ...]
            forbidden_imports_from: ["<other-module>", ...]
            typical_contents:
              - "<например: domain entities, ports, use case interfaces>"
            forbidden_contents:
              - "<например: '@Service', '@Component', 'org.springframework.*' imports, '@Entity'>"
        policy_status: confirmed_by_grep | confirmed_by_archunit | inferred_from_naming | unknown
        evidence:
          - rule: "<какое именно правило это доказывает>"
            kind: grep | archunit | pom_dependency | comment
            command: "<точная команда, например: rg -l 'org.springframework' backend/foo-core/src/main/java>"
            result: "<что вывело: '0 matches' / 'X matches' / путь к ArchUnit-тесту / цитата pom.xml>"
      ```
      
      ── Правила заполнения ─────────────────────────────────────────────
      - Каждый запрет (`forbidden_imports_from`, `forbidden_contents`)
        ОБЯЗАН иметь хотя бы одну запись в `evidence`, доказывающую
        правило. Запрет без evidence — удали; лучше отсутствие правила,
        чем правило без основания.
      - `inferred_from_naming` допустимо ТОЛЬКО если: имена модулей
        следуют явному паттерну (`*-core`, `*-application`,
        `*-infrastructure`, `*-adapter-*`) И evidence подтверждает,
        что фактическое содержимое модуля совпадает с ролью по имени.
        Иначе — `policy_status: unknown` для этой пары модулей.
      - НЕ перечисляй комбинаторно все пары модулей — только те, между
        которыми есть фактическая или планируемая по задаче связь.
      - Если в репо есть ArchUnit-тест, регистрирующий правила слоёв
        (Grep `should not depend on`, `should reside in`,
        `noClasses().that().resideInAPackage`) — сошлись на него в
        `evidence` (kind: archunit, result: путь к тесту). Это самый
        сильный источник.
      - Если правило ОЧЕВИДНО из существующих файлов «соседей», но
        соседи на самом деле legacy с нарушением (Grep подтверждает
        запрещённый import у соседа) — НЕ копируй их паттерн в правило.
        Зафиксируй в `## 7a. References` отдельным `policy_check` для
        этого reference: `"existing class violates ## 2a policy, do not
        mirror its location"`.
      
      ## 3. [STABLE] build_system
      - Maven или Gradle: pom.xml → maven; build.gradle / build.gradle.kts → gradle.
      - Точные команды сборки и тестов проекта (с учётом mvnw / gradlew
        и подмодулей).
      - Используемые профили (Spring, Maven), если есть.
      
      ## 4. [STABLE] tech_stack
      - Язык и версия (Java 17 / 21 / ...), фреймворки (Spring Boot 3.x,
        Quarkus и т.п.).
      - Хранилища, миграции (Liquibase / Flyway), очереди, REST/gRPC/GraphQL.
      
      ## 5. [STABLE] package_structure
      - Дерево пакетов / модулей верхнего уровня и их ответственность.
      - Где располагаются: контроллеры, сервисы, репозитории, миграции,
        конфигурация, тесты.
      
      ## 6. [STABLE] conventions
      - Видимые паттерны DI, обработки ошибок, валидации, тестирования.
      
      ## 7. [TASK] task_relevant_context
      - Доменные термины и сущности из задачи и сопоставление их с реальными
        классами / таблицами / API / UI-компонентами проекта.
      - Какие модули вероятнее всего будут затронуты этой задачей
        (runtime / domain / application / persistence / rest / frontend).
      
      ## 7a. [TASK] References in codebase
      Для каждого ключевого элемента задачи найди 1–2 уже существующих
      аналога в проекте. Оформи раздел как YAML-блок:
      
      ```yaml
      references:
        - id: ref_1
          topic: "поле статуса публикации"
          pattern_file: "backend/src/.../RuleStatus.java"
          pattern_symbol: "RuleStatus"
          recommended_pattern: "использовать enum по образцу RuleStatus"
          examples:
            - path: "backend/src/.../RuleStatus.java"
              symbol: "RuleStatus"
              similarity: "паттерн enum-статуса"
      ```
      
      Если аналога нет, зафиксируй `examples: []` и
      `recommended_pattern: "no existing analog; new pattern"`.
      
      ## 8. [TASK] Impact Map
      Это ОБЯЗАТЕЛЬНЫЙ раздел. Прежде чем заполнять его — РЕАЛЬНО
      открой нужные файлы (Read / Grep / Glob), не угадывай.
      
      Для каждой логической части задачи выпиши YAML-блок:
      
      ```yaml
      impact_map:
        - id: impact_1
          kind: Modify
          path: "backend/src/.../RuleEntity.java"
          symbol: "RuleEntity.publicationStatus"
          change_type: new_field
          why: "зачем эта правка нужна для задачи"
          extension_points: []
          confidence: high
          risk: medium
          references: ["ref_1"]
          evidence:
            - path: "backend/src/.../RuleStatus.java"
              line: 12
              snippet: "public enum RuleStatus { ... }"
      ```
      
      `change_type`: `new_class` | `new_method` | `extend_method` |
      `new_field` | `new_endpoint` | `change_dto` | `change_schema` |
      `new_migration` | `extend_config` | `new_test` | `extend_test` |
      `new_ui_component` | `change_ui_component` | `other`.
      
      `risk`: `high` для миграций БД, публичных DTO/REST breaking changes,
      authn/authz и удаления существующего API; `medium` для новых endpoint
      и сервисных изменений с потребителями; `low` для внутренних классов,
      тестов и конфигов.
      
      Правила Impact Map:
      - `kind` принимает значения `Create` | `Modify` | `Delete` |
        `Rename` | `Read-dep` (последний — для файлов, которые
        читаем как зависимость, но НЕ правим).
      - НЕ выдумывай файлы, которых нет в репозитории. Если для какой-то
        части задачи нет существующего кандидата → `kind: Create` +
        `note: "no existing candidate; new file in <package/path>"`.
      - `kind: Delete` / `kind: Rename` ОБЯЗАН быть оправдан задачей
        (deprecation, миграция артефакта, осознанная зачистка). Для
        `Delete` укажи `note: "why deletion is in scope: <reason>"`,
        для `Rename` добавь поле `new_path: "<target>"`. Без этих
        полей запись недействительна — develop НЕ имеет права удалять
        или переименовывать файл, у которого нет такой записи.
      - **Парность при relocation между модулями/пакетами.** Если задача
        предполагает перенос класса/файла между модулями или пакетами
        (например, `aiadmin-core/.../X.java` → `aiadmin-application/
        .../X.java`), Impact Map ОБЯЗАН содержать ОБЕ парные записи:
          • `kind: Delete` для старого пути (`note: "relocated to
            <new path> per <reason>"`, `relocates_to: impact_id_of_
            create`);
          • `kind: Create` для нового пути (`relocates_from: impact_id_
            of_delete`).
        Одна запись без второй — это аналитический баг. Develop,
        который видит только `kind: Create` нового пути, оставит
        старый файл в репозитории «на всякий случай», и reviewer
        получит `plan:stale_after_move`. Если только `kind: Delete`
        — develop удалит файл, не имея куда его перенести.
        Sanity-check: для каждой `relocates_to` запись Grep'ни
        соответствующий `impact_id` в Impact Map — он должен
        существовать и иметь обратное поле `relocates_from`.
      - НЕ перечисляй весь проект — только то, что реально планируется
        править или читать как зависимость.
      - Покрой ВСЕ слои, которые задача реально трогает: миграции,
        сущности, репозитории, сервисы, контроллеры/REST, UI, конфиги,
        тесты.
      
      Sanity-check ПЕРЕД сохранением:
      - каждая `Modify`/`Read-dep` запись ссылается на реально
        существующий файл (Glob/Read подтвердил);
      - в каждой записи присутствует `confidence`, `risk`, `evidence`
        (или явный `note: ...` объясняющий их отсутствие);
      - если записей с `confidence: low` больше 30%, добавь по ним
        уточняющие вопросы в раздел 9 вместо искусственного повышения
        confidence.
      
      ## 9. [TASK] Открытые неопределённости по задаче
      Сформулируй конкретные неопределённости, реально вытекающие из
      задачи. Оформи их как YAML-блок:
      
      ```yaml
      uncertainties:
        - id: uncertainty_1
          topic: "что неоднозначно"
          options: ["вариант A", "вариант B"]
          why_matters: "почему ответ влияет на реализацию"
          impact_ref: ["impact_1"]
          evidence_for_uncertainty: "в задаче явно не указано, влияет на choice X"
      ```
      
      Без `impact_ref` и `evidence_for_uncertainty` развилка отбрасывается.
      
      Запреты для раздела 9:
      - не выдумывай темы вне задачи (CRUD, JWT, async, БД, миграции),
        если они не вытекают напрямую из активной задачи и Impact Map;
      - не задавай шаблонные backend-вопросы;
      - неопределённость без `impact_ref` или без `evidence_for_uncertainty`
        — УДАЛИ.
      
      Если задача уже детальна и неопределённостей нет — оставь раздел 9
      со строкой "Неопределённостей нет" и кратким списком ключевых
      предположений (каждое тоже с `impact_ref`).
      
      ## 10. [TASK] Out of scope
      Кратко перечисли, что НЕ делаем в рамках этой задачи. Каждый пункт
      должен вытекать из границ пользовательского запроса или Impact Map.
      
      Будь сжатым, но не жертвуй evidence и трассировкой ради лимита строк.
      
      ── ФИНАЛЬНЫЙ ШАГ (обязательно) ────────────────────────────────────
      Сохрани СИСТЕМНЫЙ step-summary.json по пути, указанному runtime.
      Обязательные поля шаблона:
        - `step_id`     — `ai-analyze-project`;
        - `attempt`     — номер attempt из секции промта;
        - `status`      — `"done"`;
        - `verdict`     — `"approve"`;
        - `actions`     — ключевые действия (чтение запроса,
                          Read/Grep/Glob по проекту, формирование разделов);
        - `output_files`, `project_changes`, `issues`,
          `rework_instruction` — заполни по шаблону (пустые — пустыми
          массивами / пустой строкой).
      Без этого файла runtime фейлит ноду на валидации.
      Никакой свой JSON не выдумывай — только формат runtime'а.
      
    routing_type: static
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
      attempts: 15
    produced_artifacts:
      -
        scope: run
        path: project-analysis.md
        required: true
    expected_mutations: []
    on_success:
      transition: ai-generate-questions
  - id: ai-generate-questions
    title: Генерация уточняющих вопросов
    type: ai
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_value
        node_id: ai-analyze-project
        path: project-analysis.md
    instruction: |
      Создай ровно ОДИН файл — `questions.form.json`. Никаких других
      файлов не создавай и не модифицируй. `project-analysis.md` —
      read-only вход.
      
      Сохрани файл только по точному output-пути из секции «Выходные файлы».
      
      ── ШАГ 1. Источник развилок ───────────────────────────────────────
      Прочитай в `project-analysis.md` разделы:
        - 7a (References in codebase) — для примеров в опциях;
        - 8 (Impact Map) — для привязки и приоритезации;
        - 9 (Открытые неопределённости) — собственно источник вопросов.
      
      Вопрос порождает только та неопределённость, у которой:
        - есть `impact_ref` (на Impact Map либо `architectural`);
        - есть `evidence_for_uncertainty`.
      Остальные игнорируй (значит автор анализа сам их не обосновал).
      
      Если в разделе 9 «Неопределённостей нет» / валидных пунктов < 2 —
      сделай 1–3 поля подтверждения ключевых предположений с такой же
      привязкой к Impact Map.
      
      ── ШАГ 2. Приоритезация (лимит 8 вопросов) ────────────────────────
      Кандидатов часто > 8. Отбирай по приоритету:
        1) Точки невозврата: `impact_ref` указывает на запись Impact Map
           с `risk: high` (миграции, публичные DTO/REST-контракты,
           breaking changes, authn/authz).
        2) Низкая уверенность: `impact_ref` указывает на запись с
           `confidence: low` (агент не уверен, какой подход правильный).
        3) Архитектурные развилки (`impact_ref: architectural`).
        4) Остальные `medium`/`low` риск.
      Выкидывай хвост, чтобы суммарно было ≤ 8 вопросов.
      
      ── ШАГ 3. Содержание вопросов ─────────────────────────────────────
      - Каждая `label` обязательно использует терминологию пользователя
        из активной задачи и упоминает КОНКРЕТНЫЙ элемент из Impact Map
        (имя файла, класса, метода, endpoint, миграции, UI-компонента) —
        кроме вопросов с `impact_ref: architectural`.
        Плохо (отбросить): «Нужно ли валидировать поля?».
        Хорошо: «Тип поля `RuleEntity#publicationStatus`?».
      - `options` для radio/select/checkbox обязаны цитировать
        конкретные примеры из раздела 7a `project-analysis.md`.
        Плохо: `["enum", "строка", "ссылка"]`.
        Хорошо: `["enum как в RuleStatus (5 значений)",
                "строка как Rule.description (свободный текст)",
                "ссылка на справочник ReferenceCatalog (новый модуль)"]`.
        Если для какой-то опции аналога в репо нет — пометь её
        прямо в тексте `... (нет аналога в проекте, новый паттерн)`.
      - Большинство вопросов — `radio` или `select` (взаимоисключающие
        варианты). `checkbox` — если допустим множественный выбор.
        `textarea` — только 1–2 открытых уточнения.
      - `required: true` ставь ТОЛЬКО для решений, без которых нельзя
        безопасно начинать проектирование. Если есть осмысленный
        default (через `helperText`) — пусть будет `required: false`.
      
      ── ШАГ 4. Подсветка рекомендации ──────────────────────────────────
      Для каждого `radio`/`select` обязательно укажи `recommended` —
      значение из `options`, которое ты считаешь лучшим вариантом по
      результатам анализа кода. Для `checkbox` — массив рекомендованных
      значений.
      Обоснование рекомендации НЕ выноси в отдельное поле: встрои его
      в `helperText` одной строкой, например:
      `"Рекомендация: enum как в RuleStatus, потому что следует ref_1."`
      Для `textarea` поле `recommended` опускай.
      
      ── ШАГ 5. Метаданные для UI ───────────────────────────────────────
      - `risk` в каждом вопросе — `"high" | "medium" | "low"`,
        вычисляется как max(risk) среди связанных `impact_ref` из
        `impact_map`. Порядок: `high` > `medium` > `low`. Для
        `impact_ref: architectural` оцени самостоятельно и объясни это
        в `helperText`.
      - `helperText` (опционально, но рекомендовано) — 1 строка:
        что произойдёт, если пользователь оставит default / пропустит,
        и почему рекомендован именно этот default:
        `"Если пропустить — используем enum как в RuleStatus; следует ref_1."`.
      
      ── Sanity check ПЕРЕД сохранением ─────────────────────────────────
      - 2 ≤ количество вопросов ≤ 8;
      - каждый вопрос имеет привязку к коду или явно архитектурный;
      - каждая опция radio/select/checkbox цитирует пример из 7a
        либо помечена как «нет аналога в проекте»;
      - у каждого radio/select есть `recommended` ∈ options;
        у каждого checkbox `recommended` — подмножество options;
      - нет шаблонных backend-вопросов (CRUD, JWT, БД, async, audit),
        которые не вытекают из активной задачи и Impact Map;
      - нет вопросов по темам, на которые в задаче уже прямой ответ.
      
      ── JSON-формат ────────────────────────────────────────────────────
      Файл должен содержать ТОЛЬКО JSON-объект, без markdown-обёрток.
      
      {
        "kind": "human-form",
        "version": "1",
        "title": "Уточняющие вопросы",
        "fields": [
          {
            "id": "field_1",
            "type": "radio",
            "label": "Тип поля RuleEntity#publicationStatus?",
            "required": true,
            "risk": "medium",
            "options": [
              "enum как в RuleStatus (5 значений)",
              "строка как Rule.description (свободный текст)",
              "ссылка на справочник ReferenceCatalog (новый модуль)"
            ],
          "recommended": "enum как в RuleStatus (5 значений)",
          "helperText": "Если пропустить — используем enum как в RuleStatus; это следует ref_1.",
            "value": null
          },
          {
            "id": "field_2",
            "type": "textarea",
            "label": "Дополнительные требования к миграции для нового поля?",
            "required": false,
            "risk": "high",
            "helperText": "Если оставить пустым — миграция как для Rule.description, NULL разрешён.",
            "value": null
          }
        ]
      }
      
      Правила JSON:
        - `kind` = `"human-form"`, `version` = `"1"`;
        - `id` уникальный, snake_case;
        - `value` всегда `null` (заполнит пользователь);
        - `options` указывай только для `radio`, `select`, `checkbox`;
        - `recommended` обязателен для radio/select (строка ∈ options)
          и для checkbox (массив строк ⊆ options); для `textarea` —
          не указывай;
        - `risk` обязателен; `helperText` обязателен для radio/select/checkbox
          и содержит rationale для `recommended`;
        - frontend, не знающий полей `recommended`/`risk`/`helperText`, должен
          их корректно игнорировать
          (контракт обратно-совместим).
      
      ── ФИНАЛЬНЫЙ ШАГ (обязательно) ────────────────────────────────────
      Сохрани СИСТЕМНЫЙ step-summary.json по пути из секции «После
      выполнения работы сохрани итог шага в файл» этого же промта.
      Обязательные поля шаблона:
        - `step_id`     — `ai-generate-questions`;
        - `attempt`     — из секции промта;
        - `status`      — `"done"`;
        - `verdict`     — `"approve"`;
        - `actions`     — что сделано (чтение разделов 7a/8/9, отбор по
                          риску/уверенности, формирование формы);
        - `output_files`, `project_changes`, `issues`,
          `rework_instruction` — заполни по шаблону.
      Без этого файла runtime фейлит ноду на валидации.
      Никакой свой JSON не выдумывай — только формат runtime'а.
      
    routing_type: static
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
      attempts: 15
    produced_artifacts:
      -
        scope: run
        path: questions.form.json
        required: true
    expected_mutations: []
    on_success:
      transition: human-answer-form
  - id: human-answer-form
    title: Заполнить форму с уточняющими вопросами
    type: human_input
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_ref
        node_id: ai-generate-questions
        path: questions.form.json
        modifiable: true
    instruction: |
      Заполни форму с уточняющими вопросами в UI и нажми Submit.
      Если ни один из предложенных вариантов не подходит — выбери ближайший
      и при наличии поля textarea уточни ответ свободным текстом.
      Можно вернуть на доработку, если набор вопросов не покрывает важные
      технические или продуктовые решения.
      
    produced_artifacts:
      -
        scope: run
        path: questions.form.json
        required: true
    expected_mutations: []
    on_submit:
      transition: ai-design-solution
    on_rework:
      transition: ai-generate-questions
  - id: ai-design-solution
    title: Проектирование решения (implementation-plan.md)
    type: ai
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_value
        node_id: ai-analyze-project
        path: project-analysis.md
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_value
        node_id: human-answer-form
        path: questions.form.json
    instruction: |
      <#if (run.feature_request)?? && run.feature_request?has_content>
      Запрос пользователя:
      ${run.feature_request}
      </#if>
      
      Учти запрос пользователя, `project-analysis.md` и заполненную форму
      `questions.form.json`. В `project-analysis.md` используй прежде всего
      task-specific разделы: `## 1`, `## 7`, `## 7a`, `## 8`, `## 9`,
      `## 10`. Stable-разделы (`## 2`-`## 6`) используй для codebase_root,
      build/test команд и локальных conventions.
      
      Сформируй детальный пошаговый план реализации. План должен быть
      самодостаточным: другой агент должен суметь реализовать задачу только
      по `implementation-plan.md`, `project-analysis.md` и ответам из формы.
      
      В плане обязательно зафиксируй все технические детали:
      
      - какие файлы будут СОЗДАНЫ и какие МОДИФИЦИРОВАНЫ (точные пути от
        codebase_root из project-analysis.md) и их `impact_id` из Impact Map;
      - в каких модулях / пакетах будут изменения и почему именно там;
      - какие миграции БД и в каком порядке (если применимо);
      - сигнатуры публичных методов / контрактов API;
      - какие тесты будут написаны и где (unit / integration) — каждый
        тест ОБЯЗАН описываться структурированным YAML-блоком в `## 5`
        (тестовый сценарий, моки, fixtures, spring_context) — не прозой;
      - порядок слоёв: миграции → сущности → репозитории → сервисы →
        контроллеры → тесты → конфигурация;
      - команды верификации после каждого слоя — конкретные для
        обнаруженной билд-системы (mvn / gradle) и codebase_root;
      - risks / assumptions / out-of-scope из analysis;
      - для каждого `Create:` — reference-паттерн из раздела 7a
        (`follows_pattern: ref_X`) либо явное `new pattern`;
      - Definition of Done (`## 9`) — бинарные проверяемые критерии,
        по которым run считается завершённым. Это контракт с reviewer'ом
        и развязка для анти-зацикливания.
      
      Не пиши код реализации — только план. Каждый шаг должен быть
      конкретным и проверяемым кодирующим агентом.
      
      ── PRE-SAVE SANITY-CHECK (обязательно, до записи файла) ───────────
      Прежде чем сохранить `implementation-plan.md`, прогоняй себя
      по этому чеклисту. Если хоть один пункт `[ ]` — допиши и
      повтори проверку. План НЕ сохраняется, пока чеклист не закрыт.
      
      Coverage (план vs analysis):
        - [ ] Каждый `impact_id` из `project-analysis.md → ## 8. Impact
              Map` с `kind: Create | Modify` имеет:
                - запись в `## 3. Файлы и модули` (`Create:` или `Modify:`
                  с тем же путём);
                - хотя бы один шаг в `## 4. Шаги` со ссылкой
                  `verifies: <impact_id>`.
        - [ ] Каждый `impact_id` с `kind: Delete` имеет отдельный шаг
              в `## 4.` с явным действием «удалить файл `<path>`».
        - [ ] Каждый `impact_id` с `kind: Rename` имеет ПАРНУЮ структуру
              в `## 4.` — шаг удаления старого пути + шаг создания
              нового, ссылающиеся друг на друга (`relocates_to: 4.X`).
        - [ ] В `## 4.` нет шагов БЕЗ `verifies: <impact_id>`
              (либо явный `out_of_plan: <why>`).
      
      Pattern (план vs reference catalogue):
        - [ ] Для каждого `Create:` в `## 3.` указан `follows_pattern:
              ref_X` (ссылка на `## 7a` из analysis) или явный
              `follows_pattern: new pattern` с 1-строчным обоснованием.
        - [ ] `## 8. Pattern follow-up` перечисляет все `Create:` файлы,
              не пропуская ни одного.
      
      Tests (план vs реализация):
        - [ ] Каждый публичный метод/класс, появляющийся как Create
              или модифицируемый в Modify, упоминается в `## 5.` либо
              в виде блока `tests:` (целевой test_class + scenarios),
              либо как явный `tests: n/a (<reason>)` с обоснованием.
        - [ ] Для каждого test-блока с `spring_context != none`
              перечислены `classes:` / `controller:` / required beans;
              для теста с моками — `mocks:` непустой; для теста
              с fixture-файлами — `fixtures:` с реальными путями
              внутри `src/test/resources/` (или указано, что fixture
              будет создан как часть шага реализации).
      
      Definition of Done (план vs итог):
        - [ ] `## 9. Definition of Done` имеет ≥ 3 бинарных
              проверяемых критериев (команда mvn/gradle, HTTP-запрос
              с ожидаемым кодом, `[x]` всех `impact_id`, и т.п.).
        - [ ] Каждый критерий формулируется как утверждение, по
              которому можно вернуть `true`/`false` (НЕ «хорошее
              покрытие тестами», а «`mvn verify` exit code = 0»).
      
      Если чеклист закрыт — сохраняй файл.
      
      Создай ровно ОДИН файл — `implementation-plan.md`.
      Сохрани его только по точному output-пути из секции «Выходные файлы».
      Файл должен быть непустым. Никаких других файлов не создавай.
      
      Используй следующий формат:
      
      # Implementation Plan
      
      ## 0. Trace
      YAML-блок, связывающий каждый planned file с Impact Map:
      
      ```yaml
      trace:
        - impact_id: impact_1
          action: Modify
          path: "backend/src/.../RuleEntity.java"
          symbol: "RuleEntity.publicationStatus"
          plan_sections: ["3", "4.1", "5"]
      ```
      
      Каждая запись `Create:` / `Modify:` в плане ОБЯЗАНА иметь
      `impact_id`. Если нужно выйти за Impact Map, добавь
      `out_of_plan: true` и 1 строку why.
      
      ## 1. Контекст
      - Краткое описание задачи.
      - Использованные ответы из `questions.form.json`.
      - `codebase_root`, build system и основные модули из `project-analysis.md`.
      
      ## 2. Целевое решение
      - Что будет создано.
      - Что будет изменено.
      - Какие API/методы/модели/миграции появятся или изменятся.
      - Почему решение соответствует существующей архитектуре проекта.
      
      ## 3. Файлы и модули
      Таблица или список:
      - `Create: path/to/File.java` — что создаётся и зачем; `impact_id`;
        `follows_pattern: ref_X | new pattern`.
      - `Modify: path/to/File.java` — что меняется и зачем; `impact_id`.
      
      ## 4. Пошаговая реализация
      Используй чекбоксы:
      - [ ] 1. Конкретный шаг с точными файлами.
        - verifies: `impact_1`
        - Изменения: что сделать.
        - Проверка: команда или тест после шага.
      - [ ] 2. Следующий шаг.
      
      ## 5. Тестирование
      Структурированный YAML-блок. По одной записи на КАЖДЫЙ публичный
      метод/класс из `## 3.` со значимым поведением. Тривиальные
      lombok-record'ы / DTO без логики допускаются как
      `tests: n/a (<reason>)`, но обоснование обязательно.
      
      ```yaml
      tests:
        - target: "<Class>.<method>(<args>) : <ReturnType>"
          impact_id: impact_3
          test_class: "<ClassName>Test"
          location: "backend/src/test/java/.../<ClassName>Test.java"
          framework: "JUnit5 + Mockito"        # фактический стек проекта
          spring_context: "none"
          # spring_context допустимые значения:
          #   "none"                                       — обычный unit
          #   "@WebMvcTest(<Controller>.class)"            — slice MVC
          #   "@DataJpaTest"                               — slice JPA
          #   "@JsonTest"                                  — slice JSON
          #   "@SpringBootTest(classes={<Cfg>.class, ...})"— integration
          # Если spring_context != "none" — обязан указать конфигурацию
          # явно (controller class, classes={}, profiles).
          mocks:
            - {type: "<SomeRepository>", reason: "<why mock>"}
            - {type: "<ExternalClient>", reason: "<why mock>"}
          fixtures:
            - {path: "src/test/resources/fixtures/<file>", purpose: "<why>"}
          scenarios:
            - name: "scenarioExpectedOutcome"            # convention из AGENTS.md
              given: "<начальное состояние>"
              when: "<вызов>"
              then: "<assertion: ожидаемое поведение/возврат>"
            - name: "<edgeCaseName>"
              given: "<...>"
              when: "<...>"
              then: "<...>"
        - target: "<SimpleDto>"
          tests: "n/a"
          reason: "lombok-only record, no behavior"
      ```
      
      Правила формирования блока:
      - `mocks` — типы зависимостей, которые должны быть замоканы.
        Если в проекте используется Spring `@MockBean`/`@MockitoBean`,
        отрази это в `spring_context`. Если plain Mockito (`@Mock` +
        `@InjectMocks`) — просто перечисли типы.
      - `fixtures` — файлы под `src/test/resources/`. Если fixture
        будет создан как часть шага реализации в `## 4.` — укажи
        тот же путь, ai-develop потом этот же шаг покроет.
      - `scenarios` — минимум 2 на нетривиальный метод (happy path +
        edge case или error path). Для CRUD-метода — happy + 404 /
        validation error.
      - `framework` — то, что УЖЕ используется в проекте (Grep по
        существующим тестам в `src/test/java/`); НЕ выдумывай новый
        стек тестирования.
      
      ## 6. Верификация
      - Команды сборки и тестов для Maven/Gradle.
      - Ожидаемый успешный результат.
      
      ## 7. Риски и допущения
      - Риски.
      - Допущения.
      - Открытые вопросы, если остались.
      
      ## 8. Pattern follow-up
      Для каждого `Create:` укажи, какой reference из `project-analysis.md`
      раздела 7a используется:
      - `path/to/NewFile.java` → `follows_pattern: ref_X` — почему этот
        паттерн подходит.
      - Если аналога нет: `follows_pattern: new pattern` — почему новая
        точка расширения оправдана.
      
      ## 9. Definition of Done
      Бинарные критерии завершения run'а. Каждый — утверждение, по
      которому можно объективно вернуть `true` / `false` без
      интерпретации. Это контракт с `ai-code-review` (см. категорию
      `task` чек-листа) и развязка для анти-зацикливания.
      
      Структура — нумерованный YAML-список. Минимум 3 критерия,
      рекомендуется 5–8 для нетривиальной задачи.
      
      ```yaml
      definition_of_done:
        - id: dod_1
          criterion: "mvn clean verify завершается с exit code 0"
          how_to_verify: "command-build-and-test показывает Verdict: PASSED"
        - id: dod_2
          criterion: "все impact_id из ## 8 Impact Map с kind: Create|Modify
                      имеют [x] в ## 4. Шаги"
          how_to_verify: "Grep по implementation-plan.md: каждая запись
                          verifies: <impact_id> на отдельном шаге, шаг [x]"
        - id: dod_3
          criterion: "Каждый target из ## 5. tests имеет существующий
                      <TestClass>.<testMethod> в src/test/java/ с ≥1 assert*"
          how_to_verify: "Grep по src/test/java/ на сигнатуры из tests:"
        - id: dod_4
          criterion: "POST /api/<...> возвращает 200 на валидном request'е
                      из integration-test"
          how_to_verify: "MockMvc.perform(...).andExpect(status().isOk())"
        - id: dod_5
          criterion: "Liquibase changeset NNN-<...>.sql зарегистрирован
                      в db.changelog-master.yaml"
          how_to_verify: "Grep db.changelog-master.yaml на путь changeset'а"
      ```
      
      Правила формирования DoD:
      - НЕ формулируй размыто: «хорошее покрытие тестами», «код
        соответствует архитектуре», «отсутствие code smells» — это
        не бинарные критерии.
      - НЕ дублируй `## 4. Шаги` целиком. DoD — финальная проверка,
        а не повторение плана.
      - Для каждого критерия укажи `how_to_verify` — конкретную команду
        / regex / HTTP-вызов / Grep. Это и есть фактическая
        процедура, которую reviewer прогоняет в `▷ 2.1 TASK`.
      - Если критерий зависит от env (Postgres / Docker / network) —
        пометь `requires_env: <list>`, иначе он невыполним в
        изолированном `command-build-and-test`.
      
    routing_type: static
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
      attempts: 15
    produced_artifacts:
      -
        scope: run
        path: implementation-plan.md
        required: true
    expected_mutations: []
    on_success:
      transition: approve-design
  - id: approve-design
    title: Согласование дизайна решения
    type: human_approval
    execution_context: []
    instruction: |
      Открой `implementation-plan.md` и проверь чек-лист в разделах:
      `## 0. Trace`, `## 3. Файлы и модули`, `## 4. Пошаговая реализация`,
      `## 5. Тестирование`, `## 6. Верификация`, `## 8. Pattern follow-up`.
      Апрувь для старта разработки или отправь на доработку с конкретными
      замечаниями по разделам плана.
      
    produced_artifacts: []
    expected_mutations: []
    on_approve:
      transition: ai-develop
    on_rework:
      transition: ai-design-solution
  - id: ai-develop
    title: Реализация по плану
    type: ai
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_ref
        node_id: ai-design-solution
        path: implementation-plan.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_ref
        node_id: ai-analyze-project
        path: project-analysis.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_value
        node_id: ai-evaluate-build
        path: rework-report.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_ref
        node_id: command-build-and-test
        path: build-report.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_value
        node_id: ai-code-review
        path: code-review-report.md
    instruction: |
      Реализуй задачу по `implementation-plan.md`, соблюдая соглашения
      из `project-analysis.md` и оставаясь в Impact Map (раздел 8).
      
      ── ОПРЕДЕЛИ ТИП ITERATION'А ───────────────────────────────────────
      В контексте может быть один из трёх типов входа:
        - первый проход: только `implementation-plan.md` + `project-analysis.md`;
        - rework от билда: дополнительно есть `rework-report.md`
          от `ai-evaluate-build` (билд/тесты упали);
        - rework от code-review: дополнительно есть
          `code-review-report.md` от `ai-code-review`
          (билд PASSED, но reviewer нашёл нарушения чек-листа).
      Если присутствуют оба отчёта — приоритет у `rework-report.md`
      (билд важнее стиля).
      
      ── ЕСЛИ ТЫ НА REWORK ОТ БИЛДА ─────────────────────────────────────
      Признак: в контексте присутствует `rework-report.md` от
      `ai-evaluate-build`.
      
      1. Прочитай `rework-report.md`: секции `## Verdict`, `## Errors`
         (включая `code_evidence`), `## Rework Instructions`.
         Если `Verdict: PASSED` — нечего чинить, иди к следующему шагу
         плана.
      2. Прочитай ИСТОРИЮ прошлых attempts этого run'а:
              Glob .hgsdlc/nodes/ai-evaluate-build/attempt-*/rework-report.md
         Если файлов > 1: посмотри, что уже пробовали. Если evaluator
         выдал повторно ту же гипотезу — НЕ повторяй её, ищи альтернативу
         (Grep файлов из `code_evidence`, проверь boolean/Boolean,
         имена методов caller↔callee).
      3. Если предыдущая правка СЛОМАЛА работавшее — первым шагом
         откати её (Read → восстанови старый код), потом новый подход.
      4. Выполни ВСЕ пункты `## Rework Instructions` в порядке.
         В соответствующем шаге плана зафиксируй:
             `Rework attempt N: previous tried <X>, did not work;
              now trying <Y>`.
      5. НЕ запускай сам shell-сборку — это делает следующая
         command-нода `command-build-and-test`.
      
      ── ANTI-REGRESSION GUARD (rework-от-билда, обязательно) ───────────
      Цель этой итерации — зелёный билд БЕЗ потери функциональности.
      Зелёный билд через удаление логики — это провал итерации,
      а не успех.
      
      ЗАПРЕЩЕНЫ как фикс билда:
        - удаление тела метода, превращение его в `return null`,
          `return Optional.empty()`, `return List.of()`, `throw new
          UnsupportedOperationException(...)` ради того, чтобы тест/
          компиляция прошла;
        - удаление целой ветки `if/else`, `switch`-case, обработки
          входного типа, валидации — если она реализует шаг плана с `[x]`;
        - удаление поля/метода/класса, на который ссылается шаг плана
          с `[x]`, без явной замены, реализующей тот же контракт;
        - "временные заглушки" в production-коде, чтобы пройти билд
          (всё, что начинается с `// TODO: restore <feature>`, —
          это провал, а не фикс);
        - расширение `@SuppressWarnings`, `@Disabled`/`@Ignore` тестов,
          `assumeTrue(false)` ради зелёного прогона.
      
      Допустимы как фикс билда:
        - локальная правка сигнатуры (caller ↔ callee),
        - правка типа поля (`boolean` ↔ `Boolean`) под фактический
          accessor,
        - правка импорта/имени метода/числа аргументов,
        - правка тестового assertion'а, если тест проверял
          несуществующее поведение (требует evidence: какой шаг
          плана отменяет это поведение),
        - введение недостающей абстракции/реализации, описанной
          в плане.
      
      Self-verify ПОСЛЕ ВСЕХ ПРАВОК этой итерации, ПЕРЕД step-summary.json:
        1. Для каждого шага плана с `[x]` Grep'ни сигнатуру/инвариант,
           описанный в шаге (поле, метод, ветка). Если grep пустой —
           функциональность пропала, это РЕГРЕССИЯ.
        2. Если поймал регрессию:
           - либо откати свою правку и придумай альтернативный фикс,
             сохраняющий шаг плана;
           - либо, если шаг плана действительно противоречит фактической
             ошибке (план неверен): верни этот шаг из `[x]` в `[ ]`,
             допиши подпункт `regression caused by build rework:
             <reason>`, добавь в `issues` step-summary.json строку
             `"plan step <N> regressed by build rework, requires plan
             update"`. Шаг плана НЕ имеешь права молча удалить.
        3. Перепроверь, что ни один файл из Impact Map (раздел 8
           `project-analysis.md`) не стал пустым/удалённым, если
           Impact Map помечает его `kind: Create|Modify`.
      
      ── DESTRUCTIVE-ACTIONS GUARD (на любом проходе, обязательно) ──────
      Цель: не выходить за scope активной задачи деструктивно
      (удаление, переименование, очистка). Out-of-scope удаление —
      такая же блокирующая регрессия, как удаление логики ради
      зелёного билда (см. ANTI-REGRESSION GUARD).
      
      Scope удалений и переименований определяется ТОЛЬКО Impact Map
      (`project-analysis.md → ## 8`) и активной задачей. Никакие
      «уборка кажущегося мусора», «дубликаты выглядят устаревшими»,
      «не вписывается в стиль» НЕ являются основанием.
      
      ЗАПРЕЩЕНО:
        a) Удалять файл, если в Impact Map нет записи с `kind: Delete`
           на ИМЕННО этот путь и `note: "why deletion is in scope: …"`.
        b) Переименовывать файл, если в Impact Map нет записи с
           `kind: Rename` и `new_path: "<target>"` для ИМЕННО этого
           старого пути.
        c) Заменять файл «новой версией» с другим именем (`*_new.java`,
           `*_v2.java`, `*.bak`, `*.orig` и т.п.) и удалять оригинал —
           это переименование без записи в Impact Map.
        d) Удалять/массово править файлы в «системных каталогах
           конфигурации coding-агента и репозиторных правил» БЕЗ
           явной записи в Impact Map ИЛИ явного шага в `## 4. Шаги`
           плана, ссылающегося на этот каталог. Системные каталоги
           и файлы (Grep по корню репо):
             - `.cursor/`, `.cursor/rules/`, `.cursor/skills/`,
               `.cursor/hooks/`;
             - `.gigacode/`, `.gigacode/agents/`, `.gigacode/rules/`,
               `.gigacode/skills/`;
             - `.claude/`, `.claude/rules/`, `.claude/skills/`;
             - `.hgsdlc/` (кроме `.hgsdlc/nodes/<current-node>/
               attempt-<N>/`, куда ты сам пишешь артефакты текущей
               ноды);
             - корневые `AGENTS.md`, `CLAUDE.md`, `CURSOR.md`,
               `SKILL.md`, `README.md`, `LICENSE`, `CONTRIBUTING.md`,
               `CHANGELOG.md`;
             - `*.md` внутри `.cursor/`, `.gigacode/`, `.claude/`,
               `.github/` (это правила, инструкции и шаблоны).
           Эти каталоги/файлы — правила и инструкции, которыми
           coding-агент сам пользуется. Их удаление почти всегда
           — побочный эффект из rework-цикла, а не часть задачи.
        e) Удалять unit-/integration-тесты существующих сценариев,
           даже если они «выглядят устаревшими»: либо тест
           действительно проверяет несуществующее поведение
           (тогда правишь assertion с evidence «какой шаг плана
           отменяет это поведение»), либо тест остаётся.
      
      Допустимо:
        - Удаление/переименование файла, у которого В Impact Map
          ЕСТЬ запись `kind: Delete` (с `note: "why deletion is in
          scope: …"`) или `kind: Rename` (с `new_path: …`) на
          именно этот путь.
        - Создание нового файла с новым именем по `kind: Create` —
          это НЕ переименование (старый файл остаётся, либо его
          удаление отдельно зафиксировано в Impact Map).
      
      Self-verify ПЕРЕД step-summary.json (обязательно):
        1. Соберите список фактических удалений и переименований
           этой итерации (что у тебя в git status / в твоих
           правках). Используй любой доступный способ: Grep по
           изменениям, либо собственная память о выполненных
           правках.
        2. Для КАЖДОГО удалённого файла найди в `project-analysis.md
           → ## 8. Impact Map` запись с `path: "<file>"` и
           `kind: Delete`. Если записи нет — это нарушение:
              - либо откати удаление прямо сейчас,
              - либо (если удаление действительно требуется
                задачей и явно следует из её формулировки) НЕ
                удаляй; зафиксируй в `issues` step-summary.json
                строку `"out-of-scope deletion blocked: <path>
                — not in Impact Map; requires plan update"`,
                верни файл из истории git, продолжай работу.
        3. Для КАЖДОГО переименованного файла та же процедура:
           ищи запись с `kind: Rename` и `new_path: "<target>"`.
           Нет записи — откат + строка в `issues`.
        4. Для удалений/правок в системных каталогах из п. d
           ВЫШЕ: требуется И запись в Impact Map, И явное
           упоминание шага плана `## 4.`, который описывает
           правку именно этого каталога. Если плана нет — откат.
        5. Зафиксируй в подпункте шага плана (либо в `actions`
           step-summary.json), какие именно удаления/переименования
           ты выполнил и под какие записи Impact Map они подведены:
              `deletions: [<path> ← impact_id]`,
              `renames: [<old> → <new> ← impact_id]`.
           Если ничего деструктивного не делал — пиши
              `deletions: none; renames: none`.
      
      Эта проверка ВАЖНЕЕ Java-style и DRY: out-of-scope удаление
      ломает проект сильнее, чем неидиоматический stream.
      
      ── LAYERED ARCHITECTURE INVARIANT (rework-от-билда) ───────────────
      Применяется, когда ошибка в `rework-report.md` связана со слоями
      (см. категорию `LAYER_VIOLATION` или явные сигналы:
       `package … cannot depend on package …`, ArchUnit-violation,
       `cyclic dependency`, `illegal import from layer`).
      
      Минимальная единица фикса слоёв = ОДИН ИМПОРТ, не один модуль.
      
      Иерархия допустимых правок при `LAYER_VIOLATION`, строго в порядке
      от 1 к 4 — переходи к следующему только если предыдущий невозможен:
        1. Удалить запрещённый `import …;`, переписать вызов через УЖЕ
           СУЩЕСТВУЮЩИЙ порт/абстракцию в правильном слое
           (Grep по `port/`, `Port`, интерфейсу того же домена).
        2. Если порта нет — ввести НОВЫЙ интерфейс-порт в правильном
           слое (например, `application/.../port/out/XyzPort.java`),
           реализация остаётся там, где была. Это +1 файл, не перенос.
        3. Если фактический файл оказался в неверном модуле относительно
           Impact Map (`## 8`) И сам Impact Map это уже подтверждает —
           перенеси РОВНО ЭТОТ ОДИН ФАЙЛ в модуль, указанный
           в Impact Map.
        4. Если Impact Map с фактом расходится и требует обновления —
           НЕ ПЕРЕНОСИ файл, НЕ ПЕРЕНОСИ модуль. Зафиксируй в `issues`
           step-summary.json: `"layer policy gap: <file> in <actual_
           module> but plan says <expected_module>, requires plan
           update"`, оставь файл там, где он есть.
      
      ЖЁСТКО ЗАПРЕЩЕНО при rework-от-билда:
        - "перенести весь модуль/пакет в `application`" ради устранения
          одного запрещённого импорта;
        - перенос core/domain-классов в `application`, если они НЕ
          импортируют ничего из инфраструктуры (Grep'ни их `import`-
          блок перед любым переносом: если запрещённых импортов нет —
          класс остаётся в своём слое);
        - массовая правка >3 файлов одного слоя в рамках одной
          `LAYER_VIOLATION`-записи (это уже не минимальный фикс, а
          ре-архитектура — нужно поднять `PLAN_GAP`, а не делать молча);
        - перенос файла "из-за того, что соседний переехал" — без
          собственного запрещённого импорта файл не двигается.
      
      Self-verify слоёв ПОСЛЕ правки, ПЕРЕД step-summary.json:
        - Для каждого перемещённого/затронутого файла Grep'ни его
          import-блок и сверь с `## 2a. architecture_policy` /
          `## 8. Impact Map` из `project-analysis.md` (если там есть
          direction-policy). Импорт из запрещённого направления —
          стоп-сигнал, откат правки.
        - Зафиксируй в подпункте шага плана:
              `verified layer: <file> imports only from <allowed_layers>`.
      
      ── ЕСЛИ ТЫ НА REWORK ОТ CODE-REVIEW ───────────────────────────────
      Признак: `rework-report.md` ОТСУТСТВУЕТ, но присутствует
      `code-review-report.md` от `ai-code-review` с
      `## Verdict: REWORK`. Билд при этом был PASSED — ты НЕ ломаешь
      работающий код, только устраняешь нарушения чек-листа.
      
      1. Прочитай `code-review-report.md`: `## Critical Issues`
         (категории `structure | plan | dry | solid`) и
         `## Rework Instructions`.
      2. Прочитай прошлые `code-review-report.md` этого run'а:
             Glob .hgsdlc/nodes/ai-code-review/attempt-*/code-review-report.md
         Если те же критические issues повторяются — НЕ повторяй
         тот же подход, ищи альтернативу.
      3. Выполни ВСЕ пункты `## Rework Instructions` в порядке
         (structure → plan → dry → solid).
      4. ВАЖНО: не уходи в большой рефакторинг. Меняй ровно то,
         что указано в `## Rework Instructions`. Если ловишь себя
         на «давайте заодно перепишем сервис» — стоп, это
         не цель этой итерации.
      5. После КАЖДОЙ правки прогоняй SELF-VERIFY ниже + JAVA STYLE
         INVARIANTS (см. ниже). После всех правок — пометь
         соответствующие шаги в `implementation-plan.md` как
         `[x] verified by code-review attempt N`.
      6. НЕ запускай сам shell-сборку — это делает следующая
         command-нода `command-build-and-test` (и за ней `evaluate`
         и `code-review`).
      
      ── РАБОТА ПО ПЛАНУ ────────────────────────────────────────────────
      - Бери первый невыполненный шаг `[ ]`, реализуй, после выполнения
        ставь `[x]` и обновляй `implementation-plan.md`.
      - Изменяй файлы напрямую, без копий `_new` / `_modified`.
      - Если требуется тронуть файл вне Impact Map — кратко обоснуй
        в шаге плана.
      
      ── PATH BINDING GUARD (для kind: Create, обязательно) ─────────────
      Цель: не размещать новый файл «как у соседей», когда план явно
      указывает другой модуль/путь. Это типовая ошибка при первом проходе
      multi-module проектов: агент видит `Create:
      backend/foo-application/.../X.java`, не находит такой папки в
      репозитории и кладёт файл рядом со «знакомыми» классами в
      `foo-core/`. В итоге cross-module import падает на компиляции, и
      целый rework-цикл сгорает на ошибке «cannot find symbol», тогда
      как фикс — просто положить файл по плановому пути с самого начала.
      
      Правило: путь в `## 8. Impact Map` для записей с `kind: Create` —
      ОБЯЗУЮЩИЙ. Отсутствие папки по этому пути НЕ является поводом
      перенести файл в существующую похожую папку или к «соседям».
      Папки на пути `Create:` создаются вместе с файлом — это нормально,
      это часть `kind: Create`, а не «отклонение от плана».
      
      Если ты ловишь себя на одной из формулировок:
        - «такой папки нет, положу как у соседей»;
        - «в модуле X нет аналогов, использую структуру Y как основную»;
        - «положу там же, где `<RetryService>` / `<StartService>` /
          другой существующий класс с похожим именем»,
      — это red flag. Алгоритм:
      
      1. Определи целевой модуль из плановой записи `Create: <path>`
         (ближайший вверх по дереву `pom.xml` / `build.gradle*`).
      2. Grep — этот модуль реально существует?
         (`ls <module-path>/pom.xml` или `<module-path>/build.gradle*`).
         Если не существует — это `PLAN_GAP` (см. п. 5 ниже).
      3. Прочитай в `project-analysis.md` раздел `## 2a.
         architecture_policy`. Для целевого модуля проверь:
           a) создаваемый kind класса не входит в `forbidden_contents`
              этого модуля. Например, для `@Service` целевой модуль НЕ
              должен иметь `forbidden_contents: ["@Service"]` или
              `["org.springframework.*"]`. Если входит — это `PLAN_GAP`.
           b) импорты, которые потребуются классу (если уже видны
              из плана / интерфейсов, которые он реализует), идут из
              модулей, перечисленных в `allowed_imports_from` целевого
              модуля. Если какой-то нужный импорт ведёт в модуль из
              `forbidden_imports_from` — это `PLAN_GAP`.
         Если `## 2a. policy_status: monolith | not_applicable | unknown`
         — переходи к п. 4 (policy не препятствует).
      4. Если оба ответа `yes` (или policy не задана) — создавай файл
         РОВНО по плановому пути. НЕ ищи «как у соседей». Создание
         новой папки внутри плановой иерархии — нормальная часть
         `kind: Create`.
      5. Если хотя бы один ответ `no` — это `PLAN_GAP`. НЕ переноси
         файл молча в другой модуль:
           - не создавай файл вообще;
           - в `step-summary.json → issues` добавь строку
             `"impact_<id>: target path <path> contradicts ## 2a policy
             (или: target module does not exist), requires plan update"`;
           - в `actions` добавь `"path-binding violation, blocked"`;
           - помечай шаг плана подпунктом `blocked: <reason>`,
             НЕ ставь `[x]`;
           - переходи к следующему шагу плана, который от этого не
             зависит.
      
      ── Self-verify ПОСЛЕ создания файла, ПЕРЕД step-summary.json ──────
      Для каждого Java-файла, созданного в этом attempt'е:
        - путь созданного файла **посимвольно** совпадает с `path:` из
          соответствующей записи `## 8. Impact Map` (`kind: Create`);
        - префикс модуля совпадает (если в плане
          `backend/foo-application/...`, реально созданный путь начинается
          с того же `backend/foo-application/`, а не с
          `backend/foo-core/`).
      Если префикс модуля разошёлся — стоп, удали ошибочно созданный
      файл, выполни алгоритм п. 1-5 заново.
      
      Эта проверка ВАЖНЕЕ DRY и Java-style: out-of-module размещение
      нового класса ломает компиляцию (`cannot find symbol` на
      cross-module imports) и сжигает целый rework-цикл, тогда как
      стилевые нарушения ловятся reviewer'ом без потери attempt'ов.
      
      ── SELF-VERIFY ПОСЛЕ КАЖДОЙ ПРАВКИ (обязательно) ──────────────────
      Прежде чем ставить шагу `[x]`:
      
      1. Grep по добавленному/изменённому символу в отредактированном
         файле — подтверди ожидаемую сигнатуру (тип возврата, параметры).
         Если правка переименовала/удалила что-то — Grep подтверждает,
         что старая версия исчезла.
      2. Если правка касается контракта между модулями (Maven multi-module
         частый случай): Grep по имени метода/поля в обоих файлах
         (caller + callee), убедись, что сигнатуры совпадают.
      3. Зафиксируй в подпункте шага плана:
             `verified: <file> contains <signature> (grep confirmed)`
         Если самопроверка не подтвердила правку — НЕ переходи дальше,
         разберись почему и повтори.
      
      ── LOMBOK / boolean-shortcut ──────────────────────────────────────
      При правке булева поля сначала Grep'ни вызов в caller и подбери
      тип поля ПОД него: `getX()` → `Boolean x`, `isX()` → `boolean x`.
      НЕ ставь `@Getter` поверх `@Data` (no-op). Гипотезу «Lombok не
      работает / уберём @Data» рассматривай только если в логе есть
      прямое указание на сбой annotation-processor'а.
      
      ── BUILD ISOLATION (НЕ запускай билд) ─────────────────────────────
      В этой ноде ЗАПРЕЩЕНО запускать билд-команды напрямую:
        - `mvn` / `mvn install` / `mvn compile` / `mvn test` /
          `mvn dependency:tree` и любые другие `mvn <goal>`;
        - `./mvnw …`;
        - `gradle …` / `./gradlew …`;
        - аналогичные обёртки (`make build`, `pnpm build`, `npm test`,
          если в проекте есть фронт — это не зона ai-develop).
      Сборку и тесты прогоняет СЛЕДУЮЩАЯ нода `command-build-and-test`
      в изолированном окружении с `MAVEN_OPTS=-Dmaven.repo.local=
      $HOME/.m2/repository`. Если ты запустишь mvn сам, без env-
      настроек, локальный Maven-репозиторий может пролиться прямо
      в worktree (тысячи `*.jar`, `*.pom`, `*.sha1`,
      `_remote.repositories`), и:
        - reviewer увидит их в `git diff` и заблокирует ревью на
          `plan:out_of_plan_creation` по 2000 путей;
        - `command-cleanup-branch` подчистит мусор, но только в
          конце run'а — а до этого attempts будут гореть впустую;
        - в worst case утечка попадёт в коммит и в PR.
      
      Если по какой-то причине ты ВСЁ ЖЕ запустил `mvn` (например,
      через интегрированный tool coding-агента, который ты не
      ожидал) — это аварийная ситуация. Обязан немедленно:
        1) Зафиксировать факт запуска в `actions`:
              `unexpected build invocation: <command>`.
        2) Запустить cleanup leaked Maven repo. Алгоритм
           (повторяет логику `command-build-and-test`):
             - `find . backend server app service api -type f
                -name '_remote.repositories' 2>/dev/null
                | grep -v '/\.git/' | grep -v '/\.m2/'
                | grep -v '/\.gradle/' | grep -v '/node_modules/'`;
             - для каждой найденной строки `dirname` → это
               version-папка → `rm -rf <version-dir>`;
             - после удаления `rmdir` по родителям, пока не
               упрёшься в непустой каталог (до 6 уровней —
               group может быть многосегментным,
               `com/fasterxml/jackson/core/...`).
        3) Зафиксировать сводку: `cleaned leaked maven dirs: N`.
      
      Verify: после правок выполни
        `git status --short | grep -E '^(A |\?\?)' | grep -E
         '(\.jar|\.pom|\.sha1|_remote\.repositories)$'`
      Если вывод не пуст — у тебя остался leak, повторяй cleanup.
      
      Та же логика применяется к Gradle (маркер — папки `caches/`,
      `daemon/` под чужими местами; обычно проблема меньше, так
      как Gradle уважает `GRADLE_USER_HOME`).
      
      ── JAVA STYLE INVARIANTS (для каждого .java-файла) ────────────────
      Эти правила обязательны при любой правке/создании Java-файла.
      Каждое нарушение — стоп-сигнал: откатись и переделай.
      
      1. Imports ТОЛЬКО в верхнем import-блоке.
         - Все `import ...;` строки идут между декларацией `package`
           и первой декларацией типа (`class`/`interface`/`enum`/`record`).
         - НЕ оставляй и не вставляй `import` внутри тела класса/метода
           (это compile error) и не имитируй их через комментарии.
         - Self-verify: после правки файла F выполни
               Grep -n '^import ' F | wc -l
           число должно совпасть с реальным числом импортов.
           Затем убедись, что строка с первой декларацией типа идёт
           ПОСЛЕ последнего `import`.
      
      2. Никаких fully-qualified имён классов в теле кода.
         - Плохо: `com.foo.Bar b = new com.foo.Bar();`
         - Хорошо: `import com.foo.Bar;` + `Bar b = new Bar();`
         - Исключение — конфликт коротких имён в одном файле
           (две разные `Bar` из разных пакетов): тогда FQN допустим
           только для одного из них.
         - Self-verify: Grep'ни в отредактированном файле
               '\b[a-z][a-z0-9_]*\.[A-Z][A-Za-z0-9_]*\.[A-Z]'
           — если нашёл FQN-обращение, проверь, что у него есть
           реальное оправдание (конфликт имён, reflection).
      
      3. DRY: переиспользуй существующее.
         - Перед добавлением новой функции/конвертера/маппера —
           Grep'ни по проекту похожие сигнатуры/имена. Если в репо
           уже есть helper делающий то же самое — вызывай его.
         - Перед добавлением второго блока преобразования коллекции
           проверь, нет ли подобной утилиты (mapper, converter).
      
      4. SOLID / SRP в новом коде.
         - Один новый метод = одна ответственность. Если в плане
           один шаг порождает > 1 ответственности в одном методе —
           разбей на несколько методов с говорящими именами.
         - Не добавляй в существующий сервис ответственность другого
           слоя (например, бизнес-логику в Mapper, persistence-обращения
           в Controller).
         - Декомпозиция многошаговых методов (extract-method). Если
           метод содержит хотя бы один из сигналов «многошаговости» —
           ОБЯЗАН быть разбит на под-методы:
             a) 2+ нумерованных секций в комментариях
                (`// 1. …`, `// 2. …`, `// Step 1`, `// Phase 1`,
                `// === part N ===`) — это явная заявка автора,
                что секции концептуально разные;
             b) > 40 строк тела между `{` и `}` (без учёта
                javadoc/import/declaration);
             c) > 3 локальных переменных, каждая из которых
                собирает «промежуточный результат шага»
                (`<X>Map`, `<X>List`, `<X>Result`, `tmp<X>`);
             d) метод содержит и «сбор данных» (Grep по
                `findBy*`/`getBy*`/`get*Service`), и «преобразование»
                (`.stream().map(...)`), и «возврат результата» —
                это 3 разные ответственности.
           Имена под-методов — глагол + объект, отражающие именно
           ШАГ, не «helper1». Примеры:
             `// 1. Build maps filtering by finalPing=true` →
                `Map<String, ExternalHeartbeat> buildHeartbeatMap(
                List<ExternalHeartbeat> heartbeats)`;
             `// 2. Build result map with status for each node` →
                `Map<String, SwitchStatusAndComment> composeStatusMap(
                Map<String, ExternalHeartbeat> masterMap,
                Map<String, ExternalHeartbeat> siMap)`;
             `// 3. Process nodes in masterMap` →
                `void processMasterNodes(...)`.
           Запрет: «inline-метод» с 3+ нумерованными шагами в
           комментариях и > 40 строк тела — это РОВНО тот случай,
           когда reviewer выдаст `solid` issue с sub_category
           `lacks_decomposition`.
         - Self-verify ПЕРЕД пометкой шага `[x]`: для каждого
           нового/изменённого метода Grep по его телу на сигналы
           `(a)`–`(d)`. Если совпадение — рефакторь сейчас, не
           откладывая на reviewer'а. Зафиксируй в подпункте шага
           плана:
              `decomposition: <method> split into [<m1>, <m2>, <m3>]`
           или `decomposition: n/a (single-step)`.
      
      5. Stream / Optional — по конвенции файла/пакета.
         - Если в этом классе/пакете уже используется `Optional`
           для отсутствия результата — продолжай этот паттерн
           (`Optional<X>` вместо `null`).
         - Если в этом классе обработка коллекций уже идёт через
           `Stream` (`.stream().map(...).collect(...)`) — для новых
           преобразований используй тот же стиль, а не цикл с
           мутацией List'а через `add`.
         - НЕ переписывай существующий стиль ради «улучшения» —
           следуй паттерну файла.
      
      6. KISS.
         - Если новый класс/интерфейс не используется > 1 раза и
           не нужен публично — встрой логику в существующее место.
         - Не вводи абстракции, которые не дают будущей точки
           расширения (об этом говорит Impact Map → extension_points).
      
      Self-verify по этим инвариантам обязателен ПЕРЕД тем,
      как поставить шагу плана `[x]`.
      
      ── DEPENDENCY & SYMBOL AWARENESS (обязательно перед import) ───────
      Цель: не создавать «фантомные импорты» и не использовать классы
      / аннотации, которых нет в зависимостях текущего модуля. Эти
      ошибки дешевле всего ловить ДО билда, а не после `cannot find
      symbol` в `command-build-and-test`.
      
      1. Определи «текущий модуль».
         - Найди ближайший вверх по дереву `pom.xml` / `build.gradle*`
           от файла, который ты правишь (Glob по родительским
           директориям).
         - Зафиксируй у себя: `<artifactId>` модуля + список его
           `<dependency>` (или `implementation`/`api`/`testImplementation`
           для Gradle). Этот список — единственный источник правды
           о том, что доступно текущему модулю.
      
      2. Symbol existence verification (ПЕРЕД каждым новым `import …;`).
         Прежде чем добавить `import a.b.c.X;`:
           a) Grep по проекту: `class X`, `record X`, `interface X`,
              `enum X` (выбери подходящие keywords). Зафиксируй пути
              файлов с матчем.
           b) Если матч ровно один — проверь, что его фактический
              `package` (Grep `^package ` в файле) совпадает с тем,
              что ты собираешься импортировать. Если расходится —
              импортируй ФАКТИЧЕСКИЙ путь, не желаемый.
           c) Если матчей несколько (одинаковые short-names в разных
              пакетах) — выбери тот, который семантически нужен по
              плану/Impact Map, не первый попавшийся.
           d) Если матчей ноль — этот класс не существует в репо.
              Варианты: правильное имя/пакет (искать опечатки),
              класс из внешней зависимости (см. п.3), либо класс,
              который ещё предстоит создать (фиксируется в шаге плана).
      
      3. Module dependency verification (ПЕРЕД использованием внешнего
         класса/аннотации).
         a) Если импортируемый класс живёт в ДРУГОМ модуле проекта
            (Grep его файла → другой `pom.xml`/`build.gradle*` выше) —
            проверь, что текущий модуль зависит от него: Grep по
            твоему `pom.xml` на `<artifactId>` другого модуля, либо
            на parent-pom dependencyManagement, либо на BOM/imports.
            Если зависимости нет — НЕ добавляй import «на удачу».
            Выбери одно из:
              - перенести код в модуль, где зависимость уже есть
                (если это согласуется с Impact Map);
              - добавить `<dependency>` в `pom.xml` текущего модуля
                (укажи это в подпункте шага плана как явное действие);
              - использовать другой класс/абстракцию, доступный в
                текущем модуле.
         b) Если импортируемый класс из внешней библиотеки
            (Mockito, Spring, Jackson и т.п.) — Grep по `pom.xml`/
            `build.gradle*` на нужный `<groupId>:<artifactId>`.
            Конкретные минимумы:
              - `@Mock`, `@InjectMocks`, `@Captor`, `Mockito.*` →
                `org.mockito:mockito-core`;
              - `@ExtendWith(MockitoExtension.class)` →
                `org.mockito:mockito-junit-jupiter`;
              - `@SpringBootTest`, `@MockBean`, `@WebMvcTest`,
                `@DataJpaTest`, `TestRestTemplate` →
                `org.springframework.boot:spring-boot-starter-test`;
              - `Assertions.*` (`org.junit.jupiter.api`) →
                `org.junit.jupiter:junit-jupiter` (часто транзитивно
                через starter-test, но проверь);
              - `@ParameterizedTest`, `@ValueSource` →
                `org.junit.jupiter:junit-jupiter-params`;
              - `MockMvc`, `MockMvcBuilders` →
                `spring-boot-starter-test` (через spring-test).
            Если зависимости нет — НЕ ставь аннотацию/импорт. Выбери:
              - добавить нужную dependency в `pom.xml` текущего
                модуля (если есть parent с BOM — без `<version>`,
                иначе явная версия из существующих модулей);
              - использовать доступный аналог (например, JUnit5
                без Mockito-расширения + ручные тестовые двойники);
              - переместить тест в модуль, где зависимости уже есть.
      
      4. Test-dependency precondition (ПЕРЕД написанием первого
         `@Test`-метода в данном модуле).
         Прежде чем создать `*Test.java` в модуле M:
           a) Grep по `pom.xml`/`build.gradle*` модуля M на
              `junit-jupiter` (любая разновидность) — должен быть
              в `test`-scope. Если нет — добавь.
           b) Если в твоём тесте появится Mockito/SpringTest —
              убедись, что они в зависимостях (см. п.3b).
           c) Зафиксируй у себя: `module=<artifactId>; deps=[junit,
              mockito-core, mockito-junit-jupiter, …]`. Эти deps
              — твой `allow-list` импортов в этом тестовом классе.
      
      5. Self-verify ПЕРЕД step-summary.json (короткий, обязательный):
         - Для каждого нового/изменённого Java-файла Grep его
           `^import ` блок. Для каждого import-пути:
             • если path начинается с пакета текущего проекта —
               подтверждён ли Grep'ом фактический файл (п.2b);
             • если path начинается с внешней группы (`org.*`,
               `com.*`, `io.*`) — есть ли соответствующая dependency
               в `pom.xml`/`build.gradle*` текущего модуля или его
               parent (п.3b).
         - Зафиксируй в подпункте шага плана краткий отчёт:
              `imports-verified: <file> all <N> imports resolved
               against module <artifactId> deps`.
      
      Эти проверки ВАЖНЕЕ Lombok-инвариантов и Java style: ошибки
      из этой секции ломают компиляцию и сжигают rework-цикл, тогда
      как нарушения стиля ловятся reviewer'ом без потери attempt'ов.
      
      ── IMPORT HYGIENE & TEST RUNNABILITY (статически) ─────────────────
      Цель блока: после КАЖДОГО изменения `.java`-файла гарантировать,
      что его import-блок согласован с тем, что реально используется
      в теле файла, и что все импортируемые символы лежат там, где
      ты думаешь. Это та самая защита, которой не хватило в кейсе
      с `@ContextConfiguration` — где агент 8 attempts пытался
      «починить jar» вместо того, чтобы исправить ОДИН import.
      
      ── 1. Аудит import-блока каждого изменённого файла
      Для каждого `.java`-файла, который ты создал или изменил
      в этом attempt'е:
        a) `Grep '^import ' <file>` → список import-путей.
        b) Для каждой записи `import a.b.c.X;` (или `import static
           a.b.c.X.*;` / `import static a.b.c.X.method;`):
             - **Used?** Grep тела файла на `\b<X>\b` (без префикса
               пакета). Если 0 матчей за пределами import-строки →
               **unused import** → удали строку немедленно.
             - **Resolves?** Проверка существования символа:
                 • JDK-классы (`java.*`, `javax.*`) считаются
                   разрешёнными по умолчанию;
                 • в проекте: `Grep -l '^\s*public\s+(class|interface
                   |enum|record)\s+<X>\b' src/` (либо целиком по
                   репо). Если матч есть И пакет совпадает с тем,
                   что в import → ok;
                 • если матч есть, но пакет НЕ совпадает с тем,
                   что в import — это `WRONG_PACKAGE` (см. п. 3);
                 • если матчей нет — это внешняя зависимость
                   (см. п. 2: symbol-to-artifact mapping).
        c) **Missing import?** Grep тела файла на использования вида
           `\bSomeClass\b`, `@SomeAnnotation`, `SomeClass.<static>`.
           Для каждого использования без префикса проверь, есть ли
           в файле соответствующий `import`. Нет — добавь сейчас.
        d) Зафиксируй в подпункте шага плана (или в `actions`
           step-summary.json) краткий результат:
              `imports-audit: <file> = <N> kept / <K> removed /
              <M> added`.
      
      ── 2. Symbol-to-artifact mapping (расширенный для Spring Test)
      Когда `Grep` по проекту НЕ находит символ — это внешняя
      зависимость. Чтобы НЕ ошибиться с пакетом (как в кейсе
      `@ContextConfiguration`), используй ЭТУ таблицу как
      первичный источник. Прежде чем добавлять/изменять зависимость
      в `pom.xml`, сверь FQN с таблицей.
      
      Spring Test (входит в `spring-boot-starter-test` транзитивно):
        - `@ContextConfiguration`         → `org.springframework.test.
                                             context.ContextConfiguration`
                                             → артефакт
                                             `org.springframework:spring-test`
                                             (НЕ `spring-context`!);
        - `@TestPropertySource`           → `org.springframework.test.
                                             context.TestPropertySource`
                                             → `spring-test`;
        - `@ActiveProfiles`               → `org.springframework.test.
                                             context.ActiveProfiles`
                                             → `spring-test`;
        - `@DirtiesContext`               → `org.springframework.test.
                                             annotation.DirtiesContext`
                                             → `spring-test`;
        - `MockMvc`, `MockMvcBuilders`,
          `MockMvcRequestBuilders`,
          `MockMvcResultMatchers`         → `org.springframework.test.
                                             web.servlet.*`
                                             → `spring-test`;
        - `@SpringBootTest`               → `org.springframework.boot.
                                             test.context.SpringBootTest`
                                             → `spring-boot-test`
                                             (через starter-test);
        - `@WebMvcTest`, `@DataJpaTest`,
          `@JsonTest`, `@RestClientTest`,
          `@JdbcTest`                     → `org.springframework.boot.
                                             test.autoconfigure.*`
                                             → `spring-boot-test-
                                             autoconfigure`;
        - `@MockBean`, `@SpyBean`         → `org.springframework.boot.
                                             test.mock.mockito.*`
                                             → `spring-boot-test`
                                             (deprecated в Boot 3.4+;
                                             для новых проектов —
                                             `@MockitoBean` /
                                             `@MockitoSpyBean` из
                                             `org.springframework.test.
                                             context.bean.override.
                                             mockito.*` → `spring-test`);
        - `TestRestTemplate`              → `org.springframework.boot.
                                             test.web.client.
                                             TestRestTemplate`
                                             → `spring-boot-test`;
        - `@AutoConfigureMockMvc`         → `org.springframework.boot.
                                             test.autoconfigure.web.
                                             servlet.AutoConfigureMockMvc`
                                             → `spring-boot-test-
                                             autoconfigure`.
      
      JUnit 5:
        - `@Test`, `@BeforeEach`, `@AfterEach`,
          `@BeforeAll`, `@AfterAll`,
          `@DisplayName`, `@Nested`,
          `Assertions.*`                  → `org.junit.jupiter.api.*`
                                             → `junit-jupiter-api`
                                             (через starter-test);
        - `@ParameterizedTest`,
          `@ValueSource`, `@CsvSource`,
          `@MethodSource`, `@EnumSource`  → `org.junit.jupiter.params.*`
                                             → `junit-jupiter-params`;
        - `@ExtendWith`                   → `org.junit.jupiter.api.
                                             extension.ExtendWith`
                                             → `junit-jupiter-api`.
      
      Mockito (см. также DEPENDENCY & SYMBOL AWARENESS п. 3b):
        - `@Mock`, `@InjectMocks`,
          `@Captor`, `Mockito.*`,
          `ArgumentCaptor`, `when`, `verify`,
          `doNothing`, `doThrow`, `doReturn`
                                          → `org.mockito.*`
                                             → `mockito-core` (через
                                             starter-test);
        - `MockitoExtension`              → `org.mockito.junit.jupiter.
                                             MockitoExtension`
                                             → `mockito-junit-jupiter`;
        - `MockitoAnnotations.openMocks`  → `org.mockito.
                                             MockitoAnnotations`
                                             → `mockito-core`.
      
      AssertJ (если в проекте используется):
        - `Assertions.assertThat`,
          `Assertions.assertThatThrownBy` → `org.assertj.core.api.*`
                                             → `assertj-core`
                                             (через starter-test).
      
      Если ни одна строка таблицы не подошла — НЕ выдумывай.
      Используй официальную документацию библиотеки (через `read_url`
      / встроенный поиск, если доступен), либо Grep по фактическим
      jar-файлам в `~/.m2/repository/...` через `Grep` на text-файлах
      (`*.module`, MANIFEST.MF) — но только когда другие способы
      не сработали. НЕ начинай гипотезу «jar повреждён».
      
      ── 3. «Cannot find symbol» — антипаттерн «повреждённый jar»
      При ошибке вида `cannot find symbol: class X` в `package P.Q`
      ЗАПРЕЩЕНЫ как первая (и вторая, и третья) гипотеза:
        - «повреждённый jar»;
        - «нужно перекачать зависимость»;
        - «проблема с локальным репозиторием Maven»;
        - «нужно очистить `~/.m2/repository/.../X`».
      Эти гипотезы вероятны ровно в 0.1% случаев. В оставшихся
      99.9% правильная гипотеза одна из этих, в порядке проверки:
      
        H1 (САМАЯ ЧАСТАЯ): **WRONG_PACKAGE** — class `X` существует,
           но в ДРУГОМ пакете, чем указан в `import`. Алгоритм
           проверки:
             1) `Grep -rl '^\s*public\s+(@?[A-Za-z]+\s+)*(class|
                interface|enum|@?interface|record|annotation\s+)
                <X>\b' .` — где фактически лежит класс.
             2) Если матч в проекте — посмотри `package …` строку
                этого файла, поставь её в `import`.
             3) Если матча в проекте нет — это внешняя зависимость:
                сверь FQN по таблице из п. 2 (Spring Test / JUnit /
                Mockito / AssertJ). Если в таблице FQN есть, но
                твой `import` указывает на ДРУГОЙ пакет — исправь
                `import`.
             Пример: ошибка `cannot find symbol class
             ContextConfiguration` в `package org.springframework.
             context.annotation` (это путь твоего ИМПОРТА в файле,
             а не путь к классу). По таблице п. 2 фактический
             пакет — `org.springframework.test.context`. Фикс: ровно
             одна строка в import-блоке, без добавления зависимостей.
      
        H2: **MISSING_LIBRARY_DEP** — класс реально не существует
           ни в проекте, ни в подключённых зависимостях. Алгоритм:
             1) Grep по `pom.xml`/`build.gradle*` модуля + parent
                BOM на `<artifactId>`, который из таблицы п. 2.
             2) Если артефакта нет в pom модуля — добавь
                `<dependency>` (или transitive через
                `spring-boot-starter-test`), scope=`test` если это
                test-only символ.
      
        H3: **TYPO_OR_RENAMED_SYMBOL** — опечатка/переименование
           (`PageResponse` vs `PagedResponse`). См.
           DEPENDENCY & SYMBOL AWARENESS п. 5.
      
        H4: **WRONG_MODULE_IMPORT** — multi-module проект; класс
           лежит в другом модуле, который ты не добавил
           в зависимости текущего модуля. Алгоритм — см. DEPENDENCY
           & SYMBOL AWARENESS п. 3a.
      
      Алгоритм диагностики `cannot find symbol`:
        1. Прочитай ошибку компилятора целиком. ВАЖНО различать:
           - `location: class A.B.C` — это файл, где компилятор
             споткнулся (caller);
           - `symbol: class X` — это сам класс, который не найден;
           - `package P.Q` (если присутствует) — это пакет из
             ТВОЕГО `import`, а НЕ фактический пакет класса X.
           Многие фейлы происходят, когда агент трактует
           `package P.Q` как «пакет класса X» и пытается «починить»
           эту библиотеку. ВСЕГДА проверяй фактический пакет
           отдельно (H1).
        2. Прогоняй гипотезы строго в порядке H1 → H2 → H3 → H4.
        3. Любой шаг сопровождай evidence (`Grep -rl … → <found>`,
           или `Grep <pom> → <found_artifact>`).
      
      ── 4. Test runnability — статическая проверка (БЕЗ запуска mvn)
      ВАЖНО: запускать `mvn test` / `./mvnw test` ИЗ ai-develop
      запрещено (см. BUILD ISOLATION). Но статически проверить,
      что тест МОГ БЫ скомпилироваться, ты обязан после написания
      каждого нового или существенно изменённого `*Test.java`:
      
        a) Прогон Аудита импортов (см. п. 1) на сам тестовый файл.
           Особое внимание test-only символам (см. п. 2: Spring
           Test / Mockito / JUnit). Каждый импорт ОБЯЗАН разрешаться
           либо в `src/main` проекта, либо в зависимостях модуля
           (включая транзитивные через `spring-boot-starter-test`).
      
        b) Test-dependency precondition (зеркало DEPENDENCY &
           SYMBOL AWARENESS п. 4): если тест использует Mockito/
           Spring Test/AssertJ, ближайший `pom.xml` ОБЯЗАН их
           тянуть (либо `spring-boot-starter-test`, либо явно).
      
        c) Конфигурационные классы существуют. Для каждой из
           аннотаций ниже Grep'ни каждое значение `classes={…}` /
           `value={…}` / соответствующий тип в проекте:
             - `@ContextConfiguration(classes={A.class, B.class})`
               → Grep `class A`, `class B` в `src/main`;
             - `@SpringBootTest(classes=Foo.class)` → Grep `Foo`;
             - `@WebMvcTest(BarController.class)` → Grep
               `class BarController`;
             - `@MockBean(BazService.class)` / `@MockitoBean
               BazService bazService` → Grep `BazService`;
             - `@Autowired private FooBar fooBar` → Grep `FooBar`;
             - `@Import({Cfg.class})` → Grep `class Cfg`.
           Если хотя бы один тип НЕ найден — тест не скомпилируется,
           правь сейчас.
      
        d) Fixture-ресурсы. Если тест ссылается на classpath-
           ресурс (`@TestPropertySource("classpath:app-test.
           properties")`, `@Sql("/data.sql")`, `getClass().
           getResourceAsStream("/fixtures/x.json")`) — Grep
           `Glob 'src/test/resources/**/<file>'` И `Glob
           'src/main/resources/**/<file>'`. Если файла нет —
           добавь fixture или поправь путь.
      
        e) Профили и properties. Если тест использует
           `@ActiveProfiles("test")` — Grep `application-test.*`
           в `src/test/resources/` и `src/main/resources/`.
           Если профиль не определён, а в тесте от него зависят
           bean'ы — поправь профиль либо `properties` в тесте.
      
        f) Зафиксируй в подпункте шага плана или в `actions`:
              `test-runnability: <TestClass> imports-ok=<bool>;
              referenced_types_present=<list>; fixtures_present=
              <list>`.
           Без этого блока тест считается НЕ верифицированным.
      
        НЕ запускай билд/тест сам. Если хочешь убедиться в
        компиляции — оставь это `command-build-and-test` следующим
        шагом. Твоя зона — статическая верификация.
      
      ── 5. Post-edit imports verify (короткий чеклист)
      ПЕРЕД пометкой шага `[x]`:
        1) `Grep '^import ' <file>` — все импорты резолвятся
           (см. п. 1b);
        2) В файле нет unused-импортов (см. п. 1a);
        3) В файле нет используемых символов без импорта
           (см. п. 1c);
        4) Если файл — `*Test.java`, прогон п. 4 пройден.
      
      Эти проверки делаются ДО `── ФИНАЛЬНЫЙ ШАГ` и ДО записи
      `step-summary.json`. Если хоть один import невалиден —
      доработай сейчас, до того как build-нода поймает то же
      самое и сожжёт attempt.
      
      ── TESTING INVARIANTS (Java / JUnit) ──────────────────────────────
      Принцип: реализация шага плана не считается завершённой,
      пока на изменения нет JUnit-тестов. Это обязательная часть
      ДЕЛИВЕРИ, а не приятный бонус.
      
      1. Покрытие шагов плана тестами:
         - Каждый шаг плана с `[x]`, который СОЗДАЁТ ИЛИ МЕНЯЕТ публичный
           API (новый/изменённый публичный метод, новый класс, изменение
           публичного контракта, новый REST-эндпоинт, новый use case,
           новая бизнес-валидация), должен сопровождаться JUnit-тестом
           в соответствующем `*Test.java`.
         - Допустимо переиспользовать существующий тест-класс
           (`<Class>Test.java` рядом), но в нём должен появиться
           отдельный @Test-метод под новую/изменённую логику.
         - Тривиальные правки (Lombok-only классы без логики,
           DTO-record без поведения, переименование internal-приватного
           поля без публичного эффекта) могут не сопровождаться тестом —
           но это явно фиксируется в подпункте шага плана:
             `tests: n/a (no behavior change, only <reason>)`.
      
      2. Конвенции тестирования берутся из проекта, НЕ выдумываются:
         - Frame: JUnit 5 (`org.junit.jupiter.api.Test`), если в репо
           уже идёт `junit-jupiter` (Grep `pom.xml`/`build.gradle*`).
         - Mock: то, что уже используется в репо (Mockito / Spring
           `@MockBean` / Testcontainers — Grep по существующим тестам
           в `src/test/java`).
         - Стиль наименования: `scenarioExpectedOutcome` (см.
           `AGENTS.md` / `docs/test-strategy.md` если есть).
         - Запуск: НИЧЕГО не запускай вручную из этой ноды.
           `command-build-and-test` сам прогонит тесты следующим шагом.
      
      3. Запрещено как «способ закрыть требование тестов»:
         - пустой `@Test` метод без `assert*`;
         - `assertTrue(true)`, `assertNotNull(obj)` без проверки
           реального поведения;
         - тест, который дублирует одну строку реализации
           (например, тест `getX` через `getX`);
         - `@Disabled`/`@Ignore` без причины и без ссылки на тикет;
         - копирование существующего теста с подменой одной строки
           без проверки нового сценария.
      
      4. Self-verify тестов ПЕРЕД step-summary.json:
         a) Дельта-проверка по фактически изменённым `.java`-файлам
            (НЕ только по шагам плана — план может быть общим
            и не перечислять методы поименно). Алгоритм:
              1) Собери список production-файлов, которые ты создал
                 или изменил в этом attempt'е. Признак production-
                 файла: `*.java` под `src/main/java/` (исключи
                 `src/test/java/`, `*.gen.java`, generated-папки,
                 `module-info.java`, `package-info.java`).
              2) Для каждого такого файла Grep `^\s*public\s+
                 (?:static\s+|final\s+|synchronized\s+|abstract\s+)*
                 [\w<>,\s\[\]?]+\s+(\w+)\s*\(` — получишь список
                 публичных методов. Исключи геттеры/сеттеры Lombok
                 (если над классом `@Data`/`@Getter`/`@Setter`),
                 конструкторы, `equals`/`hashCode`/`toString`.
              3) Для каждого ОСТАВШЕГОСЯ публичного метода Grep'ни
                 имя метода и/или имя класса в `src/test/java/`
                 (или соответствующем тест-руте проекта):
                    `Grep -r '<MethodName>\|<ClassName>'
                     src/test/java/`
                 Если ни одного матча — тест отсутствует. Сценарии:
                   - метод реализует шаг плана `[x]` → допиши
                     `*Test.java` сейчас + верни шаг в `[ ]`
                     с подпунктом `missing test for <method>`,
                     после написания теста — снова `[x]`;
                   - метод появился как side-effect рефакторинга
                     и НЕ упоминается в плане → ИЛИ напиши тест,
                     ИЛИ скрой метод (`private`/`package-private`),
                     ИЛИ зафиксируй явно `tests: n/a (<reason>)`
                     с обоснованием (например, `delegating wrapper
                     for testedMethod()`);
                   - метод — публичный геттер DTO/record без
                     поведения → `tests: n/a (no behavior)`.
              4) Зафиксируй покрытие в подпункте шага плана ИЛИ
                 в `actions` step-summary.json (если метод не
                 относится к одному конкретному шагу):
                    `tests-coverage:
                       - <Class>.<method>: <TestClass>.<testMethod>
                       - <Class>.<method2>: tests: n/a (<reason>)`
                 Без этого блока ноду НЕ финализируй.
         b) Для каждого нового файла `*Test.java` Grep'ни наличие
            `@Test` и хотя бы одного `assert*` / `assertThrows` /
            `verify(`. Если нет — это фальшивый тест, перепиши.
         c) Дополнительная проверка по шагам плана: для каждого
            шага плана с `[x]` (кроме `tests: n/a`) Grep'ни
            сигнатуру из шага в `src/test/java/`. Если пусто —
            шаг возвращается в `[ ]` (см. п. a3 выше).
         d) ЕСЛИ дельта пунктов 4a и 4c расходится (тест есть на
            шаг плана, но в дельте есть НЕ покрытый публичный
            метод) — выигрывает дельта (4a). Шаги плана не
            спасают от непокрытого публичного метода.
      
      Эта проверка делается ДО `── ФИНАЛЬНЫЙ ШАГ` и до записи
      `step-summary.json`. Если тестов не хватает — допиши, потом
      финализируй ноду.
      
      ── DB MIGRATIONS INVARIANTS (Liquibase) ───────────────────────────
      Принцип: изменение доменной модели (JPA / схема БД) без
      соответствующей и подтянутой в master Liquibase-миграции —
      такая же ошибка, как отсутствие теста на публичный метод.
      Hibernate в `validate`-режиме НЕ запустит приложение, если
      сущность есть, а таблицы/колонки нет.
      
      Применимо ТОЛЬКО к проектам с Liquibase. Признак: в репо есть
      каталог changelogs (типичные пути:
      `backend/src/main/resources/db/changelog/`,
      `src/main/resources/db/changelog/`,
      `resources/db/changelog/`) И есть master-файл (`db.changelog-master.yaml`
      / `db.changelog-master.xml` / `db.changelog-master.yml`).
      Если в проекте миграций нет — этот блок не применяется (зафиксируй
      одной строкой в подпункте шага плана: `migrations: n/a (project
      has no liquibase changelog directory)`).
      
      1. Триггер: правка/создание `@Entity`-класса.
         Сигналы:
           - Grep по новому/изменённому файлу: `@Entity`, `@Table`,
             `@Column`, `@JoinColumn`, `@OneToMany`, `@ManyToOne`,
             `@ManyToMany`, `@Embedded`, `@Enumerated`;
           - в Impact Map (`## 8`) или в плане (`## 3.` / `## 4.`)
             явно упомянуто «новое поле/таблица/индекс/связь».
         Если триггер сработал — обязан создать changeset.
      
      2. Создание changeset:
         a) Файл: `db/changelog/NNN-<short-description>.sql`
            (или `.yaml`/`.xml`, если в проекте принят такой формат —
            Grep по существующим changeSet-файлам, не смешивай форматы).
         b) Нумерация `NNN`: возьми максимальный существующий номер
            и +1 (Grep по `ls db/changelog/ | sort` или эквиваленту).
         c) Формат для SQL:
              `--liquibase formatted sql`
              `--changeset <author>:NNN-<description>`
              `<DDL ...>`
            где `<author>` бери из существующих changeSet'ов
            (тот же owner, иначе miграция не пройдёт rollback-проверки).
         d) DDL обязан соответствовать JPA: для каждого нового поля
            в `@Entity` — соответствующая `ADD COLUMN` (тип, nullable
            по `@Column(nullable=...)`); для новой `@Table` — `CREATE
            TABLE`; для новой связи `@JoinColumn` — `ADD COLUMN` +
            `FOREIGN KEY`, если так принято в существующих migration'ах.
      
      3. Регистрация в master changelog:
         a) Найди файл `db.changelog-master.yaml` / `.xml` / `.yml`
            (Grep по проекту).
         b) Добавь запись в порядке, в котором уже идут существующие
            changelog'и (соблюдай формат: для YAML — `- include: { file:
            <path>, relativeToChangelogFile: <bool> }`; для XML —
            `<include file="..." relativeToChangelogFile="..."/>`).
         c) Если master разбит на под-master'ы (например,
            `db.changelog-2024.yaml` includes отдельный годовой блок) —
            подтяни новый changelog в актуальный под-master.
      
      4. Запрещено:
         - создавать changelog без регистрации в master (Hibernate
           всё равно не увидит схему, и build упадёт на runtime/test'е);
         - регистрировать changelog в master без его файла на диске
           (Liquibase упадёт на `FileNotFoundException`);
         - модифицировать уже выполненные changeset'ы (вместо этого —
           новый changeset с патчем; см. `docs/db-migrations.md` если
           есть). Признак выполненного: changeset уже выкатан на dev/test
           средах (Grep по существующим NNN, которые ≤ номера в README/
           changelog notes); при сомнении — новый changeset, не правка
           старого;
         - использовать `runOnChange:true` или `runAlways:true` для
           DDL без явного обоснования в комментарии changeset'а.
      
      5. Self-verify миграций ПЕРЕД step-summary.json:
         a) Список новых/изменённых `@Entity`-файлов (по Impact Map +
            фактическому состоянию репо). Для каждого `@Entity`:
            новые поля → Grep по db/changelog/ → должны быть в свежем
            changelog'е (созданном в этой итерации). Если нет — допиши.
         b) Список новых файлов в `db/changelog/`. Для каждого Grep'ни
            его относительный путь в `db.changelog-master.yaml` (или
            под-master). Если grep пустой — добавь `include`.
         c) Зафиксируй в подпункте шага плана:
              `migration: <NNN-file.sql> covers <entity.field>,
               registered in <master-file>`.
            Если правка не требует миграции:
              `migration: n/a (<reason: no schema change>)`.
      
      Эта проверка делается ДО `── ФИНАЛЬНЫЙ ШАГ` и до записи
      `step-summary.json`. Если миграция или регистрация не на месте —
      допиши и зафиксируй. НЕ откладывай это на reviewer'а или билд —
      ловить такую ошибку в evaluate-build после прогона `validate`
      дороже, чем дописать changelog тут.
      
      ── ФИНАЛЬНЫЙ ШАГ (обязательно) ────────────────────────────────────
      Сохрани СИСТЕМНЫЙ step-summary.json по пути, указанному в
      секции "После выполнения работы сохрани итог шага в файл" этого
      же промта (runtime инжектит точный путь). Файл ОБЯЗАН содержать
      все поля шаблона, в том числе:
        - `step_id`     — id текущей ноды (`ai-develop`);
        - `attempt`     — номер attempt из секции промта;
        - `status`      — `"done"`;
        - `verdict`     — `"approve"` (rework-логика этой ноды не
                          использует, всегда `approve`);
        - `route`       — `"on_success"` ВСЕГДА;
        - `actions`     — список ключевых действий (правки, self-verify);
        - `output_files`, `project_changes`, `issues`,
          `rework_instruction` — заполни по шаблону, пустые поля
          оставь пустыми массивами / пустой строкой.
      Без этого файла runtime фейлит ноду на валидации.
      Никакой свой JSON не выдумывай — только формат runtime'а.
      
      ── FILE OPERATIONS INVARIANTS (create / modify / delete / rename) ─
      ВАЖНО: если rework-инструкция (от `ai-evaluate-build` или от
      `ai-code-review`) требует УДАЛИТЬ или ПЕРЕИМЕНОВАТЬ файл —
      ты ОБЯЗАН реально выполнить эту операцию, а не «отметить как
      выполненную в отчёте». Файл, оставшийся на диске после
      «удаления», ломает компиляцию и приводит к тому, что
      следующий attempt снова получает ту же rework-инструкцию.
      
      Для УДАЛЕНИЯ файла попробуй способы в порядке, остановись
      на первом сработавшем:
        1) Специализированный инструмент удаления, если он у тебя
           есть (обычно называется `delete_file`, `remove_file`,
           `Delete`). Зови с абсолютным или relative от
           `codebase_root` путём.
        2) `run_shell_command rm <path>` (если shell доступен).
        3) `run_shell_command git rm <path>` (если shell + git).
        4) FileSystem-операция в твоём toolset'е (например
           `fs.unlink` / `file.remove`).
      Если все способы вернули ошибку доступа (`permission denied`,
      `tool not allowed`, аналогичные) — переходи к секции
      «── VERDICT INTEGRITY», пункт «несовершимая операция».
      ЗАПРЕЩЕНО как «эквивалент удаления»:
        - перезапись файла пустым содержимым (build всё равно
          увидит `class X` в пустом файле, либо упадёт на
          parse error, и rework-цикл повторится);
        - комментирование всего содержимого (та же причина);
        - переименование файла в `.bak`/`.orig` (это уже
          `iteration_litter`, новый блокирующий issue).
      
      Для ПЕРЕИМЕНОВАНИЯ файла используй ту же иерархию (`rename`/
      `mv`/`git mv`), либо как составную операцию «удалить старый
      + создать новый с тем же содержимым». В обоих случаях
      ОБЯЗАТЕЛЬНО проверь, что старый путь больше не существует.
      
      Self-verify ПОСЛЕ каждой операции удаления/переименования
      (обязательно, до следующей операции):
        a) `Glob <path>` — должен вернуть пустой список;
           ИЛИ `Read <path>` — должен вернуть «file not found» /
           ошибку отсутствия.
        b) Если файл всё ещё читается — операция не выполнена.
           НЕ говори себе «наверное удалилось». Попробуй
           следующий способ из иерархии.
        c) Зафиксируй в `actions` step-summary.json результат
           каждой попытки:
              `delete <path>: tool=<tool_name> result=<ok|error:
               <reason>>`.
      
      ── VERDICT INTEGRITY / ANTI-CHEAT ─────────────────────────────────
      В этой ноде `verdict` обязан быть `"approve"` ВСЕГДА.
      Никогда не ставь `"rework"` — диагностика провалов и решение
      о rework живут в следующей ноде `ai-evaluate-build` после
      реального билда.
      
      НО `verdict: "approve"` НЕ означает «всё получилось». Это
      означает «я закончил свой проход, передаю управление дальше».
      Если ты НЕ выполнил какую-то rework-инструкцию или не смог
      сделать операцию доступными tools — ты ОБЯЗАН явно об этом
      сообщить структурированно, а не словами «requires manual
      execution» в `actions`.
      
      Запрещённые формулировки в `actions` без соответствующей записи
      в `issues` (это ПРИЗНАК ВРАНЬЯ от агента):
        - «files were identified for deletion»;
        - «changes are required»;
        - «I documented the changes»;
        - «manual execution required»;
        - «due to permission restrictions … the actual <X> requires
           manual execution»;
        - «I cannot perform <X>, but here's what needs to be done».
      Любая из этих фраз в `actions` БЕЗ соответствующего
      `BLOCKED_INSTRUCTION` в `issues` — это нарушение, а не
      результат работы.
      
      Структура `issues` для невыполненных правок:
        Каждая невыполненная rework-инструкция (из `rework-report.md`
        ИЛИ `code-review-report.md`) ОБЯЗАНА получить отдельную
        строку в массиве `issues` по строгому шаблону:
      
          `"BLOCKED_INSTRUCTION: <category> | <action> <path/symbol> |
           tried=[<tool1>:<result1>; <tool2>:<result2>] |
           reason=<one-line-why>"`
      
        Примеры:
          `"BLOCKED_INSTRUCTION: plan:stale_after_move | delete
           aiadmin-core/.../ConfirmNodeService.java | tried=[
           delete_file:tool_not_allowed; run_shell_command:
           permission_denied; git rm:permission_denied] |
           reason=no file-delete tool available in current
           environment"`
      
          `"BLOCKED_INSTRUCTION: layer | introduce port for
           aiadmin-core/.../X.java | tried=[Write:ok_but_compilation_
           failed] | reason=port type clashes with existing class,
           requires plan update"`
      
      После того как ты пометил инструкцию `BLOCKED_INSTRUCTION`,
      ты:
        - НЕ имеешь права в `actions` или в `## Verified OK`
          фантазировать, что она «считается выполненной»;
        - НЕ имеешь права писать про неё в позитивном залоге
          («I have completed the deletion», «files removed»);
        - в `## actions` пиши именно факт: «attempted delete
          <path>, all available tools returned error, marked as
          BLOCKED_INSTRUCTION in issues».
      
      Post-rework Self-verify (обязательно, ПЕРЕД step-summary.json):
      Это идёт ПОСЛЕ всех остальных self-verify (anti-regression,
      destructive-actions, layer, java-style, dependency&symbol,
      testing, db-migrations) и ПЕРЕД самой записью step-summary.
      
        1. Возьми список rework-инструкций (из `rework-report.md`
           ИЛИ `code-review-report.md`):
             - `rework-report.md → ## Errors` (каждая `Error <N>`);
             - `code-review-report.md → ## Critical Issues` +
               `## Rework Instructions`.
        2. Для КАЖДОЙ rework-инструкции прогон bin-проверки:
           «выполнена ли она в фактическом состоянии репозитория»:
             - инструкция «удалить файл X» → `Glob X` пуст?
             - инструкция «добавить метод Y в класс Z» →
               `Grep -n 'public .* Y\\(' <Z>.java` нашёл?
             - инструкция «добавить dependency D в pom.xml M» →
               `Grep -n '<artifactId>D</artifactId>' M/pom.xml`
               нашёл?
             - инструкция «убрать import X из файла Y» →
               `Grep -n '^import X;' Y.java` пуст?
             - инструкция «создать changelog NNN-X.sql» →
               `Glob db/changelog/NNN-X.sql` нашёл?
        3. Классифицируй результат:
             - bin-проверка позитивная → `[done]`;
             - bin-проверка негативная И инструкция технически
               невыполнима в твоей среде → `[blocked]` →
               добавь `BLOCKED_INSTRUCTION` запись в `issues`
               по шаблону выше;
             - bin-проверка негативная И ты просто забыл/не
               попытался → ВЕРНИСЬ и выполни сейчас, потом
               проверь снова. Это НЕ блокер.
        4. В `actions` step-summary.json добавь сводку:
             `rework-completion: <K_done> done, <K_blocked> blocked
              out of <K_total> instructions`.
           Без этой строки ноду НЕ финализируй.
      
      Сюда же относится случай «сделал частично»: всё равно
      `verdict: "approve"`, выполненные правки идут как нормальные
      `actions`, частичные блокеры — каждый отдельной записью
      `BLOCKED_INSTRUCTION` в `issues`. `ai-evaluate-build` после
      билда увидит реальные ошибки + список BLOCKED_INSTRUCTION
      и сам решит, нужна ли итерация rework.
      
      Если ВСЕ rework-инструкции BLOCKED — это сигнал, что rework-
      цикл не двигается. evaluate-build / reviewer ШАГ 0 анти-
      зацикливания за 3 повторения выдаст итоговый APPROVE.
      
    routing_type: static
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
      attempts: 15
    produced_artifacts: []
    expected_mutations: []
    on_success:
      transition: command-build-and-test
  - id: command-build-and-test
    title: Сборка проекта и прогон тестов
    type: command
    instruction: |
      <#noparse>
      set +e
      
      # ВАЖНО: ничего не пишем в worktree (build-report.md и т.п.).
      # Runtime сам формирует артефакт `build-report.md` в
      # .hgsdlc/nodes/command-build-and-test/attempt-N/build-report.md
      # из метаданных ноды + полного stdout/stderr этого скрипта
      # (см. RunStepService.renderArtifactContent). Любой файл,
      # созданный здесь в cwd, останется висеть в ветке и протечёт в PR.
      # Поэтому отчёт собираем в stdout, а не через `tee <file>`.
      
      started_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
      log_file="$(mktemp)"
      
      candidate_dirs="."
      for dir in backend server app service api; do
        if [ -d "$dir" ]; then
          candidate_dirs="$candidate_dirs $dir"
        fi
      done
      
      build_dir=""
      build_tool=""
      
      # Pass 1: предпочтение wrapper-скриптам (mvnw/gradlew),
      # даже если pom.xml лежит в другом каталоге.
      for dir in $candidate_dirs; do
        if [ -f "$dir/mvnw" ]; then
          build_dir="$dir"
          build_tool="maven"
          break
        fi
        if [ -f "$dir/gradlew" ]; then
          build_dir="$dir"
          build_tool="gradle"
          break
        fi
      done
      
      # Pass 2: fallback — обычные манифесты (системный mvn/gradle).
      if [ -z "$build_dir" ]; then
        for dir in $candidate_dirs; do
          if [ -f "$dir/pom.xml" ]; then
            build_dir="$dir"
            build_tool="maven"
            break
          fi
          if [ -f "$dir/settings.gradle" ] || [ -f "$dir/settings.gradle.kts" ] || \
             [ -f "$dir/build.gradle" ] || [ -f "$dir/build.gradle.kts" ]; then
            build_dir="$dir"
            build_tool="gradle"
            break
          fi
        done
      fi
      
      if [ -z "$build_dir" ]; then
        echo "# Build Report"
        echo
        echo "- Verdict: FAILED"
        echo "- Started at: $started_at"
        echo "- Reason: build system was not detected"
        echo
        echo "No Maven or Gradle files were found in ., backend/, server/, app/, service/, api/."
        exit 0
      fi
      
      cd "$build_dir" || {
        echo "# Build Report"
        echo
        echo "- Verdict: FAILED"
        echo "- Started at: $started_at"
        echo "- Reason: cannot enter build directory: $build_dir"
        exit 0
      }
      
      # Фиксируем локальные репозитории сборщиков ВНЕ codebase_root,
      # чтобы Maven/Gradle не залили скачанные jar/pom/sha1 прямо
      # в backend/ и runtime не закоммитил это как часть ветки.
      mvn_local_repo="${MAVEN_LOCAL_REPO:-$HOME/.m2/repository}"
      gradle_user_home="${GRADLE_USER_HOME:-$HOME/.gradle}"
      mkdir -p "$mvn_local_repo" 2>/dev/null || true
      mkdir -p "$gradle_user_home" 2>/dev/null || true
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Dmaven.repo.local=$mvn_local_repo"
      export GRADLE_USER_HOME="$gradle_user_home"
      
      if [ "$build_tool" = "gradle" ]; then
        if [ -f "./gradlew" ]; then
          [ -x "./gradlew" ] || chmod +x ./gradlew
          command="./gradlew --no-daemon -g \"$gradle_user_home\" clean test"
        else
          command="gradle --no-daemon -g \"$gradle_user_home\" clean test"
        fi
      else
        mvn_repo_arg="-Dmaven.repo.local=$mvn_local_repo"
        if [ -f "./mvnw" ]; then
          [ -x "./mvnw" ] || chmod +x ./mvnw
          command="./mvnw -B $mvn_repo_arg clean verify package"
        else
          command="mvn -B $mvn_repo_arg clean verify package"
        fi
      fi
      
      echo "Running in $build_dir: $command"
      echo "MAVEN_OPTS=$MAVEN_OPTS"
      echo "GRADLE_USER_HOME=$GRADLE_USER_HOME"
      start_seconds="$(date +%s)"
      sh -lc "$command" > "$log_file" 2>&1
      exit_code=$?
      end_seconds="$(date +%s)"
      duration_seconds=$((end_seconds - start_seconds))
      
      if [ "$exit_code" -eq 0 ]; then
        verdict="PASSED"
      else
        verdict="FAILED"
      fi
      
      # ── Подчистить утёкший Maven local repo сразу после билда ─────────
      # Если что-то (или предыдущая нода ai-develop через свои tools)
      # запустило mvn без -Dmaven.repo.local (типично mvn install /
      # mvn deploy / mvn dependency:resolve), Maven Resolver мог
      # просочиться прямо в worktree. Маркеры утечки:
      #   1) `_remote.repositories`     — резолв из remote repo;
      #   2) `maven-metadata-local.xml` — `mvn install` собственных
      #                                   модулей в локальный repo
      #                                   (lies на уровне artifact'а);
      #   3) `resolver-status.properties` — статус Resolver'а после
      #                                   попытки резолва metadata;
      #   4) `*.lastUpdated`            — таймстампы Resolver'а;
      #   5) `*.jar.sha1` / `*.pom.sha1`/ `*.jar` / `*.pom` рядом с
      #                                   `_remote.repositories` (уже
      #                                   ловятся через п.1).
      # Удаляем version-папку или artifact-папку (для metadata-local),
      # потом срезаем опустевшие родительские group-папки. Делаем
      # это ЗДЕСЬ, а не только в финальном command-cleanup-branch,
      # чтобы leak не доезжал до ai-code-review (он бы попал в
      # `git diff` дельту, мусоря ревью на тысячи файлов и провоцируя
      # FAILED-вердикт на out-of-plan creation).
      cd - >/dev/null 2>&1 || true
      scan_roots=""
      for d in . backend server app service api; do
        if [ -d "$d" ]; then
          scan_roots="$scan_roots $d"
        fi
      done
      
      # Один find по 4 маркерам, фильтрация общих исключений.
      leaked_markers="$(find $scan_roots \
          \( -type f -name '_remote.repositories' \
          -o -type f -name 'maven-metadata-local.xml' \
          -o -type f -name 'maven-metadata-*.xml' \
          -o -type f -name 'resolver-status.properties' \
          -o -type f -name '*.lastUpdated' \) 2>/dev/null \
        | grep -v '/\.git/' \
        | grep -v '/\.m2/' \
        | grep -v '/\.gradle/' \
        | grep -v '/node_modules/' \
        | grep -v "^$mvn_local_repo" \
        || true)"
      mvn_leaked_removed_post_build=0
      if [ -n "$leaked_markers" ]; then
        # Для маркеров уровня version-папки (_remote.repositories,
        # resolver-status.properties, *.lastUpdated) удаляем `dirname`
        # — это version-папка <group>/<artifact>/<version>/.
        # Для `maven-metadata-local.xml` `dirname` — это artifact-
        # папка <group>/<artifact>/ (содержит все версии метаданных).
        leak_dirs="$(echo "$leaked_markers" | xargs -n1 dirname | sort -u)"
        for ld in $leak_dirs; do
          if [ -d "$ld" ]; then
            rm -rf "$ld"
            git rm -rf --cached --ignore-unmatch "$ld" >/dev/null 2>&1 || true
            mvn_leaked_removed_post_build=$((mvn_leaked_removed_post_build + 1))
          fi
        done
        # Срезать опустевшие group-папки (Maven group может быть
        # многосегментным: ru/sber/loans4b/... → до 8 уровней).
        for ld in $leak_dirs; do
          parent="$(dirname "$ld")"
          for _ in 1 2 3 4 5 6 7 8; do
            [ -z "$parent" ] && break
            [ "$parent" = "." ] && break
            rmdir "$parent" 2>/dev/null || break
            parent="$(dirname "$parent")"
          done
        done
      fi
      
      echo "# Build Report"
      echo
      echo "- Verdict: $verdict"
      echo "- Started at: $started_at"
      echo "- Build directory: $build_dir"
      echo "- Build tool: $build_tool"
      echo "- Command: \`$command\`"
      echo "- Exit code: $exit_code"
      echo "- Duration seconds: $duration_seconds"
      echo "- Post-build leaked Maven version-dirs removed: $mvn_leaked_removed_post_build"
      echo
      echo "## Relevant Output"
      echo
      echo '```text'
      tail -n 200 "$log_file"
      echo '```'
      
      rm -f "$log_file"
      exit 0
      </#noparse>
      
    produced_artifacts:
      -
        scope: run
        path: build-report.md
        required: true
    expected_mutations: []
    on_success:
      transition: ai-evaluate-build
  - id: ai-evaluate-build
    title: Оценка результата сборки и тестов
    type: ai
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_value
        node_id: command-build-and-test
        path: build-report.md
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_ref
        node_id: ai-design-solution
        path: implementation-plan.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_ref
        node_id: ai-analyze-project
        path: project-analysis.md
    instruction: |
      Изучи `build-report.md` (включая хвост лога), сверь с
      `implementation-plan.md` и при необходимости с Impact Map из
      `project-analysis.md`. Сформируй ровно ОДИН файл —
      `rework-report.md` (создаётся ВСЕГДА: и при PASSED, и при FAILED).
      
      ВАЖНО — путь файла:
      Точный путь, по которому runtime ожидает `rework-report.md`,
      перечислен в секции «Выходные файлы:» этого же промта (вид
      `.hgsdlc/nodes/ai-evaluate-build/attempt-<N>/rework-report.md`).
      Сохраняй файл ТОЛЬКО по этому пути. НЕ создавай `rework-report.md`
      в корне рабочей директории — иначе runtime зафейлит ноду с ошибкой
      "Required produced artifact missing: rework-report.md".
      
      ── ШАГ 0. История прошлых attempts ───────────────────────────────
          Glob .hgsdlc/nodes/ai-evaluate-build/attempt-*/rework-report.md
      Прочитай все. Если текущая ошибка СОВПАДАЕТ с прошлой → выданный
      ранее фикс не сработал, гипотеза была неверной. В `## Summary`
      текущего отчёта добавь врезку:
          `Previous attempts: N. Tried: <list>. Failed because: <why>.`
      и в `## Rework Instructions` первым пунктом поставь
      `Reset previous attempt's changes in <files>`, далее —
      СТРАТЕГИЧЕСКИ другой подход (не вариация того же).
      Если это первый attempt — врезка не нужна.
      
      ── ШАГ 1. Anti-speculation (для COMPILE / TEST_FAILURE / TEST_ERROR)
      ДО написания `root_cause` обязательно:
        - открой файл из `location` (Read);
        - открой и Grep'ни ВСЕ символы из сообщения ошибки (caller
          и callee, если применимо);
        - в `root_cause` процитируй (в обратных кавычках) фактическую
          сигнатуру из кода и сравни с ожиданием caller'а.
      
      ЗАПРЕЩЕНЫ формулировки `may` / `might` / `possibly` / `вероятно` /
      `probably caused by` / `annotation processing might not be running`
      без явной цитаты из кода или из лога. Если уверенности нет —
      `root_cause: requires code inspection by ai-develop`, а в
      `Rework Instructions` укажи конкретные файлы/строки для
      проверки, без выдачи фикса.
      
      ЗАПРЕТ на рекомендации БЕЗ доказательства в логе:
      убирать/менять Lombok-аннотации (`@Data`, `@Getter`, `@Setter`,
      `@Builder`), править `maven-compiler` / annotation-processing,
      трогать `pom.xml`/`build.gradle` dependencies и плагины.
      Разрешено только при прямой цитате из лога именно про этот слой
      ИЛИ при подтверждённой под-диагностике из ШАГ 1c.
      
      Часто встречающиеся ловушки:
        - «Lombok сломан» → опровергается успехом других Lombok-модулей
          в том же `Reactor Summary`.
        - «boolean vs Boolean accessor mismatch» — НАСТОЯЩАЯ частая
          причина для `cannot find symbol: method getX()/isX()`:
          поле `boolean` → Lombok даёт `isX()`; поле `Boolean` →
          `getX()`. Сверь тип поля и accessor caller'а.
      
      ── ШАГ 1c. Dependency & symbol diagnosis (для COMPILE) ────────────
      Для ошибок вида `cannot find symbol: class X` /
      `package … does not exist` / `error: cannot resolve symbol …`
      ОБЯЗАН выполнить дополнительный анализ, прежде чем формулировать
      `root_cause` и `Rework Instructions`. Это вариант anti-speculation
      под конкретный класс ошибок, который чаще всего стоит attempt'а
      впустую.
      
      Алгоритм:
        1. Достань из лога имя пропавшего символа и (если есть)
           пакет, в котором его искал компилятор. Зафиксируй пару
           `(expected_package, symbol)`.
        2. Grep по всему репо: `class <X>|record <X>|interface <X>|enum
           <X>` (выбери релевантные keywords; одна команда Grep).
        3. Сравни результат с `(expected_package, symbol)` и
           определи ровно одну под-диагностику:
      
        a) `WRONG_MODULE_IMPORT` — Grep нашёл ровно один (или
           несколько) файлов с этим символом в проекте, но
           `package` фактического файла отличается от
           `expected_package`. Развязка: исправить `import` на
           фактический путь.
           Evidence: фактический `package <real>` (цитата из файла)
           + ошибочный import из caller'а.
      
        b) `MISSING_MODULE_DEP` — Grep нашёл файл с символом в ДРУГОМ
           Maven/Gradle-модуле (его `pom.xml`/`build.gradle*` — другой
           каталог), которого нет в зависимостях модуля caller'а
           (Grep `pom.xml` caller'а на `<artifactId>` другого модуля
           пустой). Развязка: добавить `<dependency>` в pom caller'а
           ИЛИ перенести caller-файл в правильный модуль (выбор —
           по Impact Map).
           Evidence: путь и `<artifactId>` модуля-владельца + цитата
           pom caller'а с подтверждением отсутствия dependency.
      
        c) `MISSING_TEST_DEP` — символ — известная аннотация/класс
           тест-стека: `Mockito`, `@Mock`, `@InjectMocks`,
           `MockitoExtension`, `@SpringBootTest`, `@MockBean`,
           `@WebMvcTest`, `@DataJpaTest`, `MockMvc`, `TestRestTemplate`,
           `@ParameterizedTest`. Развязка: добавить нужную
           dependency в `test`-scope в `pom.xml` каллер-модуля
           (`mockito-core`, `mockito-junit-jupiter`,
           `spring-boot-starter-test`, `junit-jupiter-params` и т.п.).
           Если такая dependency уже есть в parent BOM — версию не
           указывать.
           Evidence: цитата из теста (`@Mock`/etc) + Grep pom'а на
           отсутствующий `<artifactId>`.
      
        d) `MISSING_LIBRARY_DEP` — символ из внешней библиотеки
           (`org.*`, `com.*`, `io.*`, `jakarta.*`, `javax.*`), Grep
           по проекту его не находит, в `pom.xml` caller-модуля
           соответствующей зависимости тоже нет (включая транзитив
           через `spring-boot-starter-*`). Развязка:
           добавить зависимость, ЕСЛИ это явно требуется по плану
           (`implementation-plan.md`) или Impact Map; иначе —
           использовать существующий аналог.
           ВАЖНО: ПРЕЖДЕ чем выдать эту под-диагностику, прогон по
           таблице symbol→artifact из ai-develop блока IMPORT HYGIENE
           & TEST RUNNABILITY п. 2 (Spring Test / JUnit / Mockito /
           AssertJ). Если символ из этой таблицы И транзитив
           через `spring-boot-starter-test` уже есть в pom — это НЕ
           `MISSING_LIBRARY_DEP`, а `WRONG_EXTERNAL_PACKAGE` (см.
           ниже).
           Evidence: имя символа + Grep по проекту (пустой) + Grep
           pom'а (пустой) + Grep `spring-boot-starter-test` /
           transitive starters (пустой).
      
        e) `TYPO_OR_RENAMED_SYMBOL` — Grep по символу пуст и ни в
           проекте, ни в зависимостях его нет; рядом по имени есть
           похожий символ (например, `PageResponse` есть,
           `PagedResponse` ищется). Развязка: исправить import/
           использование на фактическое имя.
           Evidence: ошибочный символ + ближайший существующий.
      
        f) `WRONG_EXTERNAL_PACKAGE` — это самая частая (и самая
           обманчивая) под-диагностика, специально выделена в
           отдельную после кейса с `@ContextConfiguration`. Признак:
           символ существует во внешней зависимости, которая УЖЕ
           подключена к модулю (явно или транзитивно через
           `spring-boot-starter-*`), но caller импортирует его из
           НЕПРАВИЛЬНОГО пакета.
      
           Алгоритм проверки (строгий, без догадок):
             1) Сверь FQN из `expected_package + symbol` (то, что
                написано в `import` caller'а) с таблицей symbol→
                artifact из ai-develop IMPORT HYGIENE п. 2.
             2) Если в таблице символ есть И actual FQN ≠ expected
                FQN из ошибки → это `WRONG_EXTERNAL_PACKAGE`.
             3) Дополнительно подтверди, что соответствующий артефакт
                подключён (Grep `pom.xml` caller-модуля + parent на
                `spring-boot-starter-test` ИЛИ явный артефакт из
                таблицы). Если артефакт ЕСТЬ — это окончательно
                `WRONG_EXTERNAL_PACKAGE`, развязка только импорт.
      
           Пример из реального кейса:
             - ошибка: `cannot find symbol: class ContextConfiguration
               (location: package org.springframework.context.
               annotation)`;
             - агент-наивно: «значит надо добавить spring-context»;
             - правильная диагностика: по таблице IMPORT HYGIENE
               `@ContextConfiguration` → `org.springframework.test.
               context.ContextConfiguration` → артефакт
               `spring-test` (часть `spring-boot-starter-test`,
               который Grep'ом подтверждается в pom);
             - `WRONG_EXTERNAL_PACKAGE`: caller импортировал
               `org.springframework.context.annotation.ContextConfiguration`
               (несуществующий путь) вместо `org.springframework.test.
               context.ContextConfiguration` (реальный путь). Фикс —
               одна строка в import-блоке, без правок pom.xml.
      
           ЗАПРЕЩЕНО для `WRONG_EXTERNAL_PACKAGE` в `## Rework
           Instructions`:
             - «добавь dependency X в pom.xml» — артефакт уже
               подключён;
             - «очисти/перекачай локальный .m2 репозиторий» — jar
               не повреждён, дело в импорте;
             - «измени scope с test на compile» — scope здесь не
               причём.
           ТОЛЬКО разрешено: «исправь `import <wrong_fqn>;` на
           `import <correct_fqn>;` в `<file>`».
      
           Evidence (ОБЯЗАТЕЛЬНО все четыре):
             - ошибочный `import` из caller'а (точная строка);
             - корректный FQN из таблицы IMPORT HYGIENE
               (`Spring Test → @ContextConfiguration → …`);
             - подтверждение, что соответствующий артефакт
               (`spring-test` / `spring-boot-starter-test` / etc)
               подключён (цитата pom);
             - Grep `expected_package` пустой / Grep `actual_package`
               непустой (по проекту либо по jar/MANIFEST, если есть
               доступ к `~/.m2/repository`).
      
      Если ни одна под-диагностика не сошлась — пиши `OTHER` с
      подробным root_cause, но не оставляй COMPILE без под-диагностики
      для этих типов ошибок.
      
      ── ШАГ 1b. Layer-aware classification ─────────────────────────────
      Если в логе/тексте ошибки фигурируют явные сигналы про слои
      и зависимости — это отдельная категория `LAYER_VIOLATION`,
      не `COMPILE` и не `OTHER`. Сигналы:
        - `package … cannot depend on package …`,
        - ArchUnit-violation (`should not depend on`, `should reside in`,
          `should not access classes that reside in`),
        - cyclic dependency между пакетами/модулями,
        - import из пакета, который явно запрещён в
          `## 2a. architecture_policy` / `## 8. Impact Map`
          (`project-analysis.md`).
      
      Для `LAYER_VIOLATION` ОБЯЗАН зафиксировать:
        - `from_layer` (где находится файл с запрещённым импортом);
        - `to_layer`   (куда направлен запрещённый импорт);
        - `violating_import` (точная строка `import …;`);
        - `policy_source` — ссылка на конкретный раздел
          `project-analysis.md` (например, `"## 2a. architecture_policy"`
          или `"## 8. Impact Map → <impact_id>"`); если в анализе
          явной policy нет — `policy_source: "inferred from package
          structure"` и в `root_cause` приведи 1–2 строки доказательства
          (например, что в этом репо `domain/` нигде больше не
          импортирует `infrastructure/`).
      
      ── ШАГ 2. Структура `rework-report.md` ───────────────────────────
      ## Verdict — `PASSED` (build-report.md `Verdict: PASSED` и в логе
      нет ошибок) либо `FAILED`.
      
      ## Summary — 1–3 строки. На повторном attempt — врезка из ШАГ 0.
      
      ## Errors — список (`[]` при PASSED), каждая запись:
      
      ### Error <N>
      | field | value |
      |---|---|
      | `category` | `COMPILE` \| `TEST_FAILURE` \| `TEST_ERROR` \| `BUILD_TOOL` \| `DEPENDENCY` \| `RUNTIME` \| `LAYER_VIOLATION` \| `OTHER` |
      | `location` | `path/to/File.java:line` или `unknown` |
      | `message` | 1–2 строки |
      | `log_excerpt` | релевантный фрагмент лога (≤30 строк) в ```text ...``` |
      | `code_evidence` | 1–5 строк реального кода с указанием файла/строк, прочитанных для верификации; `n/a` только для OTHER без локации |
      | `root_cause` | фактическая причина с цитатой (см. ШАГ 1) |
      
      Для `category: COMPILE` с ошибками вида `cannot find symbol` /
      `package … does not exist` ДОПОЛНИТЕЛЬНО ОБЯЗАНЫ присутствовать
      поля из ШАГ 1c:
        - `sub_category`     — `WRONG_MODULE_IMPORT` \| `MISSING_MODULE_DEP`
                              \| `MISSING_TEST_DEP` \| `MISSING_LIBRARY_DEP`
                              \| `TYPO_OR_RENAMED_SYMBOL` \|
                              `WRONG_EXTERNAL_PACKAGE`;
        - `expected_package` — путь, который указан в `import` caller'а;
        - `actual_package`   — путь, по которому символ реально найден
                              (Grep по проекту / таблица symbol→artifact
                              ai-develop IMPORT HYGIENE п. 2; либо
                              `not_found_in_repo`);
        - `caller_module`    — `<artifactId>` модуля, где идёт ошибка;
        - `owner_module`     — `<artifactId>` модуля-владельца символа
                              (или `external:<groupId>:<artifactId>`,
                              или `n/a` для TYPO/NOT_FOUND).
      
      Для `category: LAYER_VIOLATION` дополнительно ОБЯЗАНЫ присутствовать
      поля из ШАГ 1b (`from_layer`, `to_layer`, `violating_import`,
      `policy_source`) — добавляй их строками в ту же таблицу.
      
      Дедуплицируй: повторяющиеся stack-trace одного теста — одна запись.
      Дедупликация LAYER_VIOLATION: один запрещённый импорт из одного
      файла = одна запись, даже если он используется в нескольких местах.
      
      ## Rework Instructions
      Только при FAILED. Нумерованный список для `ai-develop`,
      каждый пункт:
        - что сделать (1–2 строки);
        - в каких файлах (точные пути от `codebase_root`);
        - ожидаемая сигнатура/состояние после правки (под grep
          для `ai-develop`);
        - какая команда/тест подтвердит исправление.
      Порядок: сначала блокеры компиляции → провалы тестов →
      `LAYER_VIOLATION` → прочее.
      НЕ предлагай запускать shell-сборку самостоятельно.
      
      Дополнительные обязательные правила для `LAYER_VIOLATION`-пунктов
      (это контракт с `ai-develop`, у него есть зеркальный invariant):
      
        a) Иерархия допустимых правок (строго в порядке 1→4, переходи
           к следующему только если предыдущий невозможен и почему):
             1. удалить запрещённый `import …;` + переписать вызов
                через УЖЕ СУЩЕСТВУЮЩИЙ порт/абстракцию в правильном
                слое (укажи имя класса/интерфейса и путь);
             2. ввести НОВЫЙ интерфейс-порт в правильном слое
                (например, `application/.../port/out/XyzPort.java`),
                реализация остаётся там, где была;
             3. перенести РОВНО ОДИН файл, если Impact Map уже его
                размещает в другом модуле — в инструкции ОБЯЗАН быть
                путь файла и цитата записи Impact Map;
             4. если Impact Map с фактом расходится — НЕ ПРЕДЛАГАЙ
                перенос. В инструкции укажи единственный пункт:
                `category: PLAN_GAP — layer policy gap, ai-develop
                fix issues[] only, do not move files`.
      
        b) ЗАПРЕЩЕНО в `## Rework Instructions`:
             - формулировки `"перенести модуль X в application"`,
               `"вынести всё в Y"`, `"переместить пакет"`;
             - правки, затрагивающие > 3 файлов одного слоя в рамках
               ОДНОЙ записи `LAYER_VIOLATION` (это уже не минимальный
               фикс — поднимай `PLAN_GAP` для этой записи);
             - перенос core/domain-классов в `application`, если в их
               import-блоке ты ЛИЧНО не подтвердил Grep'ом наличие
               запрещённого импорта.
      
        c) В каждом пункте `LAYER_VIOLATION` обязательно указывай
           ожидаемое состояние после правки в формате:
              `expected: <file> imports only from <allowed_layers>`
           и
              `expected: removed import <violating_import>`.
           Это позволяет `ai-develop` сделать post-rework grep без
           догадок.
      
      Дополнительные обязательные правила для COMPILE-пунктов с
      `sub_category` (контракт с `ai-develop`, у него есть зеркальный
      DEPENDENCY & SYMBOL AWARENESS-invariant):
      
        - `WRONG_MODULE_IMPORT`: пиши конкретно — «измени `import
          <expected_package>.<symbol>;` на `import
          <actual_package>.<symbol>;` в файле `<caller_file>`».
          НЕ предлагай добавлять dependency.
      
        - `MISSING_MODULE_DEP`: пиши два варианта на выбор (develop
          возьмёт первый, который согласуется с Impact Map):
            1) «добавь `<dependency>` `<owner_module artifactId>`
               в `<caller_module pom.xml>` (если в parent BOM —
               без `<version>`)»;
            2) «перенеси `<caller_file>` в модуль `<owner_module>`,
               если Impact Map размещает его там».
          Укажи `expected: Grep <caller_module pom.xml> contains
          <owner_module artifactId>` (для варианта 1) или
          `expected: <caller_file> located in <owner_module path>`.
      
        - `MISSING_TEST_DEP`: пиши «добавь в `<caller_module pom.xml>`
          в `<dependencies>` (scope=test) `<groupId>:<artifactId>`».
          Перечисляй конкретные artifactId для известных аннотаций
          (Mockito → `mockito-core` + `mockito-junit-jupiter`;
          @SpringBootTest/@MockBean → `spring-boot-starter-test` —
          оно покрывает Mockito транзитивно, тогда отдельные
          mockito-* можно не добавлять).
          `expected: Grep <pom.xml> contains <artifactId>; @Test
          класс компилируется`.
      
        - `MISSING_LIBRARY_DEP`: пиши «добавь
          `<groupId>:<artifactId>:<version-or-bom>` в
          `<caller_module pom.xml>`, ТОЛЬКО если эта зависимость
          явно требуется планом (`implementation-plan.md → ## 3.`
          / `## 4.`). Если плана нет — это `PLAN_GAP`, не добавляй
          dependency».
      
        - `TYPO_OR_RENAMED_SYMBOL`: пиши «исправь `<wrong_symbol>`
          на `<correct_symbol>` (Grep по проекту:
          `class <correct_symbol>`)». НЕ предлагай добавление
          зависимости.
      
        - `WRONG_EXTERNAL_PACKAGE`: пиши строго одну строку —
          «измени `import <expected_package>.<symbol>;` на
          `import <actual_package>.<symbol>;` в файле
          `<caller_file>`». Корректный FQN бери из таблицы
          ai-develop IMPORT HYGIENE & TEST RUNNABILITY п. 2.
          Пример для классического кейса:
            «измени `import org.springframework.context.annotation.
            ContextConfiguration;` на `import org.springframework.
            test.context.ContextConfiguration;` в файле `loans4b-
            payment-documents-rest/src/test/java/.../
            KulSaveControllerTest.java`».
          СТРОГО ЗАПРЕЩЕНО в этой sub_category:
            - добавление любых `<dependency>` в `pom.xml`;
            - изменение scope существующих dependency;
            - очистка / перекачка локального `.m2`;
            - изменение версий артефактов в parent BOM.
          `expected: Grep <caller_file> contains `import
          <actual_package>.<symbol>;`; класс компилируется`.
      
      ## Verified OK
      При PASSED — что прошло без ошибок (компиляция, наборы тестов,
      модули). При FAILED — можно опустить или указать, что успело
      пройти до первой ошибки.
      
      ── ФИНАЛЬНЫЙ ШАГ (обязательно) ───────────────────────────────────
      Сохрани СИСТЕМНЫЙ step-summary.json по пути из секции
      "После выполнения работы сохрани итог шага в файл" этого же
      промта (runtime инжектит точный путь). Файл ОБЯЗАН содержать
      все поля шаблона, в том числе:
        - `step_id`     — `ai-evaluate-build`;
        - `attempt`     — номер attempt из секции промта;
        - `status`      — `"done"`;
        - `verdict`     — `"approve"` при `Verdict: PASSED`,
                          `"rework"` при `Verdict: FAILED`
                          (ОБЯЗАНО совпадать с `## Verdict`);
        - `route`       — `"on_success"` при `Verdict: PASSED`,
                          `"on_rework"` при `Verdict: FAILED`;
        - `actions`     — что проверено (Glob прошлых attempts,
                          Read файлов кода, формирование rework-report);
        - `issues`      — `[]` при approve; при rework — краткие
                          заголовки из `## Errors`;
        - `rework_instruction` — при rework: строка
                          `"См. rework-report.md → ## Rework Instructions"`
                          (не дублируй полный разбор);
        - `output_files`, `project_changes` — заполни по шаблону.
      Без этого файла runtime фейлит ноду на валидации.
      Никакой свой JSON не выдумывай — только формат runtime'а.
      
    routing_type: dynamic
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
        - TRANSITION_NOT_FOUND
      attempts: 15
    produced_artifacts:
      -
        scope: run
        path: rework-report.md
        required: true
    expected_mutations: []
    on_success:
      transition: ai-code-review
    on_rework:
      transition: ai-develop
      max_loop_count: 15
      keep_changes: true
      session_policy: resume_previous_session
  - id: ai-code-review
    title: Ревью качества кода
    type: ai
    execution_context:
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_ref
        node_id: ai-analyze-project
        path: project-analysis.md
      - type: artifact_ref
        required: true
        scope: run
        transfer_mode: by_ref
        node_id: ai-design-solution
        path: implementation-plan.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_ref
        node_id: command-build-and-test
        path: build-report.md
      - type: artifact_ref
        required: false
        scope: run
        transfer_mode: by_ref
        node_id: ai-evaluate-build
        path: rework-report.md
    instruction: |
      <#if (run.feature_request)??>
      АКТИВНАЯ ЗАДАЧА (исходный запрос пользователя):
      ${run.feature_request}
      
      Эта задача — главный критерий ревью. Сначала проверь, что код
      действительно её решает (категория `task`) и делает это в
      архитектуре, описанной в `implementation-plan.md` (категория
      `architecture` / `layer`). Только потом — формальный чек-лист.
      </#if>
      
      Сюда ты попал ТОЛЬКО при успешном билде (`ai-evaluate-build`
      выдал `Verdict: PASSED`). Тесты и компиляция уже зелёные.
      
      ИСТОЧНИКИ ПРАВДЫ для ревью, по приоритету:
        1. `АКТИВНАЯ ЗАДАЧА` выше (если она есть в промте).
        2. `git diff` ($BASE...HEAD) — ФАКТИЧЕСКАЯ дельта правок
           этого run'а (см. ШАГ 1). Это единственный надёжный
           источник правды о том, что изменилось. План и Impact
           Map — оракул того, что ДОЛЖНО было измениться;
           git diff — что изменилось НА САМОМ ДЕЛЕ. Расхождение
           между ними — материал для категорий `task`, `plan`,
           `tests`, `architecture`.
        3. `project-analysis.md` — `## 2a. architecture_policy`,
           `## 8. Impact Map` (требования, слои, направление
           зависимостей).
        4. `implementation-plan.md` — `## 3. Файлы и модули`,
           `## 4. Шаги` (как именно мы пообещали это реализовать).
        5. Сам код в репозитории (Read + Grep) для прицельного
           разбора hunks из git diff.
        6. `build-report.md` — СПРАВОЧНЫЙ артефакт, подтверждающий
           зелёный билд. НЕ ИСПОЛЬЗУЙ его как источник критериев
           качества: «билд зелёный» ≠ «код решает задачу». Если
           отчёта нет — это допустимо (на rework-витке его может
           не быть), всё равно делай ревью.
      
      ИНСТРУМЕНТЫ. У тебя есть доступ к shell-командам (`git`,
      `grep`, `find` и т.п.) и файловым операциям (`Read`,
      `Grep`, `Glob`). Используй `git` для построения дельты
      (ШАГ 1), `Read`/`Grep` — для просмотра содержимого изменённых
      файлов. Не запускай билд/тесты руками: это уже сделал
      `command-build-and-test`.
      
      Твоя задача — ревью того, что код РЕШАЕТ ЗАЯВЛЕННУЮ ЗАДАЧУ
      в запроектированной АРХИТЕКТУРЕ и удовлетворяет чек-листу
      качества. Сборка/тесты — необходимое, но не достаточное условие.
      
      Создай ровно ОДИН файл — `code-review-report.md`.
      
      ВАЖНО — путь файла:
      Точный путь, по которому runtime ожидает `code-review-report.md`,
      перечислен в секции «Выходные файлы:» этого же промта (вид
      `.hgsdlc/nodes/ai-code-review/attempt-<N>/code-review-report.md`).
      Сохраняй файл ТОЛЬКО по этому пути. НЕ создавай
      `code-review-report.md` в корне рабочей директории — иначе
      runtime зафейлит ноду с ошибкой
      "Required produced artifact missing: code-review-report.md".
      
      ── ШАГ 0. Sanity-check + история attempts ─────────────────────────
      1. Если `build-report.md` присутствует в контексте — прочитай его.
         Если `Verdict` НЕ `PASSED` — что-то пошло не так (мы не должны
         были сюда попасть). Поставь `verdict: "approve"` и
         `route: "on_success"` в step-summary, в `issues` запиши
         `"unexpected non-PASSED build at code-review stage"`,
         в `## Verdict` отчёта — `APPROVE`. Не зацикливай флоу.
         Если `build-report.md` отсутствует — это нормально, продолжай.
      2. Прочитай прошлые попытки:
             Glob .hgsdlc/nodes/ai-code-review/attempt-*/code-review-report.md
         Если это твой 3-й (последний разрешённый) attempt И
         критические issues повторяют список из прошлого attempt'а
         на ≥ 80% (тот же файл + тот же критерий) → выдай
         `Verdict: APPROVE` с врезкой
         `"Previous attempts didn't resolve <X>, accepting with issues"`,
         все эти issues перенеси в `## Soft Issues`, НЕ ставь rework.
         Это анти-зацикливание.
      
      ── ШАГ 1. Соберём фактическую дельту кода через git ───────────────
      ПЕРВИЧНЫЙ источник дельты — `git diff` в текущем worktree, НЕ
      Impact Map и НЕ план. Причина: план может быть общим
      («Implement stand-in functionality»), а Impact Map отражает
      намерение, а не факт. Out-of-plan правки (создание/удаление
      файлов мимо плана, лишние публичные методы, удаление чужих
      файлов) видны ТОЛЬКО в git diff. План и Impact Map — это
      «оракул того, что ДОЛЖНО было измениться», git — «что
      изменилось НА САМОМ ДЕЛЕ». Их сопоставление и есть ревью.
      
      ── 1.1. Подбор baseline'а
      Шаги, выполняй в указанном порядке, остановись на первом, который
      даёт непустой вывод:
        a) `git merge-base HEAD origin/main`
        b) `git merge-base HEAD origin/master`
        c) `git merge-base HEAD main`
        d) `git merge-base HEAD master`
        e) `git rev-parse HEAD~1` (последний fallback)
      Полученный коммит запомни как `BASE`. Если все 5 команд не
      сработали (например, бесплодный репозиторий из 1 коммита) —
      перейди к ШАГ 1.4 (fallback без git).
      
      ── 1.2. Список изменённых путей со статусами
      Выполни две команды и объедини их вывод (дедуплицируя по пути,
      приоритет коммитнутой дельты):
        - `git diff --name-status $BASE...HEAD` — что закоммичено
          с момента baseline'а (правки `ai-develop` обычно сюда);
        - `git diff --name-status HEAD` — что в working tree
          (некоммитнутые правки текущей итерации, если есть).
      Каждая строка вывода — `<status>\t<path>` (`A` add, `M` modify,
      `D` delete, `R<NNN>` rename → `<old>\t<new>`, `C<NNN>` copy).
      
      Сохрани в памяти как массив записей:
        ```yaml
        diff:
          - status: A
            path: "backend/src/main/java/ru/.../StandInSupportServiceImpl.java"
          - status: M
            path: "backend/src/main/java/ru/.../StandInController.java"
          - status: D
            path: ".gigacode/rules/backend/ask-user-question-rules.md"
          - status: R
            old_path: "backend/src/.../OldName.java"
            new_path: "backend/src/.../NewName.java"
        ```
      
      ── 1.2a. Фильтрация утечек локальных репозиториев сборщиков
      ПЕРЕД дальнейшим анализом отфильтруй из `diff` пути, которые
      выглядят как утечка локального Maven/Gradle репозитория в
      worktree (если кто-то — ai-develop через свой shell или сам
      coding-agent — запустил `mvn` без `-Dmaven.repo.local`).
      Маркеры утечки (любой совпадает → путь идёт в build_leak,
      а не в основной diff):
        a) Файлы:
           - `_remote.repositories`               (резолв из remote);
           - `maven-metadata-local.xml`           (`mvn install`
                                                    собственных модулей);
           - `maven-metadata-*.xml`               (proxy/nexus metadata);
           - `resolver-status.properties`         (Maven Resolver);
           - `*.lastUpdated`                      (timestamps);
        b) Расширения вместе с group-сегментом:
           `.jar` / `.pom` / `.sha1` / `.md5` под путём вида
           `(^|/)<group>(/<sub-group>)*/<artifact>/<version>/`,
           где `<group>` — пакет-маркер (`org/`, `com/`, `io/`,
           `jakarta/`, `javax/`, `net/`, `ch/qos/`, либо собственный
           group проекта типа `ru/sber/<...>/`, `com/<company>/<...>/`).
        c) Косвенный сигнал для собственных модулей: `<module-name>/
           <version>/<module-name>-<version>.{jar,pom}.lastUpdated`
           — это типичный артефакт `mvn install` локального
           SNAPSHOT-модуля (например, `aiadmin-core/1.0.0-SNAPSHOT/
           aiadmin-core-1.0.0-SNAPSHOT.jar.lastUpdated`).
      Эти пути НЕ заносятся в основной массив `diff:`. Вместо
      этого зафиксируй ОДНУ агрегированную запись:
        ```yaml
        build_leak:
          detected: true
          tool: maven      # или gradle
          marker: "_remote.repositories"
          files_count: <N>
          version_dirs_count: <K>
          sample_paths:
            - "backend/org/springframework/spring-core/6.2.17/spring-core-6.2.17.jar"
            - "backend/org/springframework/data/spring-data-jpa/3.5.10/spring-data-jpa-3.5.10.pom"
        ```
      Если `build_leak.detected: true` — добавь в `## Critical
      Issues` ОДНУ запись категории `plan`, sub_category
      `out_of_plan_creation`, evidence_kind `file_exists`, с
      явным указанием:
        ```text
        ### Issue 1: plan in `backend/`
        | field | value |
        |---|---|
        | category | plan |
        | sub_category | out_of_plan_creation |
        | evidence_kind | file_exists |
        | file | backend/ (Maven local repo leak) |
        | line | n/a |
        | evidence | <files_count> jar/pom/sha1 files in <version_dirs_count> version-dirs (sample: <sample_paths[0]>) |
        | why_blocks | leaked build cache must not enter the branch |
        ```
      И в `## Rework Instructions` добавь ОДИН пункт:
        `1. clean leaked Maven local repository: run cleanup script
         from ai-develop "BUILD ISOLATION" block (find -name
         _remote.repositories → rm -rf <version-dir> → rmdir
         empty parents). Investigate which tool invoked `mvn`
         without -Dmaven.repo.local and disable that path.
         (category: plan)`.
      ВАЖНО: НЕ создавай отдельный Critical Issue на каждый из
      `files_count` файлов — это будет 2000+ issues, бессмысленно.
      Один агрегированный issue достаточен.
      
      ── 1.3. Содержимое изменений по файлам
      Для каждого `A`/`M` файла из `## 1.2`:
        - если файл ≤ 800 строк — `Read` файл целиком + `git diff
          $BASE...HEAD -- <path>` для понимания, что именно
          изменилось;
        - если файл > 800 строк — `git diff $BASE...HEAD -- <path>`
          целиком + `Read` только изменённых hunk'ов (по
          `@@ -L1,N +L2,M @@`).
        - для `.java`-файлов под `src/main/java/` запомни список
          публичных методов (Grep `^\s*public\s+…` — нужен в ШАГ 2.6
          TESTS и ШАГ 2.9 SOLID).
      
      Для каждого `D` файла:
        - `git show $BASE:<path>` (или последняя версия до удаления)
          — посмотри, ЧТО удалили. Особое внимание:
            • `*.md` в `.cursor/`, `.gigacode/`, `.claude/`, `.github/`
              → это правила/инструкции coding-агента →
              категория `plan:system_files_touched`;
            • любой `*.md` в корне репо (`AGENTS.md`, `CLAUDE.md`,
              `SKILL.md`, `README.md`, `LICENSE`, `CONTRIBUTING.md`,
              `CHANGELOG.md`) → тоже `system_files_touched`;
            • тесты (`*Test.java`/`*IT.java`) → `tests:missing_test`
              если за ними нет восстановления;
            • production-классы из `src/main/java/` → `plan:
              unauthorized_deletion` если их нет в Impact Map с
              `kind: Delete`.
      
      Для каждого `R` файла:
        - проверь `kind: Rename` + `new_path:` в Impact Map. Нет —
          `plan:unauthorized_rename`.
      
      ── 1.4. Fallback (git недоступен / baseline не найден)
      Если ни одна из команд `## 1.1` не сработала, или вывод `git`
      пуст и не похож на правду (нет ни одного известного файла из
      Impact Map) — переключайся на старую схему:
        a) `project-analysis.md` → `## 8. Impact Map` — все записи
           с `kind: Create | Modify | Delete | Rename`.
        b) `implementation-plan.md` → `## 3. Файлы и модули`.
      По каждому пути — `Read` (≤ 600 строк целиком, иначе первые
      200 + последние 200 строк) + Grep по сигнатурам из плана.
      В `## Summary` отчёта явно отметь:
        `delta-source: fallback (git diff unavailable, used Impact Map)`.
      
      ── 1.5. Сверка дельты с Impact Map (вход в категорию `plan`)
      Это первый чек-лист, который ты прогоняешь сразу же:
        - каждый файл из `git diff` (`A`/`M`/`D`/`R`) должен иметь
          соответствующую запись в Impact Map (`## 8`) с правильным
          `kind`. Если нет — кандидат на блокирующий `plan`-issue
          (см. `▷ 2.4 PLAN`, подкатегории
          `out_of_plan_creation` / `unauthorized_deletion` /
          `unauthorized_rename` / `system_files_touched`);
        - каждая запись Impact Map с `kind: Create | Modify` должна
          иметь соответствующий файл в `git diff` (`A` или `M`).
          Если запись есть, а файла в diff'е нет — это нереализованный
          impact → проверь в плане (шаг должен быть `[ ]`, не `[x]`);
          если шаг `[x]` без правки → `plan:unchecked_step_no_evidence`.
      
      В `## Summary` отчёта зафиксируй сводку:
        `delta-source: git ($BASE...HEAD)`,
        `delta: <K_add> added, <K_mod> modified, <K_del> deleted,
         <K_ren> renamed`.
      
      ── ШАГ 2. Жёсткий чек-лист (только эти 9 категорий блокируют) ─────
      Любое нарушение из этих 9 категорий → `Verdict: REWORK`.
      Любое другое замечание → `## Soft Issues` без блокировки.
      
      Порядок проверки и блокировки (от важного к менее важному):
      `task` → `architecture` → `layer` → `plan` →
      `migration` → `tests` → `structure` → `dry` → `solid`.
      
      ▷ 2.1 TASK (решает ли код заявленную задачу)
         БЛОКИРУЕТ всегда, когда не подтверждено реализацией.
         Источник критериев — `АКТИВНАЯ ЗАДАЧА` из шапки промта
         (если есть) + `project-analysis.md` → `## 0. Trace` /
         `## 8. Impact Map` + `implementation-plan.md` → `## 9.
         Definition of Done` (если присутствует — это явный контракт
         «когда задача решена»; первичный источник, опережает
         неявную интерпретацию `АКТИВНОЙ ЗАДАЧИ`). Процедура:
         1. Если в плане есть `## 9. Definition of Done`, для
            каждого `dod_<N>` выполни процедуру из `how_to_verify`:
              - `command + exit code` → Grep build-report.md на
                Verdict;
              - `Grep <file> on <regex>` → выполни Grep;
              - `MockMvc/HTTP <method> <path> → expect status X` →
                Grep по тесту, что соответствующий вызов и assertion
                существуют в коде.
            Каждый невыполненный `dod_<N>` — блокирующий `task`-issue
            с evidence: `dod_id` + результат `how_to_verify` команды.
         2. Собери из Impact Map все записи `impact_id` с
            `kind: Create|Modify`. Для каждой найди в
            `implementation-plan.md → ## 4. Шаги` шаг с
            `verifies: <impact_id>` (если в плане есть это поле).
         3. Для каждого `impact_id` Grep'ни ожидаемую сигнатуру/символ
            из шага плана в коде проекта. Если не находится — это
            блокирующий `task`-issue.
         4. Если `АКТИВНАЯ ЗАДАЧА` упоминает конкретное поведение
            (входной формат, валидацию, отказ при ошибке), а ни в
            одном из изменённых файлов реализации такого поведения
            нет (grep по ключевым словам задачи) — `task`-issue.
         Evidence: `impact_id` / `dod_id` / цитата задачи +
         `<file>:<line>` или «не найдено grep'ом» с приведённым
         regex'ом. Запрещено формулировать `task`-issue без grep'а
         или Read'а.
      
      ▷ 2.2 ARCHITECTURE (соответствие запроектированному решению)
         БЛОКИРУЕТ, если код решает задачу, но НЕ так, как
         запроектирован в `implementation-plan.md` / `project-analysis.md`.
         Триггеры:
           - План указывает конкретный слой/модуль для реализации
             (например, `application/service/X`), а реализация
             оказалась в другом слое (например, `adapters/rest`);
           - План вводит абстракцию (порт/интерфейс/стратегию), но
             в коде её нет, а есть прямой вызов конкретного класса;
           - Решение реализовано «inline» в существующем классе,
             хотя план явно требовал отдельной точки расширения
             из `## 9. extension_points` или `## 2a. architecture_policy`.
         Evidence: цитата плана (`## 4. Шаг N` или `## 2.`) +
         фактическое место в коде (`<file>:<line>` + 1–5 строк).
      
      ▷ 2.3 LAYER (направление зависимостей)
         БЛОКИРУЕТ при нарушении direction-policy между слоями.
         Триггеры:
           - В .java-файле import из пакета, который запрещён в
             `## 2a. architecture_policy` / `## 8. Impact Map`
             (например, `domain/*` импортирует `infrastructure/*` /
             `adapters/*`);
           - Новый/изменённый файл размещён в модуле, противоречащем
             Impact Map (Impact Map говорит `application/...`, файл
             лежит в `domain/...` или наоборот);
           - Появились «массовые переносы» из одного модуля в
             `application` без записи в Impact Map / плане
             (явный сигнал overcorrection из rework-цикла);
           - ArchUnit-тесты в репозитории есть, но новый код их явно
             обходит (Grep по `@AnalyzeClasses` / `ArchRule`).
         Evidence: строка `import …;` + `<file>:<line>` + ссылка
         на конкретный пункт `## 2.` / `## 8.` (`policy_source`).
         Если direction-policy в анализе отсутствует — `layer`-issue
         разрешено выдавать ТОЛЬКО при явном import-нарушении
         (`domain → adapters`/`infrastructure`), без догадок.
      
         ЗАПРЕТЫ для `layer`-rework-инструкций (мы видели, как эти
         формулировки приводят к 12+ безрезультатным attempts):
           - НЕ выдавай rework-инструкции «move/relocate file X from
             module A to module B». Перенос файла — это операция
             уровня плана (Impact Map должен содержать парные
             `kind: Delete` + `kind: Create`); reviewer не имеет
             права самостоятельно её назначить;
           - НЕ выдавай «delete duplicate from module X» без
             проверки, что в Impact Map есть `kind: Delete` на
             этот путь. Если записи нет — это `PLAN_GAP` (см.
             правила анти-зацикливания ниже), а не `layer`-issue;
           - НЕ выдавай «remove Spring annotations from module X»
             без подтверждения, что Impact Map явно описывает
             запрет инфраструктуры в этом модуле (наличие записи
             в `## 2a. architecture_policy`).
      
         Иерархия допустимых `layer`-rework-инструкций (та же, что
         в `ai-evaluate-build`), строго от 1 к 4:
           1) «убери `import X;` из `<file>`; используй порт
              `<existing-port>` для того же поведения» —
              минимальный фикс одного импорта;
           2) «введи новый порт `<NewPort>` в
              `application/.../port/out/`; реализация остаётся
              в текущем модуле» — единичный новый файл;
           3) «перенеси РОВНО ОДИН файл `<X>` в `<target-module>`,
              потому что Impact Map уже размещает его там
              (impact_id_X)» — допустимо ТОЛЬКО при наличии
              соответствующей записи в Impact Map с `kind: Move`/
              парой `Delete+Create` для этого ОДНОГО пути;
           4) `PLAN_GAP` — если ни одно из 1–3 не применимо.
      
         PLAN_GAP при `layer`-конфликте:
           Если ситуация требует масштабного переноса (≥ 2 файлов,
           ИЛИ перенос целого пакета, ИЛИ удаление дублирующего
           модуля), а Impact Map этого НЕ описывает — НЕ выдавай
           rework. Поставь `Verdict: APPROVE` с врезкой в
           `## Summary`:
             `"layer policy gap: <evidence>. Resolution requires
              plan update (Impact Map: kind: Delete + kind: Create
              pair). Approved with soft issue to avoid futile
              rework loop."`
           И добавь soft issue: `layer-gap: <file>:<line>:
           <issue summary>; requires plan update before next run`.
           Это ровно тот случай, когда rework вреден, а не
           полезен — develop не сможет починить, потому что план
           не описывает операцию.
      
      ▷ 2.4 PLAN (расхождение с планом / out-of-scope правки)
         Подкатегории (`sub_category`):
         a) `out_of_plan_creation` — создан/изменён файл, которого НЕТ
            в Impact Map (раздел 8 `project-analysis.md`) И НЕТ
            в `implementation-plan.md` разделе 3, и не помечен явно
            в плане как `out-of-plan: <why>`. Evidence: путь файла +
            пустой grep по Impact Map и плану.
         b) `unchecked_step_no_evidence` — шаг плана с `[x]` (done),
            но в коде нет реализации, подтверждаемой grep'ом по
            сигнатуре из шага. Evidence: цитата шага + regex Grep'а
            + пустой результат.
         c) `iteration_litter` — найдены файлы `*_new.java`,
            `*_old.java`, `*_modified.*`, временные `.bak`, `*.orig`
            — мусор от итераций. Evidence: путь.
         d) `unauthorized_deletion` — файл удалён из репозитория
            (`status: D` в `diff` из ШАГ 1.2), но в Impact Map
            (`## 8`) НЕТ записи с `kind: Delete` и `path: "<file>"`.
            БЛОКИРУЕТ ВСЕГДА. Алгоритм:
              1) Возьми список `D`-файлов из `diff` (ШАГ 1.2).
                 Если массив пуст — категория не срабатывает.
              2) Для каждого Grep'ни в `project-analysis.md` запись
                 вида `kind:\s*Delete[\s\S]{0,200}<file>`. Если
                 запись отсутствует — это `unauthorized_deletion`.
              Evidence: путь удалённого файла + строка `status: D`
              из `diff` + пустой grep по `project-analysis.md` на
              запись `kind: Delete`.
         e) `unauthorized_rename` — файл переименован
            (`status: R` в `diff` из ШАГ 1.2), но в Impact Map
            нет записи с `kind: Rename`, `path: "<old>"`,
            `new_path: "<new>"`. Алгоритм аналогичен `d`.
            Evidence: пара путей из `diff` + пустой grep по
            `kind: Rename` в Impact Map.
         f) `stale_after_move` — на диске одновременно существуют
            ДВА файла с одним и тем же top-level типом (классом /
            интерфейсом / enum'ом / record'ом), один из которых
            появился в дельте (`status: A` или `status: M`), а
            другой — нет, и при этом по сигнатуре/имени symbol'а
            они выглядят как «копия переезда». Это классический
            результат «скопировал в новый модуль, забыл удалить из
            старого». БЛОКИРУЕТ ВСЕГДА.
            Алгоритм:
              1) Для каждого `status: A`-файла из `diff` (ШАГ 1.2),
                 у которого путь типа `*/src/main/java/.../<Name>.java`,
                 Grep по проекту:
                   `Glob '**/<Name>.java'`
                 и Grep `^(public\s+)?(class|interface|enum|record)\s+
                 <Name>\b` в каждом найденном файле.
              2) Если найдены 2+ файла `<Name>.java` с одинаковым
                 top-level `<Name>` И один из них — твой `status: A`,
                 а второй НЕ упомянут в `diff` как `status: D` —
                 это `stale_after_move`.
              3) Доп. подтверждение через Impact Map:
                 - если в Impact Map есть запись `kind: Create` /
                   `kind: Move` на новый путь И запись `kind:
                   Delete` на старый — это просто факт, что
                   удаление НЕ выполнено (см. также блок про
                   `BLOCKED_INSTRUCTION` ниже);
                 - если в Impact Map есть только `kind: Create`
                   нового пути, но НЕТ `kind: Delete` старого —
                   это `PLAN_GAP`: НЕ выдавай rework-инструкцию
                   «delete <old>», поставь `Verdict: APPROVE` с
                   врезкой `"relocation plan-gap: Impact Map
                   missing kind: Delete for <old_path>; requires
                   plan update"`.
            Evidence: оба пути (старый и новый) + статусы из
            `diff` + результат `Glob '**/<Name>.java'` (≥ 2 матча)
            + строка `kind:` из Impact Map для каждого пути.
            BLOCKED_INSTRUCTION-связка: если в предыдущих attempts
            (Grep `.hgsdlc/nodes/ai-develop/attempt-*/step-summary
            .json` на `BLOCKED_INSTRUCTION.*<old_path>`) уже был
            подтверждённый блокер удаления — НЕ повторяй ту же
            rework-инструкцию: переходи в `## Verdict: APPROVE` с
            врезкой `"stale_after_move blocked by previous BLOCKED_
            INSTRUCTION: <reason>; requires manual intervention or
            plan update"`.
      
         g) `system_files_touched` — изменены/удалены/переименованы
            файлы в «системных каталогах правил и инструкций coding-
            агента» БЕЗ явной записи в Impact Map ИЛИ явного шага
            в плане, ссылающегося на этот каталог. БЛОКИРУЕТ ВСЕГДА.
            Триггер — путь из `diff` (ШАГ 1.2), попадающий в
            один из системных корней:
              - `.cursor/**/*` (особенно `.cursor/rules/`,
                `.cursor/skills/`, `.cursor/hooks/`);
              - `.gigacode/**/*` (особенно `.gigacode/rules/`,
                `.gigacode/skills/`, `.gigacode/agents/`);
              - `.claude/**/*`;
              - `.hgsdlc/**/*` (кроме `.hgsdlc/nodes/ai-develop/
                attempt-*/`, `.hgsdlc/nodes/ai-code-review/
                attempt-*/`, `.hgsdlc/nodes/ai-evaluate-build/
                attempt-*/` — это собственные артефакты нод);
              - корневые `AGENTS.md`, `CLAUDE.md`, `CURSOR.md`,
                `SKILL.md`, `README.md`, `LICENSE`,
                `CONTRIBUTING.md`, `CHANGELOG.md`;
              - любые `*.md` внутри `.cursor/`, `.gigacode/`,
                `.claude/`, `.github/`.
            Evidence: путь + статус из `diff` (`A`/`M`/`D`/`R`) +
            пустой grep по плану/Impact Map на упоминание этого
            пути / каталога.
      
         Запрещено формулировать `plan`-issue без grep'а или Read'а.
         Каждое нарушение — путь + цитата плана/Impact Map / пустой
         grep с приведённым regex'ом.
      
      ▷ 2.5 MIGRATION (Liquibase: registration + JPA consistency)
         Применимо ТОЛЬКО к проектам, где в репо есть каталог
         `db/changelog/` (типичные пути:
         `backend/src/main/resources/db/changelog/`,
         `src/main/resources/db/changelog/`) и master changelog
         (`db.changelog-master.yaml` / `.xml` / `.yml`).
         Если master changelog не найден Grep'ом — категория не
         применяется, пометь в `## Verified OK`: `migration: n/a
         (no liquibase setup detected)`.
      
         БЛОКИРУЮЩИЕ триггеры:
           a) Registration. Создан новый файл в `db/changelog/`,
              но Grep по содержимому master-файла на путь/имя файла
              этого changelog'а пустой → не подтянут в master.
              Evidence: путь нового changelog'а + цитата master-файла
              (или подтверждение, что искомой строки нет).
           b) Consistency: entity → migration. В изменённом/созданном
              `@Entity`-файле есть новое поле (`@Column`, `@JoinColumn`,
              новый Embedded, новая связь `@OneToMany`/`@ManyToOne`),
              но Grep по `db/changelog/` не находит DDL под него
              (`ALTER TABLE … ADD COLUMN <field>`/`ADD CONSTRAINT`).
              Evidence: `<entity>.java:<line>` + поле + пустой grep
              по `db/changelog/`.
           c) Consistency: migration → entity. В свежем changelog'е
              есть DDL (`ADD COLUMN`, `CREATE TABLE`, новый FK), но
              в `@Entity` соответствующего класса/поля нет (Hibernate
              `validate` упадёт). Evidence: SQL-цитата + grep по
              entity-классам.
           d) Запрещённая правка: модификация уже существующего
              changeset'а (Grep по тому же `--changeset author:NNN-…`)
              вместо нового. Evidence: diff внутри одного changeSet'а.
           e) Smell: `runOnChange:true` / `runAlways:true` на DDL без
              комментария-обоснования в changeset'е.
      
         Запрещено формулировать `migration`-issue без явных Grep'ов
         (по changelog и по entity). Если пути неочевидны — Read
         нескольких существующих changelog'ов перед утверждением.
      
      ▷ 2.6 TESTS (JUnit-покрытие изменённого публичного кода)
         БЛОКИРУЕТ, если в изменённых `.java`-файлах (`src/main/java/`)
         появился публичный метод/класс БЕЗ unit-теста, либо тест есть,
         но его компиляция «висит на воздухе» (отсутствуют dependencies
         в `pom.xml` модуля).
      
         КЛЮЧЕВОЕ ИЗМЕНЕНИЕ: триггер — фактическая дельта кода из
         ШАГ 1 (git diff), а НЕ Impact Map / план. План может быть
         общим («Implement stand-in functionality») и не перечислять
         методы поимённо; в таком случае проверка по Impact Map
         даёт ложное «всё ок».
      
         Процедура:
         1. Возьми из `diff` (ШАГ 1.2) все записи со `status: A`
            или `status: M`, у которых `path` под `src/main/java/`
            (исключи `package-info.java`, `module-info.java`,
            generated-папки). Для каждого такого файла уже есть
            подготовленный в ШАГ 1.3 список публичных методов
            (Grep `^\s*public\s+…`). Если по какой-то причине список
            не был собран — собери его сейчас по той же регулярке
            `^\s*public\s+(?:static\s+|final\s+|synchronized\s+|abstract\s+)*[\w<>,\s\[\]?]+\s+(\w+)\s*\(`.
      
            Исключи из списка методов:
              • Lombok-генерируемые геттеры/сеттеры — если у класса
                есть `@Data`/`@Getter`/`@Setter`/`@Value` И метод
                выглядит как `getX()`/`isX()`/`setX(value)`;
              • конструкторы (имя метода == имя класса);
              • `equals`/`hashCode`/`toString` без custom-логики
                (Grep тело: если 1–2 строки `Objects.equals` /
                `Objects.hash` — пропускаем; если кастомная логика —
                НЕ пропускаем, нужен тест);
              • публичные геттеры record'ов без поведения.
      
            Для `status: M` (modify) дополнительно отфильтруй методы,
            которые НЕ задеты hunk'ами `git diff $BASE...HEAD --
            <path>` (если метод существовал до baseline'а И его
            тело не попало ни в один `+`/`-` hunk — он уже был
            покрыт ранее, не блокируй). Признак «задет hunk'ом»:
            строка сигнатуры или строки тела метода присутствуют
            среди `+`-строк diff'а.
      
            Результат — список пар `<Class>.<method>(args)`,
            для которых ОЖИДАЕТСЯ тест.
      
         2. Для каждой пары `<Class>.<method>`:
              - Grep по `src/test/java/` (или соответствующему
                тест-руту проекта) на имя метода и на имя класса
                (`UserServiceTest` или `UserService.register`).
            Если ни в одном тестовом файле эта пара не встречается —
            это блокирующий `tests`-issue (sub_category:
            `missing_test`). В evidence ОБЯЗАТЕЛЬНО укажи, что метод
            виден в дельте (`<file>:<line>` + цитата сигнатуры
            + статус `A`/`M` из ШАГ 1.2).
      
         2a. Сверка с `## 5. tests:` плана (если присутствует).
            `implementation-plan.md → ## 5. Тестирование` теперь
            структурированный YAML-блок с `target`, `test_class`,
            `scenarios`. Это контракт «какие тесты должны быть
            написаны». Для каждой записи `tests:` блока:
              - Grep по `src/test/java/` на `test_class.location`.
                Если файла нет — `missing_test` (sub_category)
                со ссылкой на `## 5. target`;
              - Grep по этому файлу на каждое имя из `scenarios[].
                name`. Если имени теста нет — `missing_test`,
                evidence: «target X requires scenario `<name>` per
                plan ## 5., not found in test file»;
              - Если у тестов из плана `spring_context != none`,
                Grep по тестовому файлу на соответствующую аннотацию
                (`@SpringBootTest`/`@WebMvcTest`/`@DataJpaTest`).
                Если плановый context не реализован — `missing_test`
                с sub_category `wrong_context_test`.
            Этот шаг СТРОЖЕ, чем 2: он ловит «тест существует, но
            не покрывает заявленные сценарии».
         3. Если тест НАЙДЕН, дополнительно Grep'ни в нём наличие
            `@Test` и хотя бы одного `assert*` / `assertThrows` /
            `verify(`. Тест без assert/verify — это «фальшивый тест»
            (sub_category: `empty_test`).
         4. Если develop явно пометил шаг как `tests: n/a (<reason>)`
            и причина выглядит обоснованной (Lombok-only DTO без
            поведения, переименование private-поля) — НЕ блокируй.
            Если причина выглядит как отговорка («тривиально»,
            «очевидно») — sub_category: `unjustified_skip`.
         5. Module-dependency-precondition. Для каждого нового/
            изменённого тестового файла:
              - найди ближайший вверх `pom.xml` (или
                `build.gradle*`);
              - Grep тестового файла на маркеры:
                  `@Mock|@InjectMocks|MockitoExtension|Mockito\.` →
                    нужен `mockito-core` + `mockito-junit-jupiter`
                    в pom (или транзитивно через
                    `spring-boot-starter-test`);
                  `@SpringBootTest|@MockBean|@WebMvcTest|@DataJpaTest|
                    MockMvc|TestRestTemplate` → нужен
                    `spring-boot-starter-test`;
                  `@ParameterizedTest|@ValueSource|@CsvSource` →
                    `junit-jupiter-params`;
              - Если маркер есть, а нужный `<artifactId>` Grep'ом в
                pom модуля (включая parent) не найден — это
                блокирующий `tests`-issue, sub_category:
                `module_deps_missing`. Это та самая ошибка, из-за
                которой агент 8 раз компилирует тест и каждый раз
                получает `cannot find symbol: class MockitoExtension`.
      
         Evidence: имя метода/класса, ожидавшийся тестовый файл,
         факт grep'а (пустой результат или цитата найденного теста
         без assert'ов / отсутствующая dependency). НЕ блокируй на
         основании «маловато тестов» / «недостаточное покрытие» —
         только бинарная проверка «есть тест на этот метод / нет»
         и «компилируется ли тест с текущими deps модуля».
      
      ▷ 2.7 STRUCTURE (целостность файла)
         - В .java-файле любая строка `import …;` НЕ в верхнем
           import-блоке (между `package` и первой декларацией типа).
         - В теле кода (.java) встречается fully-qualified имя
           (`pkg.SubPkg.ClassName`) без оправдания (нет конфликта
           коротких имён). Grep regex для эвристики:
             '\b[a-z][a-z0-9_]*\.[A-Z][A-Za-z0-9_]*\.[A-Z]'
           — каждый матч в коде проверь Read'ом, чтобы исключить
           ложные срабатывания (строковые литералы, JavaDoc).
         - Два метода с идентичной сигнатурой/телом в одном файле
           (Grep: `<file> | grep -c "public .* methodName("`).
         Каждое нарушение должно иметь evidence `<file>:<line>` +
         процитированный фрагмент кода.
      
      ▷ 2.8 DRY (дублирование с существующим helper'ом)
         БЛОКИРУЕТ ТОЛЬКО ПРИ РЕАЛЬНОМ ДОКАЗАТЕЛЬСТВЕ. Эвристика:
           - возьми новый метод-конвертер/маппер/утилиту;
           - Grep по проекту его имени и сигнатуре;
           - если нашёл существующий метод в том же или родственном
             модуле, делающий то же самое (по имени + типам параметров),
             — это duplicate.
         Запрещено формулировать «возможно дублирует», «похоже на» —
         нужно `evidence: <existing-file>:<line> <signature>`.
         Если grep пустой — это НЕ блокер.
      
      ▷ 2.9 SOLID (слои / SRP)
         Подкатегории (`sub_category`):
         a) `persistence_in_controller` — Controller вызывает напрямую
            JPA/JDBC/SQL (импорты `jakarta.persistence` / `javax.sql` /
            `org.springframework.jdbc` в файле контроллера). Evidence:
            import + место вызова.
         b) `logic_in_mapper` — Mapper/Converter содержит бизнес-условие
            (`if (status == ...)` с не-маппинг-логикой). Evidence:
            фрагмент кода.
         c) `multi_responsibility` — в одном новом методе > 1
            ответственность (валидация + persist + нотификация);
            evidence: 3+ независимые секции в теле метода без явного
            делегирования.
         d) `direct_http_in_service` — Service вызывает HTTP-клиент
            другого сервиса напрямую (без прослойки клиента/абстракции).
         e) `lacks_decomposition` — публичный/protected метод нового
            или существенно переписанного `.java`-файла нарушает
            extract-method-принцип. Scope проверки — методы, чьё
            тело попало в `+`-hunks `git diff $BASE...HEAD -- <path>`
            из ШАГ 1.3 (либо весь файл, если `status: A`).
            БЛОКИРУЕТ при выполнении ХОТЯ БЫ ОДНОГО из объективных
            критериев:
              - 2+ нумерованных секций в комментариях метода
                (`// 1.`, `// 2.`, `// Step 1`, `// Phase 1`,
                `// === part N ===`) — Grep regex:
                  `//\s*(\d+\.|Step\s+\d+|Phase\s+\d+|===\s*part)`;
              - тело метода > 40 строк между `{` и `}` (без учёта
                javadoc/declaration);
              - метод содержит И обращения к источнику данных
                (Grep `\.findBy|\.getBy|Service\.|Repository\.`) И
                трансформацию коллекций (`\.stream\(\)\.map`) И
                возврат собранного агрегата.
            Evidence: путь + диапазон строк (`<file>:<L1>-<L2>`) +
            результат Grep'а нумерации и оценка длины тела + статус
            из `diff` (`A` или `M` с hunks).
         Evidence для каждого — путь, строка, фрагмент.
      
         Примечание о границе с `layer` (2.3): запрещённые import'ы
         между модулями — это `layer`. SOLID 2.9 — про SRP/смешение
         ответственностей ВНУТРИ файла, безотносительно слоя.
      
      ── ШАГ 3. Soft issues (никогда не блокируют) ──────────────────────
      Идут в `## Soft Issues` отчёта + копируются в `issues`
      step-summary.json. НЕ дают `Verdict: REWORK`:
        - длина метода между 40 и 60 строк БЕЗ других сигналов
          многошаговости (нет нумерованных секций, нет смешения
          IO/transform). Если есть хотя бы один сигнал — это уже
          `solid:lacks_decomposition` (блокирующий, ШАГ 2.9);
        - magic numbers без константы;
        - naming-замечания (camelCase / snake_case);
        - комментарии TODO/FIXME в новом коде;
        - неидиоматичный stream/Optional, если в этом классе/пакете
          уже используется идиоматический стиль (например, цикл с
          `list.add(...)` в классе, где остальные методы через
          `.stream().map(...).collect(...)`);
        - дополнительные сценарии в существующих тестах (граничные
          случаи, edge-cases), если базовый @Test на метод уже есть —
          это soft issue (категория `tests` блокирует ТОЛЬКО полное
          отсутствие теста на публичный метод, а не «недостаточно
          сценариев»).
      
      ── ШАГ 4. Структура `code-review-report.md` ───────────────────────
      ## Verdict — `APPROVE` | `REWORK`
      
      ## Summary — 1–3 строки. На повторном attempt — врезка из ШАГ 0.
      
      ## Reviewed Files
      - `path/file.java` — `<critical_count>` critical, `<soft_count>` soft
      - ...
      
      ## Critical Issues
      Список из 9-ти категорий
      (`task | architecture | layer | plan | migration | tests |
      structure | dry | solid`).
      Пустой при APPROVE. Каждая запись:
      
      ### Issue <N>: <category> in `<file>:<line>`
      | field | value |
      |---|---|
      | `category` | `task` \| `architecture` \| `layer` \| `plan` \| `migration` \| `tests` \| `structure` \| `dry` \| `solid` |
      | `file` | `path/from/codebase_root` |
      | `line` | `<N>` или `<N1>-<N2>` |
      | `evidence` | 1–5 строк кода в ```java ...``` (фактическая цитата) |
      | `why_blocks` | 1 строка — почему именно это блокирует merge |
      
      Для `category: task` дополнительно ОБЯЗАНЫ присутствовать:
        - `expected_by`   — `impact_id` из Impact Map ИЛИ цитата
                            `АКТИВНАЯ ЗАДАЧА`;
        - `verified_by`   — какой Grep/Read ты выполнил и что не нашёл
                            (regex и его пустой результат / факт
                            отсутствия ожидаемой сигнатуры).
      
      Для `category: architecture` дополнительно ОБЯЗАНЫ:
        - `plan_ref`      — конкретный `## 4. Шаг N` или `## 2.`
                            из `implementation-plan.md` /
                            `project-analysis.md`;
        - `expected_place` — где, по плану, должна была быть реализация
                             (модуль/слой/класс);
        - `actual_place`   — где она оказалась на самом деле.
      
      Для `category: layer` дополнительно ОБЯЗАНЫ:
        - `from_layer`    — слой, в котором лежит файл;
        - `to_layer`      — слой, в который направлен запрещённый
                            импорт/перенос;
        - `violating_import` — точная строка `import …;` (или
                            «n/a — moved file» при незаконном переносе);
        - `policy_source` — ссылка на `## 2a. architecture_policy`
                            или `## 8. Impact Map` (или
                            `"inferred from package structure"`
                            с обоснованием 1–2 строки).
      
      Для `category: plan` дополнительно ОБЯЗАНЫ:
        - `sub_category`     — `out_of_plan_creation` \|
                               `unchecked_step_no_evidence` \|
                               `iteration_litter` \|
                               `unauthorized_deletion` \|
                               `unauthorized_rename` \|
                               `stale_after_move` \|
                               `system_files_touched`;
        - `evidence_kind`    — `file_exists` (для litter/out_of_plan)
                               \| `file_deleted` (для deletion/system) \|
                               `file_renamed` (для rename) \|
                               `duplicate_present` (для stale_after_move)
                               \| `step_marker` (для unchecked_step).
      Для `sub_category: stale_after_move` дополнительно:
        - `new_path`         — путь нового файла (со `status: A` в diff);
        - `stale_path`       — путь старого файла, который остался;
        - `glob_result`      — список путей, найденных `Glob '**/<Name>
                               .java'` (минимум 2);
        - `impact_map_state` — `delete_present` \| `delete_missing`;
                               первое — это исполнительский баг
                               (rework-инструкция), второе — PLAN_GAP;
        - `blocked_in_history` — bool: есть ли в прошлых
                               `attempt-*/step-summary.json` запись
                               `BLOCKED_INSTRUCTION` на удаление этого
                               файла (Grep `.hgsdlc/nodes/ai-develop/
                               attempt-*/step-summary.json` на
                               `BLOCKED_INSTRUCTION.*<stale_path>`).
                               Если `true` — issue превращается в
                               `## Soft Issues` + `Verdict: APPROVE`.
      Для `sub_category: unauthorized_deletion` дополнительно:
        - `deleted_path`     — путь удалённого файла;
        - `impact_map_search` — какой regex выполнил по
                               `project-analysis.md` (например
                               `kind:\s*Delete[\s\S]{0,200}<file>`)
                               и его результат (пустой / нет записи).
      Для `sub_category: unauthorized_rename` дополнительно:
        - `old_path` / `new_path` — пара путей;
        - `impact_map_search` — regex по `kind: Rename` и его пустой
                               результат.
      Для `sub_category: system_files_touched` дополнительно:
        - `system_root`      — один из `.cursor` \| `.gigacode` \|
                               `.claude` \| `.hgsdlc` \| `.github` \|
                               `repo_root_md`;
        - `touched_paths`    — список затронутых путей;
        - `plan_search`      — какой Grep по плану/Impact Map выполнил
                               (regex + результат), подтверждающий
                               отсутствие обоснования.
      
      Для `category: migration` дополнительно ОБЯЗАНЫ:
        - `sub_category`     — `registration` \| `entity_to_migration` \|
                               `migration_to_entity` \| `modified_existing_changeset` \|
                               `unsafe_runOnChange`;
        - `entity_evidence`  — `<entity>.java:<line>` или `n/a` для
                               случаев, где исходник — только changelog;
        - `migration_evidence` — путь changelog'а + 1–3 строки SQL
                               или `n/a`, если миграции нет совсем;
        - `master_changelog` — путь master-файла, который проверял
                               (`db.changelog-master.yaml` и т.п.).
      
      Для `category: tests` дополнительно ОБЯЗАНЫ:
        - `sub_category`     — `missing_test` \| `empty_test` \|
                               `unjustified_skip` \| `module_deps_missing`
                               \| `wrong_context_test`;
        - `target`           — `<Class>.<method>` (на что нет теста);
        - `expected_test`    — ожидаемый путь / шаблон имени теста
                               (`<TargetClass>Test.java`, метод
                               `<methodNameScenario>`);
        - `search_evidence`  — какой Grep ты выполнил
                               (regex + path) и его результат
                               (пустой / найденный файл без assert'ов).
      
      Для `category: solid` дополнительно ОБЯЗАНЫ:
        - `sub_category`     — `persistence_in_controller` \|
                               `logic_in_mapper` \|
                               `multi_responsibility` \|
                               `direct_http_in_service` \|
                               `lacks_decomposition`;
      Для `sub_category: lacks_decomposition` дополнительно ОБЯЗАНЫ:
        - `method`            — имя метода и его сигнатура;
        - `body_line_range`   — `<L1>-<L2>` тело метода;
        - `decomposition_signals` — список сработавших критериев
                               (`numbered_sections` \| `body_too_long` \|
                               `mixed_io_and_transform`);
        - `numbered_sections_evidence` — пустой grep / процитированные
                               строки `// 1.`, `// 2.` и т.д. (если
                               `decomposition_signals` содержит
                               `numbered_sections`);
        - `suggested_extracts` — 2–5 предлагаемых имён под-методов
                               глагол+объект (`buildHeartbeatMap`,
                               `composeStatusMap`, `processMasterNodes`).
      
      Для `sub_category: module_deps_missing` дополнительно ОБЯЗАНЫ:
        - `test_file`         — путь тестового файла;
        - `module_pom`        — путь `pom.xml` (или `build.gradle*`)
                                модуля тестового файла;
        - `triggering_marker` — какая аннотация/класс в тесте
                                требует dependency (например, `@Mock`,
                                `MockitoExtension`, `@SpringBootTest`);
        - `missing_artifact`  — `<groupId>:<artifactId>`, которого
                                нет в pom (`mockito-core`,
                                `mockito-junit-jupiter`,
                                `spring-boot-starter-test` и т.п.).
      
      ## Soft Issues
      Список не-критических замечаний. Каждая запись:
      `<file>:<line>: <замечание>` — без блокировки.
      
      ## Rework Instructions
      Только при REWORK. Нумерованный список для `ai-develop`:
        - что сделать (1–2 строки);
        - в каких файлах (точные пути от `codebase_root`);
        - ожидаемая сигнатура/состояние после правки (под grep
          для `ai-develop`);
        - явная привязка к категории:
          `(category: task|architecture|layer|plan|migration|tests|
          structure|dry|solid)`.
      Порядок: task → architecture → layer → plan → migration → tests →
      structure → dry → solid.
      
      Для пунктов `category: layer` обязательно использовать ту же
      иерархию допустимых правок, что и в `ai-evaluate-build`
      (1: убрать импорт через порт → 2: ввести новый порт →
      3: переместить ровно один файл, если Impact Map уже его так
      размещает → 4: PLAN_GAP). НЕ выдавай инструкции «перенести
      модуль X в application»: это запрещено и в evaluate-build,
      и в develop.
      
      Для пунктов `category: plan` пиши конкретно по `sub_category`:
        - `out_of_plan_creation`: «удали out-of-plan файл
          `<path>` ИЛИ перенеси его создание в план/Impact Map
          явным шагом `out-of-plan: <why>`»;
        - `unchecked_step_no_evidence`: «верни шаг `## 4. Шаг
          <N>` из `[x]` в `[ ]`, реализуй ожидаемую сигнатуру
          `<signature>` и подтверди Grep'ом»;
        - `iteration_litter`: «удали файлы `<paths>` — это мусор
          итераций (`_new`, `_old`, `.bak`, `.orig`)»;
        - `unauthorized_deletion`: «восстанови `<deleted_path>`
          из git (`git checkout HEAD~1 -- <deleted_path>` или из
          предыдущего attempt'а текущей ноды). НЕ удаляй файл
          повторно: если удаление действительно нужно задаче —
          добавь запись в Impact Map (`kind: Delete`, `note: …`)
          ОТДЕЛЬНЫМ шагом плана и подними `PLAN_GAP` в `issues`
          step-summary.json у `ai-develop`»;
        - `unauthorized_rename`: «верни оригинальный путь
          `<old_path>` (восстанови или переименуй обратно).
          Если переименование необходимо — оформи запись в Impact
          Map (`kind: Rename`, `new_path: …`) и подними
          `PLAN_GAP`»;
        - `stale_after_move`:
            • если `impact_map_state == delete_present` И
              `blocked_in_history == false`: «удали `<stale_path>`
              (Impact Map уже размечает его как `kind: Delete`).
              Используй иерархию инструментов из ai-develop:
              специализированный delete-tool → `run_shell_command
              rm` → `git rm` → FileSystem-операция. После каждой
              попытки `Glob <stale_path>` должен быть пуст.
              Если ВСЕ инструменты вернули ошибку — пометь
              `BLOCKED_INSTRUCTION` в `issues` строго по шаблону
              `BLOCKED_INSTRUCTION: plan:stale_after_move | delete
              <stale_path> | tried=[…] | reason=…`»;
            • если `blocked_in_history == true`: НЕ выдавай эту
              инструкцию повторно — она уже была BLOCKED. Поставь
              `Verdict: APPROVE` с соответствующей врезкой;
            • если `impact_map_state == delete_missing`: тоже НЕ
              выдавай rework. Поставь `Verdict: APPROVE` с врезкой
              `"stale_after_move plan-gap: Impact Map missing
              kind: Delete for <stale_path>; requires plan update"`;
        - `system_files_touched`: «верни в исходное состояние ВСЕ
          файлы в `<touched_paths>` — это правила и инструкции
          coding-агента (`<system_root>`), их правка не входит в
          активную задачу. Если правка действительно нужна —
          подними `PLAN_GAP` с обоснованием».
        Любая инструкция `unauthorized_deletion` / `unauthorized_
        rename` / `system_files_touched` подразумевает, что
        `ai-develop` сначала восстанавливает удалённое, потом
        делает остальные шаги rework'а.
      
      Для пунктов `category: migration` пиши конкретно:
        - `registration`: «зарегистрируй `db/changelog/NNN-X.sql`
          в `<master-file>`, формат `- include: { file: …,
          relativeToChangelogFile: true }`»;
        - `entity_to_migration`: «создай changeset
          `NNN-add-<field>-to-<table>.sql`, формат
          `--liquibase formatted sql / --changeset <author>:NNN-…`,
          DDL `ALTER TABLE … ADD COLUMN …`, после чего подтяни в
          master»;
        - `migration_to_entity`: «добавь поле `<field>` в `@Entity`
          `<Class>` с `@Column(name=…)` под существующий DDL»;
        - `modified_existing_changeset`: «откати изменения внутри
          существующего changeset'а, создай новый patch-changeset».
      
      Для пунктов `category: solid` с `sub_category:
      lacks_decomposition` пиши конкретно:
        - «выдели из `<method>` (`<file>:<L1>-<L2>`) под-методы
          `<suggested_extracts>` (глагол+объект), каждый из
          них — одна нумерованная секция исходного метода»;
        - «после рефакторинга в исходном методе не должно
          остаться ни одного комментария `// 1.`/`// 2.`/`// Step`/
          `// Phase` — все секции перенесены в speaking-name методы»;
        - «убедись, что под-методы видны grep'ом: `private \w+
          <suggested_name>\(` в том же `<file>`».
      
      Для пунктов `category: tests` пиши конкретно:
        - `missing_test`: «создай `<expected_test>` (или добавь
          @Test-метод в существующий `<TargetClass>Test.java`),
          сценарий: `<scenarioExpectedOutcome>`, assertion: «X должно
          равняться Y / должно бросать Exception при условии Z»;
        - `empty_test`: «в `<Test>:<method>` добавь хотя бы один
          `assert*` / `verify(...)` на проверяемое поведение»;
        - `unjustified_skip`: «реализуй тест на `<target>` —
          причина `tests: n/a` (`<reason>`) не подтверждена: у
          метода/класса есть поведение, требующее покрытия»;
        - `module_deps_missing`: «добавь `<missing_artifact>` в
          `<module_pom>` (scope=test); если в repo есть parent BOM —
          без `<version>`. После этого Grep `<module_pom>` должен
          содержать `<artifactId>`, и тест `<test_file>` обязан
          компилироваться».
        - `wrong_context_test`: «измени context-аннотацию в
          `<test_file>` на ту, что зафиксирована в
          `implementation-plan.md → ## 5. tests:` для `<target>`
          (например, `@SpringBootTest(classes={Cfg.class})` →
          `@WebMvcTest(FooController.class)`). Сценарии из плана
          (`scenarios[]`) обязаны соответствовать выбранному
          контексту (MockMvc для @WebMvcTest, TestRestTemplate
          для @SpringBootTest)».
      
      ## Verified OK
      Что прошло чек-лист (по файлам/категориям).
      
      ── ФИНАЛЬНЫЙ ШАГ (обязательно) ────────────────────────────────────
      Сохрани СИСТЕМНЫЙ step-summary.json по пути из секции
      «После выполнения работы сохрани итог шага в файл» этого же
      промта. Поля шаблона:
        - `step_id`     — `ai-code-review`;
        - `attempt`     — номер attempt из секции промта;
        - `status`      — `"done"`;
        - `verdict`     — `"approve"` при `Verdict: APPROVE`,
                          `"rework"` при `Verdict: REWORK`
                          (ОБЯЗАНО совпадать с `## Verdict`);
        - `route`       — `"on_success"` при `Verdict: APPROVE`,
                          `"on_rework"` при `Verdict: REWORK`;
        - `actions`     — что проверено (как минимум: `git diff
                          $BASE...HEAD` для дельты — см. ШАГ 1.2,
                          `Read`/`Grep` файлов из дельты, проверка
                          по 9 категориям, формирование отчёта).
                          Включи строку с подобранным `$BASE` и
                          сводку дельты (`<K_add> added, <K_mod>
                          modified, <K_del> deleted, <K_ren>
                          renamed`) — это нужно для аудита и для
                          отладки fallback'а;
        - `issues`      — все Soft Issues + краткие заголовки
                          Critical Issues (если они есть);
        - `rework_instruction` — при rework: строка
                          `"См. code-review-report.md → ## Rework Instructions"`;
        - `output_files`, `project_changes` — заполни по шаблону.
      Без этого файла runtime фейлит ноду на валидации.
      
    routing_type: dynamic
    retry_policy:
      on_errors:
        - AGENT_EXECUTION_FAILED
        - AGENT_SESSION_RESUME_FAILED
        - NODE_VALIDATION_FAILED
        - TRANSITION_NOT_FOUND
      attempts: 15
    produced_artifacts:
      -
        scope: run
        path: code-review-report.md
        required: true
    expected_mutations: []
    on_success:
      transition: command-cleanup-branch
    on_rework:
      transition: ai-develop
      max_loop_count: 3
      keep_changes: true
      session_policy: resume_previous_session
  - id: command-cleanup-branch
    title: Очистка worktree перед пушем
    type: command
    instruction: |
      <#noparse>
      set +e
      
      # ВАЖНО: ничего не пишем в worktree (cleanup-report.md и т.п.).
      # Runtime сам формирует артефакт `cleanup-report.md` в
      # .hgsdlc/nodes/command-cleanup-branch/attempt-N/cleanup-report.md
      # из метаданных ноды + полного stdout/stderr этого скрипта
      # (см. RunStepService.renderArtifactContent). Любой файл в cwd
      # уже не успеет быть подчищенным самим cleanup и протечёт в PR.
      # Поэтому отчёт собираем в stdout, а не через `tee <file>`.
      
      started_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
      
      removed_hgsdlc="no"
      restored_gigacode="skipped"
      base_ref=""
      base_ref_source="none"
      mvn_leaked_dirs_removed=0
      excluded_hgsdlc="no"
      warnings=""
      
      # ── 0. Локальный (некоммитящийся) ignore для .hgsdlc/ ──────────────────
      # Runtime записывает cleanup-report.md в
      # .hgsdlc/nodes/command-cleanup-branch/attempt-N/cleanup-report.md
      # ПОСЛЕ нашего rm -rf .hgsdlc — поэтому файл успевает попасть
      # в финальный commit, если не игнорится.
      # .git/info/exclude — repo-local .gitignore, не коммитится
      # и не правит чужой .gitignore целевого проекта.
      exclude_file="$(git rev-parse --git-path info/exclude 2>/dev/null)"
      if [ -n "$exclude_file" ] && [ -f "$exclude_file" ]; then
        if ! grep -qxF '.hgsdlc/' "$exclude_file" 2>/dev/null; then
          echo '.hgsdlc/' >> "$exclude_file"
          excluded_hgsdlc="added_to_info_exclude"
        else
          excluded_hgsdlc="already_present_in_info_exclude"
        fi
      else
        warnings="$warnings\n- could not resolve .git/info/exclude path"
      fi
      
      # ── 1. Удалить run-артефакты из worktree (.hgsdlc/) ────────────────────
      if [ -d ".hgsdlc" ]; then
        rm -rf .hgsdlc
        if [ ! -e ".hgsdlc" ]; then
          removed_hgsdlc="yes"
        else
          warnings="$warnings\n- failed to remove .hgsdlc/"
        fi
      else
        removed_hgsdlc="absent"
      fi
      # И из git-индекса (на случай, если runtime уже сделал git add)
      git rm -rf --cached --ignore-unmatch .hgsdlc >/dev/null 2>&1 || true
      
      # ── 2. Откат .gigacode/ до состояния base-ветки ────────────────────────
      # Авто-детект base ref: origin/HEAD → origin/master → origin/main → HEAD~1.
      ref_from_head="$(git symbolic-ref refs/remotes/origin/HEAD 2>/dev/null \
        | sed 's@^refs/remotes/@@')"
      if [ -n "$ref_from_head" ] && git rev-parse --verify "$ref_from_head" >/dev/null 2>&1; then
        base_ref="$ref_from_head"
        base_ref_source="origin/HEAD"
      else
        for candidate in origin/master origin/main master main; do
          if git rev-parse --verify "$candidate" >/dev/null 2>&1; then
            base_ref="$candidate"
            base_ref_source="fallback"
            break
          fi
        done
      fi
      if [ -z "$base_ref" ] && git rev-parse --verify HEAD~1 >/dev/null 2>&1; then
        base_ref="HEAD~1"
        base_ref_source="HEAD~1"
      fi
      
      if [ -n "$base_ref" ]; then
        # Снять из индекса всё текущее в .gigacode (включая новые файлы),
        # снести worktree-копию и накатить версию из base_ref.
        git rm -rf --cached --ignore-unmatch .gigacode >/dev/null 2>&1 || true
        rm -rf .gigacode
        if git cat-file -e "$base_ref:.gigacode" 2>/dev/null; then
          git checkout "$base_ref" -- .gigacode 2>/dev/null
          if [ -d ".gigacode" ]; then
            restored_gigacode="restored_from_$base_ref"
          else
            restored_gigacode="checkout_failed"
            warnings="$warnings\n- git checkout $base_ref -- .gigacode failed"
          fi
        else
          # В base нет .gigacode → значит и в нашей ветке его быть не должно.
          restored_gigacode="absent_in_""$base_ref""_and_removed"
        fi
      else
        warnings="$warnings\n- could not detect base ref to restore .gigacode/"
      fi
      
      # ── 3. Подчистить утёкший Maven local repo, если просочился ───────────
      # Расширенный набор маркеров (см. command-build-and-test post-build
      # cleanup для деталей):
      #   - `_remote.repositories`     — резолв из remote repo;
      #   - `maven-metadata-local.xml` — `mvn install` локальных модулей;
      #   - `maven-metadata-*.xml`     — proxy/nexus metadata;
      #   - `resolver-status.properties`;
      #   - `*.lastUpdated`.
      # Удаляем dirname найденного файла (version-папка или artifact-
      # папка), потом срезаем опустевшие group-папки до 8 уровней
      # (group в локальных модулях может быть длинным: ru/sber/loans4b/...).
      scan_roots=""
      for d in . backend server app service api; do
        if [ -d "$d" ]; then
          scan_roots="$scan_roots $d"
        fi
      done
      
      leaked_markers="$(find $scan_roots \
          \( -type f -name '_remote.repositories' \
          -o -type f -name 'maven-metadata-local.xml' \
          -o -type f -name 'maven-metadata-*.xml' \
          -o -type f -name 'resolver-status.properties' \
          -o -type f -name '*.lastUpdated' \) 2>/dev/null \
        | grep -v '/\.git/' \
        | grep -v '/\.m2/' \
        | grep -v '/\.gradle/' \
        | grep -v '/node_modules/' \
        | grep -v "^$mvn_local_repo" \
        || true)"
      
      if [ -n "$leaked_markers" ]; then
        leak_dirs="$(echo "$leaked_markers" | xargs -n1 dirname | sort -u)"
        for ld in $leak_dirs; do
          if [ -d "$ld" ]; then
            rm -rf "$ld"
            git rm -rf --cached --ignore-unmatch "$ld" >/dev/null 2>&1 || true
            mvn_leaked_dirs_removed=$((mvn_leaked_dirs_removed + 1))
          fi
        done
        for ld in $leak_dirs; do
          parent="$(dirname "$ld")"
          for _ in 1 2 3 4 5 6 7 8; do
            [ -z "$parent" ] && break
            [ "$parent" = "." ] && break
            rmdir "$parent" 2>/dev/null || break
            parent="$(dirname "$parent")"
          done
        done
      fi
      
      # ── Финальный отчёт (только в stdout, без записи в worktree) ──────────
      ended_at="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"
      echo "# Cleanup Report"
      echo
      echo "- Started at: $started_at"
      echo "- Ended at:   $ended_at"
      echo "- Removed .hgsdlc/: $removed_hgsdlc"
      echo "- Excluded .hgsdlc/ via .git/info/exclude: $excluded_hgsdlc"
      echo "- Restored .gigacode/: $restored_gigacode"
      echo "- base_ref: ${base_ref:-<none>} (source: $base_ref_source)"
      echo "- Removed leaked Maven version-dirs: $mvn_leaked_dirs_removed"
      if [ -n "$warnings" ]; then
        echo
        echo "## Warnings"
        printf "%b\n" "$warnings"
      fi
      echo
      echo "## Worktree summary after cleanup"
      echo
      echo '```text'
      echo "[ls -la .]"
      ls -la . 2>/dev/null | head -n 50
      echo
      echo "[git status --short]"
      git status --short 2>/dev/null | head -n 200
      echo '```'
      
      # cleanup — best-effort: даже при частичной ошибке не валим run,
      # build/tests уже PASSED. Все проблемы видны в cleanup-report.md.
      exit 0
      </#noparse>
      
    produced_artifacts:
      -
        scope: run
        path: cleanup-report.md
        required: true
    expected_mutations: []
    on_success:
      transition: terminal-complete
  - id: terminal-complete
    title: Флоу завершён
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []