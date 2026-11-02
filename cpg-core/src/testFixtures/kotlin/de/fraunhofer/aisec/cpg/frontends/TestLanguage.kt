/*
 * Copyright (c) 2022, Fraunhofer AISEC. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 *                    $$$$$$\  $$$$$$$\   $$$$$$\
 *                   $$  __$$\ $$  __$$\ $$  __$$\
 *                   $$ /  \__|$$ |  $$ |$$ /  \__|
 *                   $$ |      $$$$$$$  |$$ |$$$$\
 *                   $$ |      $$  ____/ $$ |\_$$ |
 *                   $$ |  $$\ $$ |      $$ |  $$ |
 *                   \$$$$$   |$$ |      \$$$$$   |
 *                    \______/ \__|       \______/
 *
 */
package de.fraunhofer.aisec.cpg.frontends

import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.TranslationResult.Companion.DEFAULT_APPLICATION_NAME
import de.fraunhofer.aisec.cpg.graph.Component
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.declarations.ProblemDeclaration
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.inferPseudoLocations
import de.fraunhofer.aisec.cpg.graph.newTranslationUnit
import de.fraunhofer.aisec.cpg.graph.types.*
import de.fraunhofer.aisec.cpg.graph.unknownType
import de.fraunhofer.aisec.cpg.passes.executePassesSequentially
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import java.io.File
import kotlin.reflect.KClass
import kotlin.test.assertNotNull

/** This is a variant of the test language with [HasShortCircuitOperators]. */
open class TestLanguageWithShortCircuit() : TestLanguage(), HasShortCircuitOperators {
    override val conjunctiveOperators: List<String> = listOf("&&")
    override val disjunctiveOperators: List<String> = listOf("||")
}

/**
 * This is a variant of the test language with [HasFunctionOverloading] to simulate languages like
 * Java, in which the arguments of a call choose among functions with the same name.
 */
open class TestLanguageWithOverloading() : TestLanguage(), HasFunctionOverloading

/**
 * This is a variant of the test language with `::` as a [namespaceDelimiter] to simulate languages
 * like C++.
 */
open class TestLanguageWithColon() : TestLanguage() {
    override val namespaceDelimiter: String
        get() = "::"
}

/**
 * This is a test language that can be used for unit test, where we need a language but do not have
 * a specific one.
 */
open class TestLanguage : Language<TestLanguageFrontend>(), HasImplicitReceiver {
    override val fileExtensions: List<String> = listOf()
    override val frontend: KClass<out TestLanguageFrontend> = TestLanguageFrontend::class
    override val compoundAssignmentOperators =
        setOf("+=", "-=", "*=", "/=", "%=", "<<=", ">>=", "&=", "|=", "^=")

    override val builtInTypes: Map<String, Type> =
        mapOf(
            "boolean" to BooleanType("boolean", 1, this, NumericType.Modifier.SIGNED),
            "char" to IntegerType("char", 8, this, NumericType.Modifier.NOT_APPLICABLE),
            "byte" to IntegerType("byte", 8, this, NumericType.Modifier.SIGNED),
            "short" to IntegerType("short", 16, this, NumericType.Modifier.SIGNED),
            "int" to IntegerType("int", 32, this, NumericType.Modifier.SIGNED),
            "long" to IntegerType("long", 64, this, NumericType.Modifier.SIGNED),
            "float" to FloatingPointType("float", 32, this, NumericType.Modifier.SIGNED),
            "double" to FloatingPointType("double", 64, this, NumericType.Modifier.SIGNED),
            "string" to StringType("string", this),
        )
    override val receiverName: String
        get() = "this"
}

class ClassTestLanguage() : TestLanguage(), HasClasses, HasDefaultArguments

class StructTestLanguage() : TestLanguageWithColon(), HasStructs, HasClasses, HasDefaultArguments

/**
 * Creates a new [TestLanguageFrontend] with the given configuration [builder].
 *
 * Note: This requires that the user registers at least one [TestLanguage], but it gives him the
 * chance to configure a specific subclass of it, e.g., [TestLanguageWithColon].
 */
fun testFrontend(builder: (TranslationConfiguration.Builder) -> Unit): TestLanguageFrontend {
    var config = TranslationConfiguration.builder().also(builder).build()
    return testFrontend(config)
}

/**
 * Creates a new [TestLanguageFrontend] with the given [config].
 *
 * Note: This requires that the user registers at least one [TestLanguage], but it gives him the
 * chance to configure a specific subclass of it, e.g., [TestLanguageWithColon].
 */
fun testFrontend(config: TranslationConfiguration): TestLanguageFrontend {
    val ctx = TranslationContext(config)
    val language = ctx.availableLanguage<TestLanguage>()
    assertNotNull(language)
    return TestLanguageFrontend(ctx, language)
}

open class TestLanguageFrontend(
    ctx: TranslationContext = TranslationContext(TranslationConfiguration.builder().build()),
    language: Language<TestLanguageFrontend> = TestLanguage(),
) : LanguageFrontend<Any, Any>(ctx, language) {
    override fun parse(file: File): TranslationUnit {
        TODO("Not yet implemented")
    }

    override fun typeOf(type: Any): Type {
        // reserved for future use
        return unknownType()
    }

    override fun codeOf(astNode: Any): String? {
        TODO("Not yet implemented")
    }

    override fun locationOf(astNode: Any): PhysicalLocation? {
        TODO("Not yet implemented")
    }

    override fun setComment(node: Node, astNode: Any) {
        TODO("Not yet implemented")
    }
}

class TestHandler(frontend: TestLanguageFrontend) :
    Handler<Node, Any, TestLanguageFrontend>(::ProblemDeclaration, frontend)

/**
 * Creates a new [TranslationResult] with a single default [Component], runs the configured passes
 * on it, and infers pseudo-locations for any node that doesn't have a real one (e.g. nodes built
 * directly via node builders in a test, without a real parser). This is the harness used to build
 * ASTs directly for unit tests, without a real [LanguageFrontend.parse].
 */
fun LanguageFrontend<*, *>.translationResult(
    init: TranslationResult.() -> Unit
): TranslationResult {
    val node = TranslationResult(TranslationManager.builder().config(ctx.config).build(), ctx)
    val component = Component()
    component.name = Name(DEFAULT_APPLICATION_NAME)
    node.addComponent(component)
    init(node)

    executePassesSequentially(ctx, node, mutableSetOf())

    // Start pseudo location inference for the root node of translation, propagating to its
    // descendents.
    node.inferPseudoLocations()

    return node
}

/**
 * Convenience wrapper around [translationResult] for the common case of a test that builds a single
 * [TranslationUnit]. It creates the unit (named [name]), resets the
 * [de.fraunhofer.aisec.cpg.ScopeManager] to its global scope, runs [init] to populate it (with the
 * [LanguageFrontend] as receiver, so node builders bind their metadata correctly and `tu` is
 * available for `holder =` etc.), and finally registers the unit in the result's default
 * [Component].
 */
fun LanguageFrontend<*, *>.singleTranslationUnit(
    name: CharSequence = Node.EMPTY_NAME,
    init: LanguageFrontend<*, *>.(TranslationUnit) -> Unit,
): TranslationResult {
    val tu = newTranslationUnit(name)
    scopeManager.resetToGlobal(tu)
    init(tu)
    return translationResult { components.firstOrNull()?.translationUnits?.add(tu) }
}
