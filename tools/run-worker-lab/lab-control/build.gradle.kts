plugins { id("org.springframework.boot") }

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.3.0"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    runtimeOnly("org.postgresql:postgresql")
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    workingDir = rootProject.projectDir
}
tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("lab-control.jar")
}

tasks.register<Exec>("integrationTest") {
    group = "verification"
    description = "Checks the cluster through the panel against disposable PostgreSQL and independent JVMs"
    dependsOn("bootJar")
    workingDir = rootProject.projectDir
    val launcher = javaToolchains.launcherFor(java.toolchain)
    doFirst {
        environment("LAB_TEST_JAVA", launcher.get().executablePath.asFile.absolutePath)
    }
    commandLine("python3", "lab-control/src/integration/runtime_cluster_test.py")
}

val clarification = rootProject.file("fixtures/ai-clarification.txt")
val monaco = rootProject.file("../../frontend/node_modules/monaco-editor")
tasks.named<ProcessResources>("processResources") {
    inputs.file(clarification)
    doFirst {
        require(monaco.resolve("min/vs/loader.js").isFile) {
            "Monaco Editor is missing. Run npm ci in the frontend directory."
        }
    }
    from(monaco.resolve("min")) { into("static/monaco") }
    from(files(monaco.resolve("LICENSE"), monaco.resolve("ThirdPartyNotices.txt"))) { into("static/monaco") }
    from(rootProject.file("fixtures/command-flow.yaml")) { into("static") }
    from(rootProject.file("fixtures/runtime-flow.yaml")) {
        into("static")
        rename { "fixture-flow.yaml" }
        filter { line ->
            if (line.trim() == "LAB_ACTION=seed_requirements") {
                (listOf(line) + clarification.readLines().map { "      " + it }).joinToString("\n")
            } else line
        }
    }
}
