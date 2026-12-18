plugins {
    `java-library`
}

// Distinguish this execution component from :modules:orchestration:execution.
group = "ru.hgd.evaluation"

base {
    archivesName.set("evaluation-execution")
}

dependencies {
    api(project(":modules:evaluation:workflow"))
    implementation(project(":modules:orchestration"))
    implementation(project(":modules:orchestration:execution"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.slf4j:slf4j-api")
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
