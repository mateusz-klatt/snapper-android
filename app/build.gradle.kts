import java.io.StringReader
import java.util.Locale
import java.util.Properties
import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.ListProperty
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    jacoco
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

jacoco {
    toolVersion = libs.versions.jacoco.get()
}

val releaseVersionCode = providers.environmentVariable("SNAPPER_VERSION_CODE").orElse("1008").get()
    .toIntOrNull()?.takeIf { it in 1..2_100_000_000 }
    ?: error("SNAPPER_VERSION_CODE must be an integer between 1 and 2100000000")
val releaseVersionName = providers.environmentVariable("SNAPPER_VERSION_NAME").orElse("4.0.0").get()
require(releaseVersionName.length <= 100 && Regex("""(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-(0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)(\.(0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*))*)?(\+[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?""").matches(releaseVersionName)) {
    "SNAPPER_VERSION_NAME must be a SemVer string of at most 100 characters"
}
val uploadSigning = listOf("ANDROID_UPLOAD_KEYSTORE_PATH", "ANDROID_UPLOAD_STORE_PASSWORD", "ANDROID_UPLOAD_KEY_ALIAS", "ANDROID_UPLOAD_KEY_PASSWORD")
    .associateWith { providers.environmentVariable(it).orNull }
val hasUploadSigning = uploadSigning.values.any { !it.isNullOrBlank() }
require(!hasUploadSigning || uploadSigning.values.all { !it.isNullOrBlank() }) {
    "Upload signing requires ANDROID_UPLOAD_KEYSTORE_PATH, ANDROID_UPLOAD_STORE_PASSWORD, ANDROID_UPLOAD_KEY_ALIAS and ANDROID_UPLOAD_KEY_PASSWORD"
}

