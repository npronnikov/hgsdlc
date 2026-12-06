plugins {
    id("org.springframework.boot") version "3.3.0" apply false
}

providers.gradleProperty("labBuildRoot").orNull?.let { outputRoot ->
    allprojects {
        layout.buildDirectory.set(file("$outputRoot/${project.name}"))
    }
}

subprojects {
    apply(plugin = "java")
    repositories { mavenCentral() }
    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
}
