import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

plugins {
    `maven-publish`
    id("hytale-mod") version "0.8.1"
}

group = "com.hexvane"
version = "1.2.6"
val javaVersion = 25
val embeddedLibraries by configurations.creating
configurations.implementation { extendsFrom(embeddedLibraries) }

repositories {
    mavenCentral()
    maven("https://maven.hytale-modding.info/releases") {
        name = "HytaleModdingReleases"
    }
    maven("https://cursemaven.com") {
        name = "CurseMaven"
    }
}

dependencies {
    add(embeddedLibraries.name, "org.postgresql:postgresql:42.7.13") { isTransitive = false }
    add(embeddedLibraries.name, "com.zaxxer:HikariCP:7.0.2") { isTransitive = false }
    add(embeddedLibraries.name, "org.slf4j:slf4j-api:2.0.17") { isTransitive = false }
    add(embeddedLibraries.name, "org.slf4j:slf4j-jdk14:2.0.17") { isTransitive = false }
    compileOnly(libs.jetbrains.annotations)
    compileOnly(libs.jspecify)
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<Jar>("jar") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output.resourcesDir)
    from(embeddedLibraries.map { zipTree(it) })
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    // A cached prefab in a jar overrides its JSON regardless of which file is newer.
    exclude("**/*.lpf")
    // Prefab tool backups (prefab_finalize writes .bak) never ship.
    exclude("**/*.bak")
    // Game copies kept beside a source file that also changed (rescueGameEdits) never ship.
    exclude("**/*.ingame-edit")
}

// Update 8 is on the pre-release patchline until it ships; set back to "release" once it does (or pass -PgameChannel=release).
val gameChannel = providers.gradleProperty("gameChannel").getOrElse("pre-release")
val gameInstall: String? = providers.environmentVariable("APPDATA").map { "$it/Hytale/install/$gameChannel/package/game/latest" }.orNull

val atlasVanilla = providers.gradleProperty("atlasAssets").orElse(providers.provider { gameInstall?.let { "$it/Assets.zip" } })
val verifyCustomUiAtlas = tasks.register<Exec>("verifyCustomUiAtlas") {
    group = "verification"
    description = "Predicts the minimum GPU Custom UI atlas from vanilla and the release JAR."
    dependsOn(tasks.jar)
    val releaseJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val checker = layout.projectDirectory.file("scripts/VerifyCustomUiAtlas.java")
    doFirst {
        val vanilla = atlasVanilla.orNull ?: error("Set -PatlasAssets to the installed Assets.zip.")
        val hostedPacks = providers.gradleProperty("atlasExtraPacks").orNull.orEmpty()
            .split(File.pathSeparatorChar).filter { it.isNotBlank() }.map { file(it).absolutePath }
        commandLine(listOf(File(System.getProperty("java.home"), "bin/java").absolutePath, checker.asFile.absolutePath,
            file(vanilla).absolutePath, releaseJar.get().asFile.absolutePath) + hostedPacks)
    }
}

