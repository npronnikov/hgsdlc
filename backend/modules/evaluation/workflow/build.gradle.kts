plugins {
    `java-library`
}

base {
    archivesName.set("evaluation-workflow")
}

dependencies {
    api(project(":modules:evaluation"))
    api(project(":modules:orchestration-api"))
    implementation(project(":shared-kernel"))
    implementation(project(":modules:identity"))
    implementation(project(":modules:projects"))
    implementation(project(":modules:catalog"))
    implementation(project(":modules:orchestration"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.springframework:spring-context")
    implementation("org.springframework:spring-jdbc")
    implementation("org.springframework:spring-tx")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
