plugins {
    kotlin("jvm")
    `java-library`
}

val enableJavaFrontend = rootProject.extra["enableJavaFrontend"] as Boolean
val enableCXXFrontend = rootProject.extra["enableCXXFrontend"] as Boolean
val enableGoFrontend = rootProject.extra["enableGoFrontend"] as Boolean
val enablePythonFrontend = rootProject.extra["enablePythonFrontend"] as Boolean
val enableLLVMFrontend = rootProject.extra["enableLLVMFrontend"] as Boolean
val enableTypeScriptFrontend = rootProject.extra["enableTypeScriptFrontend"] as Boolean
val enableRubyFrontend = rootProject.extra["enableRubyFrontend"] as Boolean
val enableRustFrontend = rootProject.extra["enableRustFrontend"] as Boolean
val enableJVMFrontend = rootProject.extra["enableJVMFrontend"] as Boolean
val enableINIFrontend = rootProject.extra["enableINIFrontend"] as Boolean

dependencies {
    if (enableJavaFrontend) {
        implementation(project(":cpg-language-java"))
    }
    if (enableJVMFrontend) {
        implementation(project(":cpg-language-jvm"))
    }
    if (enableCXXFrontend) {
        implementation(project(":cpg-language-cxx"))
    }
    if (enableGoFrontend) {
        implementation(project(":cpg-language-go"))
    }
    if (enablePythonFrontend) {
        implementation(project(":cpg-language-python"))
    }
    if (enableLLVMFrontend) {
        implementation(project(":cpg-language-llvm"))
    }
    if (enableTypeScriptFrontend) {
        implementation(project(":cpg-language-typescript"))
    }
    if (enableRubyFrontend) {
        implementation(project(":cpg-language-ruby"))
    }
    if (enableRustFrontend) {
        implementation(project(":cpg-language-rust"))
    }
    if (enableINIFrontend) {
        implementation(project(":cpg-language-ini"))
    }
}
