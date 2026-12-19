# План проверки зависимости scheduler-worker-sync

**Цель** — исключить запуск Control Plane или standalone с адресными заданиями Scheduler без механизма создания их экземпляров для Worker.

**Граница изменения** — существующая фабрика `SchedulerRuntimeConfiguration.schedulerEngine`, непосредственно после разбора `hgsdlc.scheduler.jobs`. Если в явном списке есть задание с `Scope.WORKER`, список обязан содержать `scheduler-worker-sync`. Ошибка конфигурации отклоняется до создания движка. Списки только с глобальными заданиями и стандартный состав заданий допустимы.

## Реализация

- [x] Добавить `backend/modules/scheduling/src/test/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfigurationTest.java`. Проверить отказ для `pr-queue` и `run-schedule-dispatch,benchmark-judge`. Проверить создание движка для `pr-queue,scheduler-worker-sync` и `run-schedule-dispatch`.
- [x] Запустить `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew --offline :modules:scheduling:test --tests '*SchedulerRuntimeConfigurationTest'` из `backend/`. До исправления обе проверки отказа упали, обе проверки корректных конфигураций прошли.
- [x] В `backend/modules/scheduling/src/main/java/ru/hgd/sdlc/scheduler/SchedulerRuntimeConfiguration.java` после разбора списка добавить проверку зависимости:

  ```java
  if (!enabled.contains(SchedulerJobName.SCHEDULER_WORKER_SYNC)
          && enabled.stream().anyMatch(job -> job.scope() == SchedulerJobName.Scope.WORKER)) {
      throw new IllegalStateException("hgsdlc.scheduler.jobs requires scheduler-worker-sync when worker jobs are enabled");
  }
  ```

- [x] Повторить целевой тест в составе полного набора Scheduling и проверить контексты API/standalone командой `JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew --offline :modules:scheduling:test :standalone:test --tests '*ApiRoleContextTest' --tests '*StandaloneCompositionContractTest'` из `backend/`.
- [x] Проверить итоговый diff. В production-коде добавлена одна проверка, тесты покрывают оба ошибочных и оба допустимых списка.

## Результат проверки

Gradle завершился успешно. Пройден 41 тест Scheduling (включая 4 новых случая и тесты PostgreSQL), 12 контекстных тестов API/standalone. Падений и пропусков нет.
