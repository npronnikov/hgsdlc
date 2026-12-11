plugins {
    `java-library`
}

dependencies {
    implementation("com.fasterxml.jackson.core:jackson-annotations")
    implementation("com.fasterxml.jackson.core:jackson-databind")

    api("jakarta.persistence:jakarta.persistence-api")
    implementation("org.hibernate.orm:hibernate-core")

    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
