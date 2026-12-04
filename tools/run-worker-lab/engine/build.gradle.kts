plugins { `java-library` }
dependencies {
    api(platform("org.springframework.boot:spring-boot-dependencies:3.3.0"))
    api("org.springframework.boot:spring-boot-starter-jdbc")
    api("org.springframework.boot:spring-boot-starter-json")
}
