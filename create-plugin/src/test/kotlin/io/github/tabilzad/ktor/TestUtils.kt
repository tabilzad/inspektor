package io.github.tabilzad.ktor

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.addPreviousResultToClasspath
import io.github.tabilzad.ktor.output.OpenApiSpec
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import java.io.File
import java.io.FileNotFoundException
import java.io.PrintStream
import java.nio.file.Paths
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object TestUtils {
    fun loadSourceCodeFrom(fileName: String): String =
        this.javaClass.getResource("/sources/$fileName.kt")?.readText()
            ?: throw FileNotFoundException("$fileName does not exist")

    fun loadSourceAndExpected(fileName: String): Pair<String, String> =
        loadSourceCodeFrom(fileName) to loadExpectation("$fileName-expected")

    /**
     * Loads a multi-module test source file from resources.
     * @param fileName The source file name without extension (e.g., "UsersContributor")
     * @return The source code content
     */
    fun loadMultiModuleSource(fileName: String): String =
        // Path casing must match the resource directory exactly: lookups are case-sensitive
        // on Linux CI even though they happen to resolve on Windows/macOS dev machines.
        this.javaClass.getResource("/sources/multiModule/$fileName.kt")?.readText()
            ?: throw FileNotFoundException("Multi-module source $fileName does not exist")

    val loadNativeAnnotations by lazy {
        Paths.get("src/main/kotlin/io/github/tabilzad/ktor/annotations/Annotations.kt").toFile()
            ?: throw FileNotFoundException("annotations don't exist")
    }

    val loadRequests by lazy {
        this.javaClass.getResource("/sources/requests/RequestDataClasses.kt")
            ?: throw FileNotFoundException("annotations don't exist")
    }

    private fun loadExpectation(fileName: String): String =
        this.javaClass.getResource("/expected/$fileName.json")?.readText()
            ?: throw FileNotFoundException("$fileName does not exist")

    fun precompiledSourceOf(source: List<String>): List<SourceFile> = source.map { file ->
        val file = this.javaClass.getResource("/sources/precompiled/$file") ?: throw FileNotFoundException("file $file doesn't exist")
        SourceFile.kotlin(file.file, file.readText().trimMargin())
    }
}

fun String.removeTrailingNewLine(): String =
    if (endsWith(System.lineSeparator())) dropLast(System.lineSeparator().length) else this

/**
 * Resolves classpath file for a dependency.
 * @param dependency The dependency in format "artifact:version" (e.g., "ktor-server-core:3.3.0")
 */
fun classpathOf(dependency: String): File {
    // Read the test JVM's classpath directly: ClassGraph 5.x (pulled in by kctfork 0.16+)
    // no longer reports the system classpath from `classpathFiles`.
    val file =
        testRuntimeClasspath.firstOrNull { classpath ->
            dependenciesMatch(classpath, dependency)
        }
    Assertions.assertThat(file)
        .`as`("$dependency not found in test runtime. Check your build configuration.")
        .isNotNull
    return file!!
}

private val testRuntimeClasspath: List<File> by lazy {
    System.getProperty("java.class.path")
        .split(File.pathSeparator)
        .filter { it.isNotBlank() }
        .map(::File)
}

private fun sanitizeClassPathFileName(dep: String): String =
    buildList {
        var skip = false
        add(dep.first())
        dep.reduce { a, b ->
            if (a == '-' && b.isDigit()) skip = true
            if (!skip) add(b)
            b
        }
        if (skip) removeLast()
    }
        .joinToString("")
        .replace("-jvm.jar", "")
        .replace("-jvm", "")

private fun dependenciesMatch(classpath: File, dependency: String): Boolean {
    val dep = classpath.name
    val dependencyName = sanitizeClassPathFileName(dep)
    val testdep = dependency.substringBefore(":")
    return testdep == dependencyName
}

/**
 * Creates a PrintStream that filters kotlinc error prefixes for cleaner test output.
 */
