plugins {
    `java-library`
}

base {
    archivesName.set("analytics-observability")
}

dependencies {
    api(project(":modules:analytics-api"))
    api(project(":modules:orchestration-api"))
    implementation(project(":modules:http-streaming"))
    implementation(project(":shared-kernel"))
    api("org.springframework:spring-webmvc")
    implementation("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.springframework.boot:spring-boot")
    implementation("org.slf4j:slf4j-api")
    implementation("jakarta.annotation:jakarta.annotation-api")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
}
