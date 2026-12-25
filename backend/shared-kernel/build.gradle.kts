plugins {
    `java-library`
}

dependencies {
    api("org.springframework:spring-jdbc")
    api("jakarta.persistence:jakarta.persistence-api")
    api("org.springframework:spring-context")
    api("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.17.1")
    implementation("org.yaml:snakeyaml")
    // След способа входа, идентификатор запроса и порт событий аутентификации объявлены в сигнатурах с сервлетным
    // запросом; в runtime сервлетный API даёт роль, а типы декодера токенов нужны только для разбора его отказов
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
