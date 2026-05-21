# Спецификация: Node Checkpoint + Gate Commit (без baseline)

## 1. Цель

Реализовать простой и детерминированный механизм:

1. Чекпоинт ноды создается один раз при первом входе в ноду и хранится как hidden commit.
2. Отдельный baseline не хранится.
3. В gate показывается diff между текущим рабочим деревом и `HEAD`.
4. При rework с `keep_changes=false` выполняется полный откат к чекпоинту целевой ноды с потерей изменений после него.

## 2. Термины

1. **Обычный commit**: коммит в `refs/heads/<branch>`, виден в истории и пушится в remote.
2. **Hidden checkpoint commit**: коммит в `refs/hgdlc/checkpoints/...`, не в истории ветки.
3. **Gate approve commit**: обычный commit, создается только при нажатии approve в human gate.

## 3. Хранение

1. Hidden ref для ноды:
   `refs/hgdlc/checkpoints/<runId>/<nodeId>/base`
2. В БД для `node_execution` обязательно сохраняются:
   1. `pre_attempt_sha`
   2. `checkpoint_ref`
3. Поле `pre_attempt_created_at` рекомендуется оставить для аудита и диагностики.

## 4. Алгоритм выполнения

### 4.1 Вход в AI-ноду

1. Проверить наличие hidden ref `refs/hgdlc/checkpoints/<runId>/<nodeId>/base`.
2. Если ref отсутствует:
   1. Снять snapshot текущего дерева в hidden commit (через plumbing, без движения `HEAD`).
   2. Записать hidden ref на этот commit.
   3. Сохранить SHA в `node_execution.pre_attempt_sha`.
3. Если ref уже есть:
   1. Новый checkpoint не создавать.
   2. Использовать существующий SHA.

### 4.2 Поведение в gate (до решения)

1. Показать diff для tracked/staged/unstaged:
   `git diff --find-renames HEAD --`
2. Показать untracked отдельно:
   `git ls-files --others --exclude-standard`
3. Показать сводку файлов:
   `git diff --name-status --find-renames HEAD --`
4. Это целевой и достаточный набор для gate-review:
   1. tracked (staged + unstaged) берутся из `git diff ... HEAD`
   2. untracked берутся из `git ls-files --others --exclude-standard`
5. Ignored файлы в этот обзор не включаются.

### 4.3 Gate approve

1. Выполнить:
   1. `git add -A`
   2. `git commit -m "hgdlc(approve): gate=<gateId> run=<runId>"`
2. Это единственный обычный commit между gate.

### 4.4 Gate rework

1. Если `keep_changes=true`:
   1. Откат не выполняется.
   2. Переход на target node с текущим деревом.
2. Если `keep_changes=false`:
   1. Найти hidden checkpoint target node.
   2. Выполнить:
      1. `git reset --hard <checkpointSha>`
      2. `git clean -fd`
   3. Все изменения после checkpoint теряются.
   4. Инвалидировать checkpoint-и нод, идущих после target node по фактическому пути выполнения текущего run:
      1. удалить refs `refs/hgdlc/checkpoints/<runId>/<downstreamNodeId>/base`
      2. очистить `pre_attempt_sha/checkpoint_ref` для этих downstream node executions
   5. На повторном заходе в downstream ноду ее checkpoint будет создан заново.

## 5. Сообщения коммитов

### 5.1 Hidden checkpoint commit (служебный)

`hgdlc(checkpoint): run=<runId> node=<nodeId> kind=entry`

Рекомендуемые trailers:

1. `Run-Id: <runId>`
2. `Node-Id: <nodeId>`
3. `Visibility: hidden-ref`
4. `Ref: refs/hgdlc/checkpoints/<runId>/<nodeId>/base`

### 5.2 Gate approve commit (обычный)

`hgdlc(approve): gate=<gateId> run=<runId>`

Рекомендуемые trailers:

1. `Gate-Id: <gateId>`
2. `Run-Id: <runId>`
3. `Decision: approve`

## 6. Кейс: `ИИ1 -> Gate1 -> ИИ2 -> Gate2`, затем rework на `ИИ1`

### 6.1 Первый проход

1. Вход в `ИИ1`: создается hidden checkpoint `C_ii1_base`.
2. `ИИ1` изменяет файлы.
3. `Gate1 approve`: обычный commit `G1` в ветке.
4. Вход в `ИИ2`: создается hidden checkpoint `C_ii2_base` (снимок состояния после `G1`).
5. `ИИ2` изменяет файлы.
6. `Gate2` делает `rework` на `ИИ1` с `keep_changes=false`.

### 6.2 Что делает откат

1. Рантайм делает `reset --hard C_ii1_base` + `clean -fd`.
2. Теряются:
   1. изменения `ИИ1` первого прохода;
   2. approve commit `G1` в текущем положении ветки;
   3. изменения `ИИ2`.
3. Это ожидаемое поведение при полном откате на раннюю ноду.

### 6.3 Второй проход (после отката)

1. `ИИ1` выполняется заново (checkpoint для `ИИ1` не пересоздается, используется старый).
2. `Gate1 approve`: создается новый обычный commit `G1'`.
3. `ИИ2` выполняется заново, и ее checkpoint создается заново (так как старый был инвалидирован при откате на `ИИ1`).
4. `Gate2 approve`: создается обычный commit `G2'`.

## 7. Что будет в истории Git после push

### 7.1 Рекомендуемый режим (пуш только после финального gate)

Если пушить только после завершения второго цикла:

1. В remote уйдет только актуальная линия `HEAD`.
2. В `refs/heads/<branch>` будут `G1'` и `G2'` (и их предки).
3. Hidden checkpoint-коммиты не уйдут, если явно не пушить `refs/hgdlc/*`.

Упрощенно:

`... -> B -> G1' -> G2'`

Где `B` — состояние до запуска flow.

### 7.2 Если `G1` уже был запушен до отката

1. После отката на `C_ii1_base` и повторного цикла история локальной ветки расходится с remote.
2. Для обновления той же ветки понадобится `git push --force-with-lease`.

## 8. Ограничения и инварианты

1. Один run должен выполняться в изолированной ветке/worktree.
2. Rework `keep_changes=false` всегда трактуется как destructive rollback.
3. `git clean -fd` не удаляет ignored-файлы; при необходимости полного сноса использовать отдельную политику с `-fdx`.
4. В UI обязательно предупреждать, что откат на раннюю ноду удалит изменения всех последующих нод и gate-коммиты текущего цикла.
