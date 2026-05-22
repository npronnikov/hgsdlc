---
version: "1.0"
last_updated: 2026-05-31
---

# Дизайн: Node Checkpoint (Контрольная точка ноды)

## Обзор

Checkpoint'ы реализованы как скрытые git-коммиты, хранящиеся в `refs/hgdlc/checkpoints/...`. Они создаются с помощью git-команд низкого уровня (plumbing) без перемещения `HEAD`, поэтому никогда не появляются в истории ветки. SHA хранится в `node_executions.pre_attempt_sha` для операций отката и diff.

---

## Структура git ref'ов

```
refs/hgdlc/checkpoints/<runId>/<nodeId>/base
```

Один ref на пару (run, node). Если ref существует — checkpoint уже создан.

---

## Поля в БД (в `node_executions`)

| Поле | Описание |
|------|---------|
| `pre_attempt_sha` | SHA скрытого checkpoint-коммита |
| `checkpoint_ref` | Полный путь ref'а: `refs/hgdlc/checkpoints/<runId>/<nodeId>/base` |
| `pre_attempt_created_at` | Временная метка создания checkpoint'а (для аудита/диагностики) |

---

## Алгоритм создания checkpoint'а

```
takePreAttemptCheckpoint(runId, nodeId, workspaceRoot):

1. Проверить наличие существующего ref'а:
   git show-ref refs/hgdlc/checkpoints/<runId>/<nodeId>/base

2. Если ref отсутствует:
   a. Создать объект дерева из текущего рабочего пространства (git plumbing — без перемещения HEAD):
      treeHash = git write-tree
   b. Создать объект коммита:
      commitHash = git commit-tree <treeHash> -m "hgdlc(checkpoint): run=<runId> node=<nodeId> kind=entry"
      (с трейлерами: Run-Id, Node-Id, Visibility: hidden-ref, Ref)
   c. Записать ref:
      git update-ref refs/hgdlc/checkpoints/<runId>/<nodeId>/base <commitHash>
   d. Сохранить: node_execution.pre_attempt_sha = commitHash
                  node_execution.checkpoint_ref = <путь к ref'у>

3. Если ref уже существует:
   → Прочитать существующий SHA, использовать как pre_attempt_sha (новый коммит не создаётся)
```

---

## Ревью гейта — git-команды

```bash
# Отслеживаемые изменения (staged + unstaged) относительно HEAD
git diff --find-renames HEAD --

# Неотслеживаемые файлы
git ls-files --others --exclude-standard

# Краткая сводка по файлам
git diff --name-status --find-renames HEAD --
```

Эти команды выполняются `GitReviewService`, и их вывод возвращается на фронтенд для отображения в панели ревью гейта.

---

## Коммит одобрения гейта

```bash
git add -A
git commit -m "hgdlc(approve): gate=<gateId> run=<runId>"
# Трейлеры: Gate-Id, Run-Id, Decision: approve
```

Это **единственный обычный коммит**, создаваемый между нодами гейтов. Все изменения, произведённые AI, накапливаются в рабочем дереве до явного одобрения.

---

## Откат — keep_changes = false

```
rollbackToCheckpoint(runId, targetNodeId, workspaceRoot):

1. Разрешить pre_attempt_sha для targetNodeId из node_executions

2. git reset --hard <pre_attempt_sha>
3. git clean -fd

4. Аннулировать downstream-ноды (ноды, выполнившиеся после targetNodeId в фактическом пути этого запуска):
   для каждого downstreamNodeId:
     git update-ref -d refs/hgdlc/checkpoints/<runId>/<downstreamNodeId>/base
     UPDATE node_executions SET pre_attempt_sha=null, checkpoint_ref=null
     WHERE run_id=<runId> AND node_id=<downstreamNodeId>
```

---

## Форматы сообщений коммитов

### Скрытый checkpoint-коммит (внутренний для сервиса)
```
hgdlc(checkpoint): run=<runId> node=<nodeId> kind=entry

Run-Id: <runId>
Node-Id: <nodeId>
Visibility: hidden-ref
Ref: refs/hgdlc/checkpoints/<runId>/<nodeId>/base
```

### Коммит одобрения гейта (история ветки)
```
hgdlc(approve): gate=<gateId> run=<runId>

Gate-Id: <gateId>
Run-Id: <runId>
Decision: approve
```

---

## Проектные решения

### Решение: Скрытые ref'ы вместо stash или ветки
**Выбор:** Checkpoint'ы хранятся в `refs/hgdlc/checkpoints/...`, никогда в `refs/heads/`.  
**Обоснование:** Ref'ы веток видны операторам, CI и remote. Checkpoint-коммиты — внутреннее хозяйство и не должны засорять историю ветки или случайно пушиться. Пространство имён ref'ов git поддерживает произвольные иерархии `refs/`; использование выделенного префикса обеспечивает полную изоляцию.  
**Альтернативы:** Git stash — отклонено, так как stash не структурирован по run/node и легко повреждается при параллельных операциях. Отдельная ветка — отклонено, так как появляется в `git branch` и на remote, создавая путаницу.

### Решение: git write-tree / commit-tree (plumbing) вместо git commit
**Выбор:** Использовать git-команды низкого уровня для создания объекта коммита без перемещения HEAD.  
**Обоснование:** `git commit` всегда продвигает HEAD. Checkpoint должен снять снимок текущего дерева без создания коммита в истории ветки. Plumbing-команды (`write-tree`, `commit-tree`, `update-ref`) достигают этого точно.  
**Альтернативы:** `git stash` + восстановление — отклонено (см. выше). `git commit` + `git reset HEAD~1` — отклонено, так как временно перемещает HEAD, создавая окно состояния гонки.

### Решение: Повторное использование существующего checkpoint'а при повторном входе после доработки
**Выбор:** Если скрытый ref уже существует — новый checkpoint не создаётся.  
**Обоснование:** Checkpoint представляет «состояние до того, как эта нода впервые выполнилась в этом запуске». При доработке состояние уже восстановлено до исходного checkpoint'а; создание нового перезаписало бы точку отсчёта состоянием, восстановленным при доработке, — что идентично и не имеет ценности, создавая потенциальную путаницу.  
**Альтернативы:** Всегда создавать новый checkpoint — отклонено, так как теряется исходная базовая линия до первой попытки.