tasks.register("verifyReleaseJar") {
    group = "verification"
    description = "Fails if the release jar accidentally bundles HytaleServer or other blocked packages."
    dependsOn(tasks.jar)
    if (providers.gradleProperty("atlasAssets").isPresent || providers.gradleProperty("atlasExtraPacks").isPresent ||
        atlasVanilla.orNull?.let { file(it).isFile } == true)
        dependsOn(verifyCustomUiAtlas)
    else logger.lifecycle("verifyReleaseJar: vanilla atlas check unavailable. Supply -PatlasAssets=/path/to/Assets.zip to include it.")
    val releaseJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    inputs.file(releaseJar)
    doLast {
        val jarFile = releaseJar.get().asFile
        if (!jarFile.isFile) {
            error("Missing release jar: ${jarFile.absolutePath}")
        }
        val blocked =
            listOf(
                "com/hypixel/hytale/Main.class",
                "org/bouncycastle/",
                "native/win-x64/quiche.dll",
            )
        val jarExe =
            File(System.getProperty("java.home"), "bin/jar.exe").takeIf { it.isFile }
                ?: File(System.getProperty("java.home"), "bin/jar").takeIf { it.isFile }
        if (jarExe == null) {
            logger.lifecycle("verifyReleaseJar: jar tool not found; skipped content checks")
            return@doLast
        }
        val listing =
            ProcessBuilder(jarExe.absolutePath, "tf", jarFile.absolutePath)
                .redirectErrorStream(true)
                .start()
                .inputStream
                .bufferedReader()
                .readText()
        for (pattern in blocked) {
            if (listing.contains(pattern)) {
                error(
                    "Release jar ${jarFile.name} contains $pattern — do not embed HytaleServer on runtimeClasspath merge"
                )
            }
        }
        for (required in listOf("org/postgresql/Driver.class", "org/postgresql/core/v3/ConnectionFactoryImpl.class",
            "com/zaxxer/hikari/HikariDataSource.class", "org/slf4j/LoggerFactory.class", "org/slf4j/jul/JULServiceProvider.class")) {
            if (!listing.lineSequence().any { it.trim() == required }) {
                error("Release jar ${jarFile.name} is missing a database dependency: $required")
            }
        }
        val sizeMb = jarFile.length() / (1024.0 * 1024.0)
        logger.lifecycle("verifyReleaseJar: ${jarFile.name} OK (${"%.1f".format(sizeMb)} MB, no HytaleServer)")
    }
}

hytale {
    // Uncomment to add Assets.zip to external libraries (very large; IDE may become slow).
    //
    // addAssetsDependency = true

    // The game patchline this mod builds and runs against (gameChannel above).
    updateChannel = gameChannel

    // Update 8 no longer ships HytaleServer.aot.config, but hytale-mod 0.8.1 refuses to configure without one of its
    // startup cache files beside the server. Point it at a local folder with an empty placeholder (Java skips an
    // unusable cache with a logged error and starts normally) and keep the real server jar from the install.
    val installedServer = gameInstall?.let { file("$it/Server") }
    if (installedServer != null && !installedServer.resolve("HytaleServer.aot.config").exists() && !installedServer.resolve("HytaleServer.aot").exists()) {
        val placeholder = layout.buildDirectory.dir("hytale-server").get().asFile
        placeholder.mkdirs()
        placeholder.resolve("HytaleServer.aot").takeIf { !it.exists() }?.writeBytes(ByteArray(0))
        serverDir = placeholder
        serverJar = installedServer.resolve("HytaleServer.jar")
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }

    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:removal", "-Xlint:unchecked"))
}

tasks.test {
    useJUnitPlatform()
    // Native DTO and codec tests use the installed server API without embedding it in the release jar.
    classpath += sourceSets.main.get().compileClasspath
}

tasks.named<ProcessResources>("processResources") {
    var replaceProperties = mapOf(
        "plugin_group" to findProperty("plugin_group"),
        "plugin_maven_group" to project.group,
        "plugin_name" to project.name,
        "plugin_version" to project.version,
        "server_version" to findProperty("server_version"),

        "plugin_description" to findProperty("plugin_description"),
        "plugin_website" to findProperty("plugin_website"),

        "plugin_main_entrypoint" to findProperty("plugin_main_entrypoint"),
        "plugin_author" to findProperty("plugin_author")
    )

    filesMatching("manifest.json") {
        expand(replaceProperties)
    }

    inputs.properties(replaceProperties)
}

tasks.withType<Jar> {
    manifest {
        attributes["Specification-Title"] = rootProject.name
        attributes["Specification-Version"] = version
        attributes["Implementation-Title"] = project.name
        attributes["Implementation-Version"] =
            providers.environmentVariable("COMMIT_SHA_SHORT")
                .map { "${version}-${it}" }
                .getOrElse(version.toString())
    }
}

