plugins {
    `java-library`
}

dependencies {
    api(project(":modules:orchestration-api"))
    api(project(":shared-kernel"))
    api(project(":modules:identity"))
    api(project(":modules:projects"))
    api(project(":modules:catalog"))
    api(project(":modules:integrations"))
    api(project(":modules:configuration"))
    api(project(":modules:notifications-api"))
    api(project(":modules:analytics-api"))
    api(project(":modules:evaluation"))
    api(project(":modules:scheduling:receiver"))
    api("jakarta.persistence:jakarta.persistence-api")
    api("org.springframework.data:spring-data-commons")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-autoconfigure")
    implementation("org.springframework:spring-tx")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("org.freemarker:freemarker:2.3.34")
    implementation("org.yaml:snakeyaml")
    implementation("org.apache.poi:poi:5.5.1")
    implementation("org.apache.poi:poi-scratchpad:5.5.1")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
