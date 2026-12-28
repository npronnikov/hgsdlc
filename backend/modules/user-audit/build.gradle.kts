plugins {
    `java-library`
}

dependencies {
    api(project(":modules:user-audit-api"))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    // повтор идемпотентной команды журнал узнаёт по квитанциям команд (ActivityReplays)
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:runtime-settings"))
    // повтор хода ассистента — по сохранённому ответу на ключ хода; маскировка сведений — ассистентским редакторм
    implementation(project(":modules:assistant"))
    // Журнал читает и пишет свою базу через JDBC: своего persistence unit у него нет (AuditStore)
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.liquibase:liquibase-core")
    implementation("org.springframework.kafka:spring-kafka")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")
    implementation("org.slf4j:slf4j-api")
    // метрики журнала: захват, потеря, очередь и доставка; реестр даёт роль, без него метрики без операции
    implementation("io.micrometer:micrometer-core")
    // HTTP- и REST-адаптеры журнала: сервлетный API, Spring Web MVC и Spring Security (факты запроса, отказ в доступе)
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-security")
    // Отклонения JWT и OIDC-журнал входа типизированы классами oauth2, клапан отклонённых запросов — классами Tomcat:
    // в runtime и то и другое даёт роль, у модуля журнала их нет
    compileOnly("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    testImplementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
    compileOnly("org.apache.tomcat.embed:tomcat-embed-core")
    testImplementation(project(":database-schema"))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.postgresql:postgresql")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    // драйвер базы журнала в отдельном процессе читателя топика (journalConsumerJar)
    runtimeOnly("org.postgresql:postgresql")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}

// Отдельный процесс читателя топика журнала: исполняемый jar с загрузчиком Spring Boot, как у ролей.
tasks.register<org.springframework.boot.gradle.tasks.bundling.BootJar>("journalConsumerJar") {
    group = "build"
    description = "Builds the executable JAR of the separate activity journal Kafka consumer process"
    archiveFileName.set("hgsdlc-journal-consumer.jar")
    mainClass.set("ru.hgd.sdlc.bootstrap.JournalConsumerApplication")
    // у модуля нет плагина Spring Boot: версию классов загрузчика задаём сами
    targetJavaVersion.set(org.gradle.api.JavaVersion.VERSION_21)
    manifest.attributes("Implementation-Title" to "hgsdlc-journal-consumer", "Implementation-Version" to version)
    classpath(sourceSets.main.get().runtimeClasspath)
}
