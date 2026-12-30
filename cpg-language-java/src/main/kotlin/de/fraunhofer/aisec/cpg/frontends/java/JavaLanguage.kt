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
package de.fraunhofer.aisec.cpg.frontends.java

import com.fasterxml.jackson.annotation.JsonIgnore
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.frontends.*
import de.fraunhofer.aisec.cpg.graph.Component
import de.fraunhofer.aisec.cpg.graph.Visibility
import de.fraunhofer.aisec.cpg.graph.declarations.Declaration
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Import
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.scopes.GlobalScope
import de.fraunhofer.aisec.cpg.graph.scopes.NamespaceScope
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.graph.types.*
import de.fraunhofer.aisec.cpg.helpers.CommonPath
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.persistence.DoNotPersist
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.reflect.KClass

/** The Java access modifier keywords, used to control member visibility. */
const val PUBLIC = "public"
const val PROTECTED = "protected"
const val PRIVATE = "private"

/** The Java `static` modifier, marking a class-level (rather than per-instance) member. */
const val STATIC = "static"

/** The Java language. */
open class JavaLanguage :
    Language<JavaLanguageFrontend>(),
    HasClasses,
    HasSuperClasses,
    HasGenerics,
    HasQualifier,
    HasUnknownType,
    HasShortCircuitOperators,
    HasFunctionOverloading,
    HasImplicitReceiver,
    HasVisibilityModifiers,
    HasImportsFromRecords {
    override val fileExtensions = listOf("java")
    override val namespaceDelimiter = "."
    @DoNotPersist
    override val frontend: KClass<out JavaLanguageFrontend> = JavaLanguageFrontend::class
    override val superClassKeyword = "super"

    /**
     * The JavaParser type solvers shared by all [JavaLanguageFrontend] instances of this language,
     * keyed by the source roots and jars they resolve against. Since a frontend is created per
     * file, sharing the solver lets JavaParser re-use its caches across files instead of parsing
     * every referenced file over and over again.
     *
     * JavaParser's solvers are not thread-safe, so they are only shared if the frontends run
     * sequentially (see [typeSolverFor]).
     */
    @DoNotPersist
    @JsonIgnore
    private val typeSolvers = ConcurrentHashMap<Pair<List<Path>, List<Path>>, CombinedTypeSolver>()

    /**
     * The source roots which [typeSolverFor] determined for the parsed files. Callers without a
     * parsed file, such as passes, use them to resolve against the same roots as the frontends.
     */
    @DoNotPersist @JsonIgnore private val fileSourceRoots = ConcurrentHashMap.newKeySet<File>()

    /**
     * Returns the JavaParser type solver for the [component] (by default, the current component of
     * [ctx]). It resolves against the JDK, the top-level of the component as well as the additional
     * source roots and jars of the [JavaFrontendConfiguration].
     *
     * If there is no top-level but only a single software component, it resolves against the common
     * path of the component's files and the source root that the package declaration of the parsed
     * [unit] implies. Without a [unit], the solver resolves against the source roots of all files
     * parsed so far.
     *
     * The solver is shared between all callers with the same source roots and jars, unless the
     * frontends run in parallel ([TranslationConfiguration.useParallelFrontends]): JavaParser's
     * solvers and their caches are not thread-safe, so each caller then gets its own solver.
     */
    internal fun typeSolverFor(
        ctx: TranslationContext,
        component: Component? = ctx.currentComponent,
        unit: CompilationUnit? = null,
    ): CombinedTypeSolver {
        val config = ctx.config
        val topLevel = component?.let { config.topLevels[it.name.localName] }
        val roots =
            when {
                topLevel != null -> listOf(topLevel)
                config.softwareComponents.size == 1 ->
                    singleComponentRoots(config.softwareComponents.values.single(), unit)
                else -> listOf()
            }
        if (roots.isEmpty()) {
            log.warn("Could not determine source root for {}", config.softwareComponents)
        }

        val frontendConfiguration =
            config.frontendConfigurations[JavaLanguageFrontend::class] as? JavaFrontendConfiguration
                ?: JavaFrontendConfiguration()
        // We sort the paths, so that components whose top-level is already part of the configured
        // source roots share the same type solver, regardless of the order
        val sourceRoots =
            (roots.map { it.toPath() } + frontendConfiguration.sourceRoots).distinct().sorted()
        val classpath = frontendConfiguration.classpath.distinct().sorted()

        if (config.useParallelFrontends) {
            return createTypeSolver(sourceRoots, classpath)
        }

        return typeSolvers.computeIfAbsent(sourceRoots to classpath) {
            log.info(
                "Creating type solver for {} source root(s) and {} jar(s)",
                sourceRoots.size,
                classpath.size,
            )
            createTypeSolver(sourceRoots, classpath)
        }
    }

    private fun singleComponentRoots(files: List<File>, unit: CompilationUnit?): List<File> {
        if (unit == null && fileSourceRoots.isNotEmpty()) {
            return fileSourceRoots.toList()
        }

        val commonPath = CommonPath.commonPath(files)
        // The common path can include part or all of the package directory, or be further up, e.g.,
        // above both "src/main/java" and "src/test/java". We therefore use the root of the package
        // in addition to it. Without a package declaration, this would only be the file's
        // directory.
        val packageRoot =
            try {
                unit
                    ?.takeIf { it.packageDeclaration.isPresent }
                    ?.storage
                    ?.orElse(null)
                    ?.sourceRoot
                    ?.toFile()
            } catch (_: RuntimeException) {
                // JavaParser throws when the directory does not match the declared package.
                null
            }
        val roots = listOfNotNull(commonPath, packageRoot).distinct()
        if (unit != null) {
            fileSourceRoots.addAll(roots)
        }
        return roots
    }

    private fun createTypeSolver(sourceRoots: List<Path>, classpath: List<Path>) =
        CombinedTypeSolver().apply {
            add(ReflectionTypeSolver())
            sourceRoots.forEach { add(JavaParserTypeSolver(it)) }
            classpath.forEach {
                try {
                    add(JarTypeSolver(it))
                } catch (e: IOException) {
                    log.warn("Could not add {} to the type solver: {}", it, e.message)
                }
            }
        }

    override val qualifiers = listOf("final", "volatile")
    override val unknownTypeString = listOf("var")
    override val conjunctiveOperators = listOf("&&")
    override val disjunctiveOperators = listOf("||")

    /**
     * All operators which perform and assignment and an operation using lhs and rhs. See
     * https://docs.oracle.com/javase/tutorial/java/nutsandbolts/operators.html
     */
    override val compoundAssignmentOperators =
        setOf("+=", "-=", "*=", "/=", "%=", "<<=", ">>=", ">>>=", "&=", "|=", "^=")

    /**
     * See
     * [Java Language Specification](https://docs.oracle.com/javase/specs/jls/se19/html/jls-4.html).
     */
    @DoNotPersist
    @JsonIgnore
    override val builtInTypes =
        mapOf(
            "void" to IncompleteType(language = this),
            // Boolean Types:
            // https://docs.oracle.com/javase/specs/jls/se19/html/jls-4.html#jls-4.2.5
            "boolean" to BooleanType("boolean", language = this),
            "Boolean" to BooleanType("java.lang.Boolean", language = this),
            "java.lang.Boolean" to BooleanType("java.lang.Boolean", language = this),

            // Integral Types:
            // https://docs.oracle.com/javase/specs/jls/se19/html/jls-4.html#jls-4.2.1
            "byte" to IntegerType("byte", 8, this, NumericType.Modifier.SIGNED),
            "char" to IntegerType("char", 16, this, NumericType.Modifier.UNSIGNED),
            "short" to IntegerType("short", 16, this, NumericType.Modifier.SIGNED),
            "int" to IntegerType("int", 32, this, NumericType.Modifier.SIGNED),
            "java.lang.Integer" to
                IntegerType("java.lang.Integer", 32, this, NumericType.Modifier.SIGNED),
            "long" to IntegerType("long", 64, this, NumericType.Modifier.SIGNED),

            // Floating-Point Types:
            // https://docs.oracle.com/javase/specs/jls/se19/html/jls-4.html#jls-4.2.3
            "float" to FloatingPointType("float", 32, this, NumericType.Modifier.SIGNED),
            "double" to FloatingPointType("double", 64, this, NumericType.Modifier.SIGNED),

            // String: https://docs.oracle.com/javase/specs/jls/se19/html/jls-4.html#jls-4.3.3
            "String" to StringType("java.lang.String", this),
            "java.lang.String" to StringType("java.lang.String", this),
        )

    /**
     * Applies Java's declaration modifiers to [declaration]. Java has genuine member access
     * control, so the access modifiers `public`/`protected`/`private` map onto the corresponding
     * [Visibility]. The `static` modifier marks a class-level (rather than per-instance) member
     * when it appears on a record member, including nested types, as well as a static import, which
     * imports from a record rather than from a package ([Declaration.isStatic]).
     *
     * The subtle case is Java's access-control *default*: a member or a (top-level or nested) type
     * without any of `public`/`protected`/`private` is package-private. Therefore, once all present
     * access modifiers have been mapped, a declaration whose visibility is still
     * [Visibility.UNKNOWN] and which appears in a record, namespace (package) or global scope is
     * mapped to [Visibility.PACKAGE] — but never a local, which never carries package visibility.
     */
    override fun applyModifiers(declaration: Declaration, scope: Scope?) {
        when {
            PUBLIC in declaration.modifiers -> declaration.visibility = Visibility.PUBLIC
            PROTECTED in declaration.modifiers -> declaration.visibility = Visibility.PROTECTED
            PRIVATE in declaration.modifiers -> declaration.visibility = Visibility.PRIVATE
        }

        if (STATIC in declaration.modifiers && (scope is RecordScope || declaration is Import)) {
            declaration.isStatic = true
        }

        if (
            declaration.visibility == Visibility.UNKNOWN &&
                (scope is RecordScope || scope is NamespaceScope || scope is GlobalScope)
        ) {
            declaration.visibility = Visibility.PACKAGE
        }
    }

    override fun propagateTypeOfBinaryOperation(
        operatorCode: String?,
        lhsType: Type,
        rhsType: Type,
        hint: BinaryOperator?,
    ): Type {
        return if (
            operatorCode == "+" &&
                (lhsType as? IntegerType)?.name?.localName?.equals("char") == true &&
                (rhsType as? IntegerType)?.name?.localName?.equals("char") == true
        ) {
            getSimpleTypeOf("int") ?: UnknownType.getUnknownType(this)
        } else super.propagateTypeOfBinaryOperation(operatorCode, lhsType, rhsType, hint)
    }

    override fun SymbolResolver.handleSuperExpression(
        memberExpression: MemberAccess,
        curClass: Record,
    ) = handleSuperExpressionHelper(memberExpression, curClass)

    /**
     * This function handles some specifics of the Java language when choosing a reference target
     * before invoking [Language.bestViableReferenceCandidate].
     */
    override fun bestViableReferenceCandidate(ref: Reference): Declaration? {
        // Java allows to have "ambiguous" symbol when importing static fields and methods.
        // Therefore, it can be that we both import a field and a method with the same name. We
        // therefore do some additional filtering of the candidates here, before handling it.
        if (ref.candidates.size > 1) {
            if (ref.resolutionHelper is Call) {
                ref.candidates = ref.candidates.filterTo(mutableSetOf()) { it is Function }
            } else {
                ref.candidates = ref.candidates.filterTo(mutableSetOf()) { it is Variable }
            }
        }

        return super.bestViableReferenceCandidate(ref)
    }

    override val startCharacter = '<'
    override val endCharacter = '>'
    override val receiverName: String
        get() = "this"
}
