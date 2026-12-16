import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.mavenPublish.base)
    alias(libs.plugins.mavenShadow)
    alias(libs.plugins.dokka)
}

dependencies {
    compileOnly(libs.kotlinCompiler)

    implementation(projects.annotations)
    shadow(projects.common){
        isTransitive = false
    }

    implementation(libs.bundles.jackson)
    implementation(libs.kotlinReflect)
    implementation(libs.moshi)
    implementation(libs.serialization)
    implementation(libs.serialization.json)
    implementation(libs.bundles.ktor)

    // Non-transitive, as in the shadow jar: `common` applies java-gradle-plugin, whose gradleApi()
    // file dependency would put Gradle's bundled (older) kotlin-stdlib ahead of the resolved one.
    testImplementation(projects.common) {
        isTransitive = false
    }
    testImplementation(libs.compilerTest)
    testImplementation(libs.kotlinCompiler)
    testImplementation(libs.bundles.ktor)
    testImplementation(libs.assertJ)
    testImplementation(platform(libs.junit))
    testImplementation(libs.junitJupiter)
}

tasks.test {
    useJUnitPlatform()
}

// kctfork 0.16+ (the Kotlin 2.5 compile-testing harness) is published for JVM 17+ only.
// Raise the JVM level for the test source set alone; the published plugin stays on JVM 11.
// Tests run on Gradle's own JVM, which Kotlin 2.5 already requires to be 17+.
val testJvmVersion = 17
listOf(configurations.testCompileClasspath, configurations.testRuntimeClasspath).forEach { config ->
    config.configure {
        attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, testJvmVersion)
    }
}
tasks.named<KotlinCompile>("compileTestKotlin") {
    compilerOptions.jvmTarget = JvmTarget.fromTarget(testJvmVersion.toString())
}
tasks.named<JavaCompile>("compileTestJava") {
    sourceCompatibility = testJvmVersion.toString()
    targetCompatibility = testJvmVersion.toString()
    javaCompiler = javaToolchains.compilerFor {
        languageVersion = JavaLanguageVersion.of(testJvmVersion)
    }
}

tasks.shadowJar {
    archiveClassifier.set("")
    mergeServiceFiles()
    configurations = listOf(project.configurations.shadow.get())
    dependencies {
        include(dependency(projects.common))
    }
}

mavenPublishing {
    configure(
        KotlinJvm(
            javadocJar = JavadocJar.Dokka("dokkaHtml"),
            sourcesJar = true
        )
    )
}
