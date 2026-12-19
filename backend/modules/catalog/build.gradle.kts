plugins {
    `java-library`
}

dependencies {
    api(project(":shared-kernel"))
    api(project(":modules:identity"))
    api(project(":modules:integrations"))
    implementation(project(":modules:projects"))
    api("jakarta.persistence:jakarta.persistence-api")
    api("org.springframework.data:spring-data-commons")
    api("com.fasterxml.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.dataformat:jackson-dataformat-yaml")
    implementation("com.networknt:json-schema-validator:1.0.87")
    implementation("org.yaml:snakeyaml")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework:spring-tx")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