publishing {
    repositories {
        // Put publish repositories here, not dependency repositories.
    }

    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

idea {
    module {
        isDownloadSources = true
        isDownloadJavadoc = true
    }
}

tasks.register<Copy>("syncAssets") {
    group = "hytale"
    description = "Copies ALL of build/resources/main over source, overwriting source edits. Prefer runServer's automatic copy back (rescueGameEdits)."

    from(layout.buildDirectory.dir("resources/main"))
    into("src/main/resources")
    exclude("manifest.json")
    duplicatesStrategy = DuplicatesStrategy.INCLUDE

    doLast {
        println("Assets successfully synced from game to source code.")
    }
}

// ---- Copying in-game asset edits back to source -------------------------------------------------------------------
// runServer plays from build/resources/main, so anything saved in game (prefab editor, asset editor) lands there, and the
// next processResources would overwrite it. When runServer starts it records a fingerprint of every asset; after it
// stops, rescueGameEdits copies back only the files that changed in game. A file that also changed in source meanwhile
// is never overwritten: the game's copy is saved beside it as <name>.ingame-edit. Every source file it replaces is first
// backed up under run/game-edit-backups/. processResources runs the rescue first, so edits left by a server that was
// killed before its finalizer ran are still saved by the next build. runServerNoSync records nothing, so it never syncs.
val gameAssetsDir = layout.buildDirectory.dir("resources/main").get().asFile
val sourceAssetsDir = layout.projectDirectory.dir("src/main/resources").asFile
val gameEditSnapshot = layout.buildDirectory.file("tmp/game-edit-snapshot.txt").get().asFile
val gameEditBackups = layout.projectDirectory.dir("run/game-edit-backups").asFile

fun gameEditSyncable(rel: String) = rel != "manifest.json" && !rel.endsWith(".lpf") && !rel.endsWith(".bak") && !rel.endsWith(".ingame-edit")
fun gameEditHash(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
fun gameEditFiles(root: File): Map<String, File> =
    if (!root.isDirectory) emptyMap()
    else root.walkTopDown().filter { it.isFile }.associateBy { it.relativeTo(root).invariantSeparatorsPath }.filterKeys { gameEditSyncable(it) }

fun recordGameEditSnapshot() {
    val lines = gameEditFiles(gameAssetsDir).map { (rel, f) ->
        val src = File(sourceAssetsDir, rel)
        rel + "\t" + gameEditHash(f) + "\t" + (if (src.isFile) gameEditHash(src) else "")
    }
    gameEditSnapshot.parentFile.mkdirs()
    gameEditSnapshot.writeText(lines.joinToString("\n"))
}

fun rescueGameEdits(log: org.gradle.api.logging.Logger) {
    if (!gameEditSnapshot.isFile) return
    val before = gameEditSnapshot.readLines().filter { it.isNotBlank() }.associate { line ->
        val parts = line.split("\t"); parts[0] to (parts.getOrElse(1) { "" } to parts.getOrElse(2) { "" })
    }
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    var copied = 0; var kept = 0
    for ((rel, game) in gameEditFiles(gameAssetsDir)) {
        val now = gameEditHash(game)
        val was = before[rel]
        if (was != null && was.first == now) continue
        val dest = File(sourceAssetsDir, rel)
        val srcNow = if (dest.isFile) gameEditHash(dest) else null
        if (srcNow == now) continue
        if (srcNow == null || srcNow == (was?.second ?: "")) {
            if (dest.isFile) dest.copyTo(File(gameEditBackups, "$stamp/$rel"), overwrite = true)
            game.copyTo(dest, overwrite = true)
            log.lifecycle("Copied in-game edit back to source: $rel")
            copied++
        } else {
            game.copyTo(File(dest.path + ".ingame-edit"), overwrite = true)
            log.warn("Kept both: $rel changed in source and in game. The game's version is saved as ${dest.name}.ingame-edit")
            kept++
        }
    }
    gameEditSnapshot.delete()
    log.lifecycle("In-game edits: $copied copied back to source" + (if (kept > 0) ", $kept saved beside source as .ingame-edit" else "") + ".")
}

val rescueGameEditsTask = tasks.register("rescueGameEdits") {
    group = "hytale"
    description = "Copies assets changed in game during the last runServer back into src/main/resources. Runs by itself after runServer and before every resource copy."
    outputs.upToDateWhen { false }
    doLast { rescueGameEdits(logger) }
}
tasks.named("processResources") { dependsOn(rescueGameEditsTask) }
// The same copy, run after runServer stops. A separate task, because Gradle runs a task only once per command and
// rescueGameEdits has already run before processResources by then.
val copyBackGameEditsTask = tasks.register("copyBackGameEdits") {
    group = "hytale"
    description = "Copies assets changed in game back into src/main/resources when runServer stops."
    outputs.upToDateWhen { false }
    doLast { rescueGameEdits(logger) }
}

afterEvaluate {
    val runServerTask = tasks.findByName("runServer") ?: tasks.findByName("server")
    if (runServerTask == null) {
        logger.warn("Could not find 'runServer' or 'server' task (hytale-mod); development server aliases unavailable.")
        return@afterEvaluate
    }
    if (runServerTask !is JavaExec) {
        logger.warn("Task '${runServerTask.name}' is not JavaExec; skipping development server aliases.")
        return@afterEvaluate
    }
    val runServer = runServerTask as JavaExec
    runServer.jvmArgs = runServer.jvmArgs.filter { it.isNotBlank() }
    // Gradle launch tasks are development entry points. Keep the shipped plugin's
    // production default, and preserve an explicitly configured production environment.
    if (!runServer.environment.containsKey("ETERNIA_MODE")) {
        runServer.environment("ETERNIA_MODE", "local")
    }
    // The chat dock uses the game's server driven interface preview, which the server only enables with this flag.
    runServer.systemProperty("hytale.serverside_ui_preview", "true")
    // Copy what was changed in game back to source when the server stops (see rescueGameEdits above).
    runServer.dependsOn(tasks.named("processResources"))
    runServer.doFirst { recordGameEditSnapshot() }
    runServer.finalizedBy(copyBackGameEditsTask)

    tasks.register<JavaExec>("runServerNoSync") {
        group = "hytale"
        description =
            "Like runServer, but in-game asset edits are NOT copied back to source when it stops."
        classpath = runServer.classpath
        mainClass = runServer.mainClass
        mainModule = runServer.mainModule
        modularity.inferModulePath = runServer.modularity.inferModulePath
        jvmArgs = runServer.jvmArgs.filter { it.isNotBlank() }
        workingDir = runServer.workingDir
        args = runServer.args
        systemProperties = runServer.systemProperties
        environment = runServer.environment
        standardInput = runServer.standardInput
        isIgnoreExitValue = runServer.isIgnoreExitValue
        javaLauncher = runServer.javaLauncher
        enableAssertions = runServer.enableAssertions
    }
    val localServer = tasks.register<JavaExec>("runServerLocal") {
        group = "hytale"
        description = "Authenticated loopback development server at 127.0.0.1:5523 in run-local, with durable local storage and no asset sync."
        dependsOn(tasks.classes)
        classpath = runServer.classpath
        mainClass = runServer.mainClass
        mainModule = runServer.mainModule
        modularity.inferModulePath = runServer.modularity.inferModulePath
        jvmArgs = runServer.jvmArgs.filter { it.isNotBlank() && !it.startsWith("-XX:AOT") && !it.startsWith("-XX:SharedArchiveFile") }
        val nativeSmoke = providers.gradleProperty("nativeSmoke").isPresent
        val hubCopy = providers.gradleProperty("managedHubCopy").orNull?.let { file(it) }
        require(hubCopy == null || nativeSmoke) { "A managed Hub recovery fixture requires -PnativeSmoke" }
        workingDir = if (nativeSmoke) layout.buildDirectory.dir("native-smoke/${System.currentTimeMillis()}").get().asFile else layout.projectDirectory.dir("run-local").asFile
        val localArgs = mutableListOf<String>()
        val replaced = setOf("--bind", "-b", "--auth-mode", "--universe", "--session-token", "--identity-token")
        var skipValue = false
        for (arg in runServer.args) {
            if (skipValue) { skipValue = false; continue }
            if (arg in replaced) { skipValue = true; continue }
            if (replaced.any { arg.startsWith("$it=") } || arg == "--allow-op" || arg == "--disable-sentry") continue
            localArgs.add(arg)
        }
        // Offline auth rejects multiplayer clients, even when server OAuth is present.
        // Only the headless smoke run should use it.
        val authMode = if (nativeSmoke) "offline" else "authenticated"
        args = localArgs + listOf("--bind", "127.0.0.1:5523", "--auth-mode", authMode, "--allow-op", "--disable-sentry")
        systemProperties = runServer.systemProperties
        environment = runServer.environment
        environment("ETERNIA_MODE", "local")
        if (nativeSmoke) environment("ETERNIA_NATIVE_SMOKE", "1")
        environment("ETERNIA_BRIDGE_ADDRESS", "127.0.0.1")
        standardInput = System.`in`
        javaLauncher = runServer.javaLauncher
        enableAssertions = runServer.enableAssertions
        doFirst {
            if (hubCopy != null) {
                require(!workingDir.exists()) { "The recovery fixture must start in a fresh smoke directory" }
                require(hubCopy.resolve("universe/worlds/default/chunks").isDirectory &&
                    hubCopy.resolve("mods/Hexvane_EterniaMod/managed-hub-services/current.pointer").isFile)
                project.copy {
                    from(hubCopy)
                    include("universe/worlds/default/chunks/**", "universe/worlds/default/config.json",
                        "mods/Hexvane_EterniaMod/managed-hub-services/**", "mods/Hexvane_EterniaMod/housing-infrastructure.json",
                        "verified-missing.txt")
                    into(workingDir)
                }
                val allowlist = workingDir.resolve("verified-missing.txt")
                if (!allowlist.exists()) allowlist.createNewFile()
                environment("ETERNIA_NATIVE_CASE", "recover-hub-copy")
            }
            workingDir.mkdirs()
            if (!nativeSmoke) logger.lifecycle("Eternia local playtest: connect to 127.0.0.1:5523 (authenticated; ${if (environment["ETERNIA_DATABASE_URL"].toString().startsWith("jdbc:postgresql://")) "PostgreSQL" else "local file"} storage).")
        }
    }
    tasks.register<JavaExec>("runServerPostgres") {
        group = "hytale"
        description = "Isolated PostgreSQL playtest at 127.0.0.1:5524; start through scripts/postgres-local.ps1 Game."
        dependsOn(tasks.classes)
        val local = localServer.get()
        classpath = local.classpath
        mainClass = local.mainClass
        mainModule = local.mainModule
        modularity.inferModulePath = local.modularity.inferModulePath
        jvmArgs = local.jvmArgs
        args = local.args.map { if (it == "127.0.0.1:5523") "127.0.0.1:5524" else it }
        systemProperties = local.systemProperties
        environment = local.environment
        workingDir = layout.projectDirectory.dir("run-postgres").asFile
        standardInput = System.`in`
        javaLauncher = local.javaLauncher
        enableAssertions = local.enableAssertions
        doFirst {
            require(!providers.gradleProperty("nativeSmoke").isPresent) { "PostgreSQL playtests must use authenticated multiplayer; nativeSmoke is a separate file-backed test." }
            require(environment["ETERNIA_DATABASE_URL"].toString().startsWith("jdbc:postgresql://")) { "Run scripts/postgres-local.ps1 Game to configure the isolated local PostgreSQL database." }
            workingDir.mkdirs()
            logger.lifecycle("Eternia PostgreSQL playtest: connect to 127.0.0.1:5524 (run-postgres world; authenticated).")
        }
    }
}