fun createFilteredOutputStream(): java.io.PrintStream {
    return object : java.io.PrintStream(System.out) {
        private val kotlincErrorRegex = Regex("^e:")
        override fun write(buf: ByteArray, off: Int, len: Int) {
            val newLine = String(buf, off, len).run {
                replace(kotlincErrorRegex, "error found:")
            }.toByteArray()
            super.write(newLine, off, newLine.size)
        }
    }
}

/**
 * Standard dependencies used in compiler tests. Artifact names are resolved from the test
 * runtime classpath; the actual versions come from the version catalog (any version suffix
 * here would be ignored by dependenciesMatch).
 */
val testDependencies = arrayOf(
    "ktor-server-core",
    "ktor-resources",
    "ktor-server-resources",
    "ktor-utils",
    "ktor-server-netty",
    "ktor-http",
    "kotlinx-coroutines-core",
    "moshi",
    "kotlinx-serialization-core",
    "kotlinx-serialization-json",
    "annotations"
)

private val objectMapper by lazy { jacksonObjectMapper() }
fun File.parseSpec(): OpenApiSpec {
    return kotlin.runCatching { objectMapper.readValue<OpenApiSpec>(readText()) }.getOrElse {
        Assertions.fail("Could not parse the file ${it.message}")
    }
}

@OptIn(ExperimentalCompilerApi::class, ExperimentalEncodingApi::class)
@Suppress("LongMethod")
internal fun generateCompilerTest(
    testFile: File,
    testSubjectSource: String,
    config: PluginConfiguration = PluginConfiguration.createDefault(),
    precompiledSources: List<String> = emptyList(),
) {

    val testFilePath = testFile.path
    val clp = KtorDocsCommandLineProcessor()
    val compilationData = KotlinCompilation().apply {
        compilerPluginRegistrars = listOf(KtorMetaPluginRegistrar())
        commandLineProcessors = listOf(clp)
        classpaths = testDependencies.map { classpathOf(it) }
        kotlincArguments = emptyList()
        jvmTarget = "11"
        messageOutputStream =
            object : PrintStream(System.out) {

                private val kotlincErrorRegex = Regex("^e:")

                override fun write(buf: ByteArray, off: Int, len: Int) {
                    val newLine =
                        String(buf, off, len).run { replace(kotlincErrorRegex, "error found:") }.toByteArray()

                    super.write(newLine, off, newLine.size)
                }
            }
        pluginOptions = listOf(
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.isEnabled.optionName,
                "true"
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.requestSchema.optionName,
                "true"
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.formatOption.optionName,
                "json"
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.pathOption.optionName,
                testFilePath
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.hideTransientFields.optionName,
                config.hideTransients.toString()
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.hidePrivateAndInternalFields.optionName,
                config.hidePrivateFields.toString()
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.useKDocs.optionName,
                config.useKDocsForDescriptions.toString()
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.inferResponseSchemas.optionName,
                config.inferResponseSchemas.toString()
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.serverUrls.optionName,
                config.servers.joinToString("||")
            ),
            com.tschuchort.compiletesting.PluginOption(
                clp.pluginId,
                KtorDocsCommandLineProcessor.initConfig.optionName,
                Base64.encode(
                    Json.encodeToString(
                        config.initConfig.copy(
                            info = config.initConfig.info?.copy(description = "test")
                        )
                    ).toByteArray()
                )
            )
        )
    }

    val precompiled = if (precompiledSources.isNotEmpty()) {
        compilationData.apply {
            sources = TestUtils.precompiledSourceOf(precompiledSources)
        }
        compilationData.compile()
    } else {
        null
    }

    compilationData.apply {
        sources = loadBaseSources(testSubjectSource)
        if (precompiled != null) {
            addPreviousResultToClasspath(precompiled)
        }
    }
    compilationData.compile()
}

private fun loadBaseSources(source: String): List<SourceFile> {
    val requestsDefinitions = TestUtils.loadRequests
    return listOf(
        SourceFile.kotlin(requestsDefinitions.file, requestsDefinitions.readText().trimMargin()),
        SourceFile.kotlin("TestSubject.kt", source)
    )
}
