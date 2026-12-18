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
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
