rootProject.name = "cpg"

plugins {
    id("org.jetbrains.kotlinx.kover.aggregation") version "0.9.3"
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(":cpg-core")
include(":cpg-analysis")
include(":cpg-neo4j")
include(":cpg-falkordb")
include(":cpg-concepts")
include(":cpg-serialization")

include(":codyze")
include(":codyze-core")
include(":codyze-compliance")

// this code block also exists in the root build.gradle.kts
val enableJavaFrontend: Boolean by extra {
    val enableJavaFrontend: String? by settings
    enableJavaFrontend.toBoolean()
}
val enableCXXFrontend: Boolean by extra {
    val enableCXXFrontend: String? by settings
    enableCXXFrontend.toBoolean()
}
val enableGoFrontend: Boolean by extra {
    val enableGoFrontend: String? by settings
    enableGoFrontend.toBoolean()
}
val enablePythonFrontend: Boolean by extra {
    val enablePythonFrontend: String? by settings
    enablePythonFrontend.toBoolean()
}
val enableRustFrontend: Boolean by extra {
    val enableRustFrontend: String? by settings
    enableRustFrontend.toBoolean()
}
val enableLLVMFrontend: Boolean by extra {
    val enableLLVMFrontend: String? by settings
    enableLLVMFrontend.toBoolean()
}
val enableTypeScriptFrontend: Boolean by extra {
    val enableTypeScriptFrontend: String? by settings
    enableTypeScriptFrontend.toBoolean()
}
val enableRubyFrontend: Boolean by extra {
    val enableRubyFrontend: String? by settings
    enableRubyFrontend.toBoolean()
}
val enableJVMFrontend: Boolean by extra {
    val enableJVMFrontend: String? by settings
    enableJVMFrontend.toBoolean()
}
val enableINIFrontend: Boolean by extra {
    val enableINIFrontend: String? by settings
    enableINIFrontend.toBoolean()
}
val enableCodyzeConsole: Boolean by extra {
    val enableCodyzeConsole: String? by settings
    enableCodyzeConsole.toBoolean()
}
val enableAIModule: Boolean by extra {
    val enableAIModule: String? by settings
    // codyze-console has a hard, unconditional build dependency on cpg-ai, so codyze-console
    // being enabled always forces cpg-ai on too, even if enableAIModule=false is set explicitly -
    // an explicit false would otherwise just break the codyze-console build.
    val explicitlyEnabled = enableAIModule.toBoolean()
    if (!explicitlyEnabled && enableCodyzeConsole) {
        println("cpg-ai module auto-enabled because codyze-console is enabled")
    }
    explicitlyEnabled || enableCodyzeConsole
}

if (enableJavaFrontend) include(":cpg-language-java")
if (enableCXXFrontend) include(":cpg-language-cxx")
if (enableGoFrontend) include(":cpg-language-go")
if (enableLLVMFrontend) include(":cpg-language-llvm")
if (enablePythonFrontend) include(":cpg-language-python")
if (enableRustFrontend) include(":cpg-language-rust")
if (enableTypeScriptFrontend) include(":cpg-language-typescript")
if (enableRubyFrontend) include(":cpg-language-ruby")
if (enableJVMFrontend) include(":cpg-language-jvm")
if (enableINIFrontend) include(":cpg-language-ini")
if (enableAIModule) include(":cpg-ai")
if (enableCodyzeConsole) include(":codyze-console")


kover {
    enableCoverage()
    instrumentation {
        // Kotlin 2.5.0's PsiTokenUtils hard-casts KtNodeTypes fields to IElementType and breaks on
        // Kover's injected field. Can be removed again with Kotlin 2.5.1.
        excludedClasses.add("org.jetbrains.kotlin.*")
    }
}
