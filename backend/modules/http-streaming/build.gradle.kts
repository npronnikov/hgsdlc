plugins {
    `java-library`
}

dependencies {
    api("org.springframework:spring-webmvc")
    implementation("org.slf4j:slf4j-api")
    compileOnly("org.projectlombok:lombok:1.18.42")
    annotationProcessor("org.projectlombok:lombok:1.18.42")
}
