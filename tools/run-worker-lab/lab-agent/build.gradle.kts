plugins { application }
application { mainClass.set("ru.hgd.sdlc.lab.agent.LabAgentMain") }
dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.3.0"))
    implementation("com.fasterxml.jackson.core:jackson-databind")
}
