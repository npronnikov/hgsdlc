plugins {
    `java-library`
    // Общая PostgreSQL для Docker-тестов модулей: src/testFixtures, подключается как testFixtures(project(":database-schema"))
    `java-test-fixtures`
}
