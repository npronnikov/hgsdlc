plugins {
    id("org.springframework.boot") version "3.3.0" apply false
}

subprojects {
    apply(plugin = "java")
    repositories { mavenCentral() }
    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
