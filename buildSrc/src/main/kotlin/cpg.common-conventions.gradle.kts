import org.gradle.accessors.dm.LibrariesForLibs
import org.gradle.api.services.BuildServiceParameters.None
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("cpg.formatting-conventions")

    `java-library`
    `jvm-test-suite`
    jacoco
    signing
    kotlin("jvm")
    kotlin("plugin.serialization")

    // Restricts the native binaries pulled in by JavaCPP "-platform" artifacts (we use
    // org.bytedeco:llvm-platform in cpg-language-llvm) to the platforms in `javacppPlatform`,
    // which defaults to the host platform. Without it, every build resolves the natives for all
    // nine LLVM target platforms, ~2.2 GB. This only filters how *we* resolve the dependency; the
    // published POM still declares plain `llvm-platform`, so consumers keep getting every
    // platform unless they opt into the same filtering.
    id("org.bytedeco.gradle-javacpp-platform")
}

java {
    withSourcesJar()
}

//
// common repositories
//
repositories {
    mavenCentral()

    // Serves the SootUp fork (github.com/KuechA/SootUp) built on demand, under
    // com.github.KuechA.SootUp:sootup.* -- see the `sootup` version in
    // gradle/libs.versions.toml.
    maven { setUrl("https://jitpack.io") }
}

//
// common documentation, signing and publishing configuration
//
// this disables gradle's alternative to POM files, which cause problems when publishing on Maven
tasks.withType<GenerateModuleMetadata> {
    enabled = false
}

//
// common compilation configuration
//
// specify Java & Kotlin JVM version
kotlin {
    jvmToolchain(21)
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        freeCompilerArgs = listOf(
            "-opt-in=kotlin.RequiresOptIn",
            "-opt-in=kotlin.uuid.ExperimentalUuidApi",
            "-opt-in=kotlin.experimental.ExperimentalTypeInference",
        )
    }
}

// Configure our test suites
@Suppress("UnstableApiUsage")
testing {
    suites {
        // The default unit-test suite
        named<JvmTestSuite>("test") {
            useJUnitJupiter()
            targets {
                all {
                    testTask.configure {
                        maxHeapSize =
                            (project.findProperty("cpg.test.maxHeapSize") as String?) ?: "4048m"
                        // The test log4j2.xml files default to DEBUG, which is what you want while
                        // working on a test and tens of thousands of lines of noise in a CI log.
                        // -Pcpg.log.level raises it; the forked test JVM only sees it as a system
                        // property.
                        systemProperty(
                            "cpg.log.level",
                            (project.findProperty("cpg.log.level") as String?) ?: "DEBUG",
                        )
                        reports {
                            junitXml.apply {
                                isOutputPerTestCase = false
                            }
                        }
                    }
                }
            }
        }

        // Our integration tests
        register<JvmTestSuite>("integrationTest") {
            description = "Runs the integration tests"
            dependencies {
                implementation(project())
                implementation(testFixtures(project(":cpg-core")))
            }

            // For legacy reasons we also include the unit-test resources in the integration tests,
            // because some of them are shared
            sources {
                resources {
                    srcDirs("src/test/resources")
                }
            }

            targets {
                all {
                    testTask.configure {
                        maxHeapSize = "4048m"
                        // The test log4j2.xml files default to DEBUG, which is what you want while
                        // working on a test and tens of thousands of lines of noise in a CI log.
                        // -Pcpg.log.level raises it; the forked test JVM only sees it as a system
                        // property.
                        systemProperty(
                            "cpg.log.level",
                            (project.findProperty("cpg.log.level") as String?) ?: "DEBUG",
                        )
                    }
                }
            }
        }

        // Our performance tests
        register<JvmTestSuite>("performanceTest") {
            description = "Runs the performance tests"
            dependencies {
                implementation(project())
                implementation(testFixtures(project(":cpg-core")))
            }

            targets {
                all {
                    testTask.configure {
                        // do not parallelize tests within the task
                        maxParallelForks = 1
                        // make sure that several performance tests (e.g. in different frontends) also do NOT run in parallel
                        usesService(serialExecutionService)
                    }
                }
            }
        }
    }
}

// A build service that ensures serial execution of a group of tasks
abstract class SerialExecutionService : BuildService<None>
val serialExecutionService =
    gradle.sharedServices.registerIfAbsent("serialExecution", SerialExecutionService::class.java) {
        this.maxParallelUsages.set(1)
    }

// Common dependencies that we need for all modules
val libs = the<LibrariesForLibs>()  // necessary to be able to use the version catalog in buildSrc
dependencies {
    implementation(libs.apache.commons.lang3)
    implementation(libs.jackson)
}

//
// JaCoCo coverage configuration
//
// The default jacocoTestReport task only uses execution data from the "test" task. We extend it
// to also include the "integrationTest" execution data so that the coverage report reflects
// the real test coverage (many code paths are only exercised by integration tests with real
// language frontends, not by the unit tests with TestLanguage).
//
tasks.named<JacocoReport>("jacocoTestReport") {
    executionData.from(fileTree(layout.buildDirectory.dir("jacoco")).include("*.exec"))
    // Use a lazy provider so the dependency is set even though the integrationTest task is
    // registered lazily by the testing block above.
    tasks.matching { it.name == "integrationTest" }.configureEach {
        dependsOn(this)
    }
}

