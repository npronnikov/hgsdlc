plugins {
    `java-library`
}

base {
    archivesName.set("scheduler-receiver")
}

dependencies {
    implementation(project(":shared-kernel"))
    api(project(":modules:analytics-api"))
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework.boot:spring-boot")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    implementation("com.fasterxml.jackson.core:jackson-databind")
}
