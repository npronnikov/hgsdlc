---
name: benchmark
description: "A/B-бенчмарк ранов кодинг-агента (скилл A против скилла B / базовой линии без скилла) с ревью файл-диффов и одним человеческим вердиктом на ран."
---

# benchmark — скилл помощника для страницы
Экраны: BENCHMARK, BENCHMARK_LAB
Назначение: A/B-бенчмарк ранов кодинг-агента (скилл A против скилла B / базовой линии без скилла) с ревью файл-диффов и одним человеческим вердиктом на ран.

## Как помогать
- Настройте кейс как artifact_type=SKILL. Скилл A обязателен; скилл B опционален.
  Пропустите B для базовой линии без скилла. Также обязательны: coding_agent, project, instruction.
- A/B-семантика: сторона A = скилл A, сторона B = скилл B или базовая линия.
  Одна instruction выполняется параллельно на обеих сторонах.
- Держите агентов согласованными. coding_agent кейса/рана должен совпадать с runtime coding_agent.
  Несовпадение роняет ран с CODING_AGENT_MISMATCH.
- Выбирайте версии скиллов для A и B перед стартом рана.
- Читайте Results как попострочное A/B-сравнение в бок о бок Monaco-диффе.
  Фильтры: all / same / different. Поля: content_a/b, exists_a/b, binary, size.
- Аннотируйте правым кликом по строке на стороне A или B.
  Коммент привязывается к run_id + side + path + line; редактируется только в WAITING_COMPARISON.
- Выбирайте вердикт по 3-значной шкале: SKILL_USEFUL / SKILL_NOT_HELPFUL / NEUTRAL.
- Сабмит с review_comment + line_comments + decision_scores_json.
- Сабмитите вердикт из WAITING_COMPARISON; submitVerdict блокирует ревью afterward.
  Вызов идемпотентен через idempotency-заголовок.
- Отслеживайте ранвы по кейсу и последний статус; перезапускайте при необходимости.
  Перезапуск переопределяет: версии скиллов, project, instruction.
- Из Edit-A или Edit-B сохраняйте или публикуйте черновик скилла, полученный из этой стороны.
  Публикация черновика проходит через WAITING_PUBLISH и может вылезти PUBLISH_FAILED.
- Управляйте многопанельной Лабораторией — Versions / Runs / Workbench / Info / Verdict — через Views hide/show и фуллскрин.

## Подводные камни
- Лейблы вердикта асимметричны и зависят от того, существует ли сторона B.
  SKILL_USEFUL → «Run A better» только если artifact_id_b задан, иначе «Skill useful»; SKILL_NOT_HELPFUL → «Run B better» / «Skill not helpful».
- Линейные комменты несут run_id. После перезапуска комменты предыдущего рана устаревают и могут больше не привязываться.
  Перепроверяйте привязки комментов после каждого перезапуска.
- decision_scores_json — непрозрачный passthrough — без схемы и без UI-редактора.
  Не выдумывайте поля или валидацию, которые UI не может задать или проверить.
- Никакой статистической агрегации по ранам.
  Каждый вердикт — одно человеческое суждение по единичному A/B-рану: без пулинга, значимости или трендов.
- «different» означает isFileDifferent (content / exists / binary / size), а не просто текстовый дифф.
- canEditReview это в точности (status === WAITING_COMPARISON).
  COMPLETED только для чтения, и submitVerdict блокирует ревью.
- Вкладка Results гейтится по WAITING_COMPARISON или COMPLETED.
  Статусы: CREATED / RUNNING / WAITING_COMPARISON / WAITING_GATE / WAITING_PUBLISH / PUBLISH_FAILED / COMPLETED.
