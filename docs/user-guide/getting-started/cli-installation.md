# Установка через пользовательский CLI

CLI устанавливает и запускает опубликованную JAR-сборку HG SDLC. Этот путь подходит пользователю, которому не нужно собирать исходники. Нужны Node.js 18+, Java 21+ и URL внутреннего сервера дистрибуции.

## Установить CLI

Откройте страницу сервера дистрибуции и скопируйте сформированную команду. Она имеет вид:

```bash
npm exec --yes --package=https://<distribution-host>/cli/hgsdlc-cli-latest.tgz -- hgsdlc install
```

Команда ставит CLI в пользовательский каталог и запускает диагностику. Если установщик попросил обновить `PATH`, откройте новый терминал и проверьте:

```bash
hgsdlc --version
hgsdlc doctor
```

## Подготовить runtime

```bash
hgsdlc setup
```

Текущий managed setup устанавливает/проверяет GigaCode. Для Qwen, Claude, Codex и OpenCode установите и авторизуйте CLI/ACP adapter самостоятельно, затем настройте его в Settings после запуска приложения.

## Выбрать базу

Без дополнительной настройки приложение запускается с локальным профилем и H2. Для постоянного PostgreSQL выполните интерактивную настройку:

```bash
hgsdlc configure
```

CLI сохранит параметры подключения в пользовательской конфигурации и применит их при следующем `run`.

## Запустить

```bash
hgsdlc run
```

CLI скачивает проверенную JAR-версию, запускает ее через Java и ожидает health endpoint. Полезные команды:

```bash
hgsdlc run --version 2.1.0
hgsdlc run --port 8081
hgsdlc logs
hgsdlc stop
```

Доступность версии определяется сервером дистрибуции. Если JAR не скачивается, проверьте URL, сеть, checksum response и локальный cache в `~/.hgsdlc`.

## Для разработчика сервера дистрибуции

Из корня этого репозитория соберите JAR и поместите его в `cli/dist`, затем запустите server:

```bash
cd backend
./gradlew bootJar
cp build/libs/*.jar ../cli/dist/
cd ..
python3 cli/server.py --host 127.0.0.1 --port 8081
```

Откройте `http://127.0.0.1:8081` и используйте показанную install command. Это локальный тестовый канал, не production registry.

[Назад: исходники](local-installation.md) · [Далее: Docker Compose](docker-installation.md)
