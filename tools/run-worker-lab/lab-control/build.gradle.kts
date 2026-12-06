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
    commandLine("python3", "-m", "unittest", "discover", "-s", "lab-control/src/integration", "-p", "runtime_*test.py", "-v")
}

val clarification = rootProject.file("fixtures/ai-clarification.txt")
val monaco = rootProject.file("../../frontend/node_modules/monaco-editor")
val npm = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "npm.cmd" else "npm"
val lockfile = layout.projectDirectory.file("package-lock.json")
val installTailwind = tasks.register<Exec>("installTailwind") {
    workingDir = projectDir
    inputs.files("package.json", lockfile)
    outputs.dir("node_modules")
    commandLine(npm, "ci", "--include=dev", "--ignore-scripts", "--no-audit", "--no-fund")
}
val compileLabStyles = tasks.register<Exec>("compileLabStyles") {
    val input = layout.projectDirectory.file("src/main/styles/lab.css").asFile
    val output = layout.buildDirectory.file("generated/lab-styles/lab.css")
    workingDir = projectDir
    dependsOn(installTailwind)
    inputs.files(input, "src/main/resources/static/index.html", lockfile)
    outputs.file(output)
    commandLine(npm, "exec", "--offline", "--", "tailwindcss",
        "--input", input.absolutePath, "--output", output.get().asFile.absolutePath, "--minify")
}

tasks.named<ProcessResources>("processResources") {
    inputs.file(clarification)
    doFirst {
        require(monaco.resolve("min/vs/loader.js").isFile) {
            "Monaco Editor is missing. Run npm ci in the frontend directory."
        }
    }
    from(monaco.resolve("min")) { into("static/monaco") }
    from(files(monaco.resolve("LICENSE"), monaco.resolve("ThirdPartyNotices.txt"))) { into("static/monaco") }
    from(compileLabStyles) { into("static") }
    from(rootProject.file("fixtures/command-flow.yaml")) { into("static") }
    from(rootProject.file("fixtures/external-gate-flow.yaml")) { into("static") }
    from(rootProject.file("../jenkins-emulator/server.js")) {
        into("jenkins/jenkins-emulator")
        rename { "emulator.mjs" }
    }
    from(rootProject.file("../lib/request-parameters.mjs")) { into("jenkins/lib") }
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
