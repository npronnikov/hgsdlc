# optional-gigacode-distribution Specification

> This contract applies to releases that shipped the retired installation CLI. Current installations use [initial setup](../../../docs/user-guide/getting-started/first-run.md).

## Purpose

Обеспечить запуск сервера дистрибуции HGSDLC без локального дистрибутива GigaCode с понятной диагностикой для оператора и предсказуемыми ответами клиентам.

## Requirements

### Requirement: Missing GigaCode does not prevent startup

Сервер SHALL запускать HTTP без `--test`, если ожидаемый `cli.js` отсутствует, при условии корректности остальных параметров запуска. Отсутствие GigaCode SHALL NOT блокировать health, страницу установки, npm manifest, npm-пакет и Maven-маршруты; доступность их артефактов определяется прежними правилами.

#### Scenario: Missing default distribution
- **WHEN** сервер запускается без `--cli-js` и без `--test`, а `<каталог server.py>/dist/gigacode/cli.js` отсутствует
- **THEN** сервер продолжает работать и `/cli/health` возвращает HTTP 200 с телом `ok`
- **AND** страница, npm manifest, npm-пакет, metadata, JAR и checksum доступны при наличии соответствующих корректных файлов

#### Scenario: Missing configured distribution
- **WHEN** `--cli-js` указывает на отсутствующий `/custom/gigacode/cli.js` либо на каталог `/custom/gigacode` без `cli.js`
- **THEN** сервер запускает HTTP без требования отвечать на вопросы или включать `--test`

### Requirement: Missing entrypoint produces an actionable warning

При запуске без ожидаемого `cli.js` сервер SHALL однократно вывести в stderr сообщение уровня `[WARN]`, содержащее абсолютный ожидаемый путь, указание на отсутствие файла и недоступность раздачи GigaCode. Предупреждение SHALL быть видимым без `--verbose`. Сервер SHALL NOT сообщать об успешной раздаче GigaCode в этом режиме.

#### Scenario: Warning with default path
- **WHEN** обычный запуск без `--verbose` обнаруживает отсутствие стандартного `cli.js`
- **THEN** stderr содержит `[WARN]`, полный путь `<каталог server.py>/dist/gigacode/cli.js` и объяснение причины недоступности GigaCode

#### Scenario: Warning with explicit file or directory
- **WHEN** задан отсутствующий `/custom/gigacode/cli.js` либо каталог `/custom/gigacode` без этого файла
- **THEN** предупреждение содержит `/custom/gigacode/cli.js` без ошибочного повторения `/cli.js/cli.js`

### Requirement: Unavailable GigaCode endpoints return a readable error

Если сервер запущен без дистрибутива GigaCode, запросы manifest и архива GigaCode SHALL возвращать HTTP 404 с читаемым пояснением, что дистрибутив недоступен из-за отсутствующего `cli.js`. Сервер SHALL NOT возвращать успешный manifest, пустой архив или тестовую заглушку вместо отсутствующего дистрибутива.

#### Scenario: Manifest and archive are unavailable
- **WHEN** клиент запрашивает `/cli/gigacode/manifest.json` или `/cli/gigacode/download/universal/gigacode.tar.gz` у сервера, запущенного без GigaCode
- **THEN** каждый маршрут возвращает HTTP 404 с пояснением причины
- **AND** после этих запросов `/cli/health` продолжает возвращать HTTP 200

### Requirement: Existing packaging modes remain compatible

При наличии `cli.js` сервер SHALL сохранять упаковку каталога и существующий контракт manifest/архива. Явный режим `--test` SHALL продолжать раздавать заглушку без проверки локального GigaCode. Ошибки чтения и упаковки существующего дистрибутива SHALL NOT превращаться в предупреждение об отсутствующем entrypoint.

#### Scenario: Real distribution exists
- **WHEN** сервер запускается с доступным `cli.js` без `--test`
- **THEN** manifest и архив возвращаются с HTTP 200 и согласованной SHA-256, архив содержит `cli.js` и остальные файлы дистрибутива
- **AND** отсутствует предупреждение об отсутствующем `cli.js`

#### Scenario: Explicit test mode
- **WHEN** сервер запускается с `--test`, а локального `cli.js` нет
- **THEN** manifest и архив заглушки доступны с HTTP 200 без предупреждения об отсутствии локального GigaCode

#### Scenario: Packaging fails after entrypoint validation
- **WHEN** `cli.js` найден, но чтение файлов дистрибутива при упаковке завершается ошибкой
- **THEN** запуск завершается ошибкой упаковки, а не успешным запуском с предупреждением об отсутствии `cli.js`

### Requirement: Distribution availability is determined at startup

Сервер SHALL определять доступность архива при запуске; для включения раздачи после размещения отсутствовавшего `cli.js` требуется перезапуск.

#### Scenario: Distribution is installed after startup
- **WHEN** после запуска без GigaCode оператор размещает корректный дистрибутив в настроенном каталоге
- **THEN** текущий процесс продолжает отвечать HTTP 404 на маршруты GigaCode
- **AND** после перезапуска manifest и архив доступны с HTTP 200
