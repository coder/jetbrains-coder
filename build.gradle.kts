import org.jetbrains.changelog.Changelog
import org.jetbrains.changelog.markdownToHTML
import org.jetbrains.intellij.platform.gradle.Constants.Configurations.Attributes.extracted
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

fun properties(key: String) = project.findProperty(key).toString()

plugins {
    // Java support
    id("java")
    // Groovy support
    id("groovy")
    // Kotlin support
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    // Gradle IntelliJ Platform Plugin
    id("org.jetbrains.intellij.platform") version "2.20.1"
    // Gradle Changelog Plugin
    id("org.jetbrains.changelog") version "2.5.0"
    // Gradle Qodana Plugin
    id("org.jetbrains.qodana") version "2026.3.2"
    // Gradle Kover Plugin
    id("org.jetbrains.kotlinx.kover") version "0.9.11"
    // Generate Moshi adapters.
    id("com.google.devtools.ksp") version "2.3.15"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // Gateway and IntelliJ IDEA 243 bundle Kotlin 2.0.21.
        languageVersion.set(KotlinVersion.KOTLIN_2_0)
    }
}

// Configure project's dependencies
repositories {
    mavenCentral()
    // IntelliJ Platform Gradle Plugin Repositories Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-repositories-extension.html
    intellijPlatform {
        defaultRepositories()
    }
}

/**
 * Selects the Gateway distribution for the current operating system.
 *
 * On Windows, [the plugin looks for a `windowsZip` entry](https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/2.20.1/src/main/kotlin/org/jetbrains/intellij/platform/gradle/models/ProductRelease.kt#L59-L93)
 * in JetBrains' release metadata. Gateway 2024.3.6 and 2025.1 lack that entry,
 * although JetBrains still hosts both ZIPs.
 *
 * TODO: Remove this workaround once all supported Gateway versions list windowsZip.
 */
fun resolveGatewayDistribution(
    version: String,
    local: (Provider<File>) -> Unit,
    gateway: (String) -> Unit,
) {
    if (!System.getProperty("os.name").startsWith("Windows")) {
        gateway(version)
        return
    }

    val zip = dependencies.create("${IntelliJPlatformType.Gateway.installer}:$version:win@zip")
    val archive = configurations.detachedConfiguration(zip)
    archive.attributes.attribute(extracted, true)
    local(archive.elements.map { it.single().asFile })
}

dependencies {
    implementation(platform("com.squareup.okhttp3:okhttp-bom:5.5.1"))
    implementation("com.squareup.okhttp3:okhttp")
    implementation("com.squareup.okhttp3:logging-interceptor")

    implementation("com.squareup.moshi:moshi:1.15.2")
    ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")

    implementation("com.squareup.retrofit2:retrofit:3.0.0")
    implementation("com.squareup.retrofit2:converter-moshi:3.0.0")

    implementation("org.zeroturnaround:zt-exec:1.13.0")

    testImplementation(kotlin("test"))
    // required by the unit tests
    testImplementation(kotlin("test-junit5"))
    testImplementation("io.mockk:mockk:1.14.13")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // required by IntelliJ test framework
    testImplementation("junit:junit:4.13.2")

    // IntelliJ Platform Gradle Plugin Dependencies Extension - read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin-dependencies-extension.html
    intellijPlatform {
        resolveGatewayDistribution(providers.gradleProperty("platformVersion").get(), ::local, ::gateway)

        // Plugin Dependencies. Uses `platformBundledPlugins` property from the gradle.properties file for bundled IntelliJ Platform plugins.
        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map { it.split(',') })

        // Plugin Dependencies. Uses `platformPlugins` property from the gradle.properties file for plugin from JetBrains Marketplace.
        plugins(providers.gradleProperty("platformPlugins").map { it.split(',') })

        pluginVerifier()
    }
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = true

    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        // Extract the <!-- Plugin description --> section from README.md and provide for the plugin's manifest
        description = providers.fileContents(layout.projectDirectory.file("README.md")).asText.map {
            val start = "<!-- Plugin description -->"
            val end = "<!-- Plugin description end -->"

            with(it.lines()) {
                if (!containsAll(listOf(start, end))) {
                    throw GradleException("Plugin description section not found in README.md:\n$start ... $end")
                }
                subList(indexOf(start) + 1, indexOf(end)).joinToString("\n").let(::markdownToHTML)
            }
        }

        val changelog = project.changelog // local variable for configuration cache compatibility
        // Get the latest available change notes from the changelog file
        changeNotes = providers.gradleProperty("pluginVersion").map { pluginVersion ->
            with(changelog) {
                renderItem(
                    (getOrNull(pluginVersion) ?: getUnreleased())
                        .withHeader(false)
                        .withEmptySections(false),
                    Changelog.OutputType.HTML,
                )
            }
        }

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    pluginVerification {
        ides {
            providers.gradleProperty("verifyVersions").get().split(',').map(String::trim).forEach { version ->
                resolveGatewayDistribution(version, ::local) { create(IntelliJPlatformType.Gateway, it) }
            }
            val ideaVersion = providers.gradleProperty("verifyIdeaVersion").orElse(providers.gradleProperty("platformVersion"))
            create(IntelliJPlatformType.IntellijIdea, ideaVersion)
        }
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        // The pluginVersion is based on the SemVer (https://semver.org) and supports pre-release labels, like 2.1.7-alpha.3
        // Specify pre-release label to publish the plugin in a custom Release Channel automatically. Read more:
        // https://plugins.jetbrains.com/docs/intellij/deployment.html#specifying-a-release-channel
        channels = providers.gradleProperty("pluginVersion")
            .map { listOf(it.substringAfter('-', "").substringBefore('.').ifEmpty { "default" }) }
    }
}

// Configure Gradle Changelog Plugin - read more: https://github.com/JetBrains/gradle-changelog-plugin
changelog {
    version.set(properties("pluginVersion"))
    groups.set(emptyList())
}

// Configure Gradle Kover Plugin - read more: https://github.com/Kotlin/kotlinx-kover#configuration
kover {
    reports {
        total {
            xml {
                onCheck = true
            }
        }
    }
}

qodana {
    cachePath.set(projectDir.resolve(".qodana").canonicalPath)
    resultsPath.set(layout.buildDirectory.dir("reports/inspections").map { it.asFile.canonicalPath })
}

tasks {
    qodanaScan {
        if (providers.environmentVariable("QODANA_SHOW_REPORT").orNull.toBoolean()) {
            arguments.add("--show-report")
        }
    }

    buildPlugin {
        archiveBaseName = providers.gradleProperty("artifactName").get()
        exclude { "coroutines" in it.name }
    }
    prepareSandbox {
        exclude { "coroutines" in it.name }
    }

    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }

    publishPlugin {
        dependsOn(patchChangelog)
    }

    test {
        useJUnitPlatform()
    }
}

intellijPlatformTesting {
    runIde {
        register("runIdeForUiTests") {
            task {
                jvmArgumentProviders += CommandLineArgumentProvider {
                    listOf(
                        "-Drobot-server.port=8082",
                        "-Dide.mac.message.dialogs.as.sheets=false",
                        "-Djb.privacy.policy.text=<!--999.999-->",
                        "-Djb.consents.confirmation.enabled=false",
                    )
                }
            }

            plugins {
                robotServerPlugin()
            }
        }
    }
}