android {
    testCoverage {
        jacocoVersion = libs.versions.jacoco.get()
    }
    namespace = "ch.snapper.android"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "ch.snapper.android"
        minSdk = 26
        targetSdk = 37
        versionCode = releaseVersionCode
        versionName = releaseVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasUploadSigning) {
            create("upload") {
                storeFile = file(requireNotNull(uploadSigning["ANDROID_UPLOAD_KEYSTORE_PATH"]))
                storePassword = uploadSigning["ANDROID_UPLOAD_STORE_PASSWORD"]
                keyAlias = uploadSigning["ANDROID_UPLOAD_KEY_ALIAS"]
                keyPassword = uploadSigning["ANDROID_UPLOAD_KEY_PASSWORD"]
            }
        }
    }
    buildTypes {
        debug {
            enableUnitTestCoverage = true
            enableAndroidTestCoverage = true
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            buildConfigField("String", "DEFAULT_BACKEND_URL", "\"http://10.0.2.2:8000\"")
        }
        release {
            if (hasUploadSigning) signingConfig = signingConfigs.getByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "DEFAULT_BACKEND_URL", "\"\"")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        generateLocaleConfig = true
        val resDir = file("src/main/res")
        val supportedLanguagesFile = layout.projectDirectory.file("supported-languages.txt")
        val rawCatalog = providers.fileContents(supportedLanguagesFile).asText.get()
        val bcp47Pattern = Regex("""^[a-z]{2,3}(?:-[A-Z][a-z]{3})?(?:-(?:[A-Z]{2}|\d{3}))?$""")
        val supportedLocaleTags = StringReader(rawCatalog).readLines().mapIndexed { index, line ->
            require(line.isNotEmpty() && line == line.trim()) {
                "Invalid blank line or surrounding whitespace at line ${index + 1} in ${supportedLanguagesFile.asFile}"
            }
            require(bcp47Pattern.matches(line) && Locale.Builder().setLanguageTag(line).build().toLanguageTag() == line) {
                "Invalid BCP-47 tag '$line' at line ${index + 1} in ${supportedLanguagesFile.asFile}"
            }
            line
        }
        require(supportedLocaleTags.isNotEmpty() && supportedLocaleTags.distinct().size == supportedLocaleTags.size) {
            "Expected non-empty unique BCP-47 tags in ${supportedLanguagesFile.asFile}"
        }
        val matchedFoldersByTag = supportedLocaleTags.associateWith { tag ->
            val candidates = when (tag) {
                "en" -> listOf("values")
                "id" -> listOf("values-in", "values-b+id")
                "he" -> listOf("values-iw", "values-b+he")
                else -> buildList {
                    val parts = tag.split('-')
                    if (parts.size == 1) {
                        add("values-$tag")
                        add("values-b+$tag")
                    } else {
                        if (parts.size == 2 && parts[1].length == 2 && parts[1].all(Char::isUpperCase)) {
                            add("values-${parts[0]}-r${parts[1]}")
                        }
                        add("values-b+${tag.replace('-', '+')}")
                    }
                }
            }
            val matches = candidates.filter { resDir.resolve("$it/strings.xml").isFile }
            require(matches.size == 1) {
                "Expected exactly 1 strings.xml catalog folder for '$tag' (candidates: ${candidates.joinToString()}), found ${matches.size}: ${matches.joinToString()}"
            }
            matches.single()
        }
        val expectedFolders = matchedFoldersByTag.values.toSet()
        require(expectedFolders.size == supportedLocaleTags.size) {
            "Catalog folder mapping must be one-to-one with supported-languages.txt"
        }
        val actualLocaleFolders = resDir.listFiles().orEmpty()
            .filter { it.isDirectory && it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
            .map { it.name }
            .toSet()
        val unmappedFolders = actualLocaleFolders - expectedFolders
        require(unmappedFolders.isEmpty()) {
            "Resource folders map to no tag in supported-languages.txt: ${unmappedFolders.sorted().joinToString()}"
        }
        // AGP passes localeFilters verbatim to `aapt2 link -c`, so derive each filter from the matched folder
        // (preserving `b+...` for multi-subtag qualifiers and legacy `in`/`iw` where those directories exist).
        localeFilters += supportedLocaleTags.map { tag ->
            val folder = matchedFoldersByTag.getValue(tag)
            if (folder == "values") {
                tag
            } else {
                val qualifier = folder.removePrefix("values-")
                if (qualifier.startsWith("b+") && '+' !in qualifier.removePrefix("b+")) {
                    qualifier.removePrefix("b+")
                } else {
                    qualifier
                }
            }
        }
    }

    bundle {
        language { enableSplit = false }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        // Build tools are pinned on purpose; these update checks are time-dependent.
        informational += setOf("AndroidGradlePluginVersion", "GradleDependency")
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.common)
    implementation(libs.firebase.installations)
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui.core)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp.core)
    debugImplementation(libs.compose.ui.tooling.core)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.compose.ui.test.junit4)
}

abstract class CombinedCoverageReport : JacocoReport() {
    @get:Internal
    abstract val compiledJars: ListProperty<RegularFile>

    @get:Internal
    abstract val compiledDirectories: ListProperty<Directory>
}

/**
 * Lists every application class that coverage is reported against with the SHA-256 of its bytes.
 * JaCoCo matches execution data to classes by a hash of their bytes, so device coverage recorded
 * by a CI shard can only be merged into another job's report when both digests are identical.
 */
abstract class CoverageClassDigest : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledJars: ListProperty<RegularFile>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compiledDirectories: ListProperty<Directory>

    @get:OutputFile
    abstract val digestFile: RegularFileProperty

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun write() {
        fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val lines = mutableListOf<String>()
        compiledDirectories.get().map { it.asFile }.filter { it.isDirectory }.forEach { root ->
            root.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach {
                lines += "${it.relativeTo(root).invariantSeparatorsPath} ${sha256(it.readBytes())}"
            }
        }
        compiledJars.get().map { it.asFile }.filter { it.isFile }.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.forEach {
                    lines += "${it.name} ${sha256(zip.getInputStream(it).use { input -> input.readBytes() })}"
                }
            }
        }
        check(lines.isNotEmpty()) { "No application classes found for the coverage digest." }
        digestFile.get().asFile.apply {
            parentFile.mkdirs()
            writeText(lines.sorted().joinToString(separator = "\n", postfix = "\n"))
        }
    }
}

// CI runs the device tests in sharded jobs and passes -Psnapper.prebuiltDeviceCoverage=true to the job
// that merges their downloaded execution data, so the report must not run the device tests itself.
val prebuiltDeviceCoverage = providers.gradleProperty("snapper.prebuiltDeviceCoverage")
    .map { it.toBooleanStrict() }.orElse(false).get()

androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        val digest = tasks.register<CoverageClassDigest>("debugCoverageClassDigest") {
            group = "verification"
            description = "Write the SHA-256 of every class that device and JVM coverage is reported against."
            digestFile.set(layout.buildDirectory.file("reports/coverage-class-digest/debug.txt"))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
            .use(digest)
            .toGet(ScopedArtifact.CLASSES, CoverageClassDigest::compiledJars, CoverageClassDigest::compiledDirectories)
        val report = tasks.register<CombinedCoverageReport>("combinedDebugCoverageReport") {
            group = "verification"
            description = "Combine JVM and device execution data against the original application classes."
            dependsOn("testDebugUnitTest")
            if (!prebuiltDeviceCoverage) dependsOn("connectedDebugAndroidTest")
            classDirectories.from(compiledJars, compiledDirectories)
            sourceDirectories.from(variant.sources.java?.all, variant.sources.kotlin?.all)
            val unitData = fileTree(layout.buildDirectory.dir("outputs/unit_test_code_coverage/debugUnitTest")) {
                include("**/*.exec")
            }
            val deviceData = fileTree(layout.buildDirectory.dir("outputs/code_coverage/debugAndroidTest/connected")) {
                include("**/*.ec")
            }
            executionData.from(unitData, deviceData)
            doFirst {
                check(!unitData.isEmpty) { "JVM coverage execution data is missing." }
                check(!deviceData.isEmpty) { "Device coverage execution data is missing." }
            }
            reports {
                xml.required.set(true)
                xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/combinedDebugCoverageReport/combinedDebugCoverageReport.xml"))
                html.required.set(true)
            }
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT)
            .use(report)
            .toGet(ScopedArtifact.CLASSES, CombinedCoverageReport::compiledJars, CombinedCoverageReport::compiledDirectories)
    }
}

tasks.register("writeSonarProperties") {
    group = "verification"
    description = "Provide Sonar with the actual compiled application and test classpaths."
    val mainKotlin = tasks.named<KotlinCompile>("compileDebugKotlin")
    val mainJava = tasks.named<JavaCompile>("compileDebugJavaWithJavac")
    val testKotlin = listOf("compileDebugUnitTestKotlin", "compileDebugAndroidTestKotlin")
        .map { tasks.named<KotlinCompile>(it) }
    val testJava = listOf("compileDebugUnitTestJavaWithJavac", "compileDebugAndroidTestJavaWithJavac")
        .map { tasks.named<JavaCompile>(it) }
    dependsOn(mainKotlin, mainJava, testKotlin, testJava)
    val output = layout.buildDirectory.file("sonar/sonar-project.properties")
    outputs.file(output)
    outputs.upToDateWhen { false }
    doLast {
        val properties = Properties()
        rootProject.file("sonar-project.properties").inputStream().use(properties::load)
        val mainLibraries = files(mainKotlin.get().libraries, mainJava.get().classpath,
            mainJava.get().options.bootstrapClasspath)
        val testLibraries = files(mainLibraries, testKotlin.map { it.get().libraries },
            testJava.map { it.get().classpath }, testJava.mapNotNull { it.get().options.bootstrapClasspath })
        val mainBinaries = files(mainKotlin.get().destinationDirectory, mainJava.get().destinationDirectory)
        val testBinaries = files(testKotlin.map { it.get().destinationDirectory },
            testJava.map { it.get().destinationDirectory })
        mapOf(
            "sonar.java.libraries" to mainLibraries,
            "sonar.java.test.libraries" to testLibraries,
            "sonar.java.binaries" to mainBinaries,
            "sonar.java.test.binaries" to testBinaries,
        ).forEach { (key, paths) ->
            val existingPaths = paths.files.filter { it.exists() }.sortedBy { it.absolutePath }
            check(existingPaths.isNotEmpty()) { "No compiled paths available for $key." }
            properties.setProperty(key, existingPaths.joinToString(",") { it.absolutePath })
        }
        output.get().asFile.apply {
            parentFile.mkdirs()
            outputStream().use { properties.store(it, "Resolved Android compile classpaths") }
        }
    }
}
