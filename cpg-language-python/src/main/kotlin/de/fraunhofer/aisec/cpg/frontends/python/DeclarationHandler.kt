/*
 * Copyright (c) 2025, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.frontends.python

import de.fraunhofer.aisec.cpg.frontends.HasOperatorOverloading
import de.fraunhofer.aisec.cpg.frontends.isKnownOperatorName
import de.fraunhofer.aisec.cpg.frontends.python.PythonLanguage.Companion.IDENTIFIER_INIT
import de.fraunhofer.aisec.cpg.frontends.python.PythonLanguage.Companion.MODIFIER_CLASS_RECEIVER
import de.fraunhofer.aisec.cpg.frontends.python.PythonLanguage.Companion.MODIFIER_KEYWORD_ONLY_ARGUMENT
import de.fraunhofer.aisec.cpg.frontends.python.PythonLanguage.Companion.MODIFIER_POSITIONAL_ONLY_ARGUMENT
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.Annotation
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.expressions.MemberAccess
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.types.FunctionType.Companion.computeType
import de.fraunhofer.aisec.cpg.helpers.Util

/**
 * In Python, all definitions/declarations are statements. This class handles the parsing of
 * [Python.AST.Def] nodes to be represented as [Declaration] nodes in our CPG.
 *
 * For declarations encountered directly on a namespace and classes, we directly invoke the
 * [DeclarationHandler], for others, the [StatementHandler] will forward these statements to us.
 */
class DeclarationHandler(frontend: PythonLanguageFrontend) :
    PythonHandler<Declaration, Python.AST.Def>(::ProblemDeclaration, frontend) {
    override fun handleNode(node: Python.AST.Def): Declaration {
        return when (node) {
            is Python.AST.FunctionDef -> handleFunctionDef(node)
            is Python.AST.AsyncFunctionDef -> handleFunctionDef(node)
            is Python.AST.ClassDef -> handleClassDef(node)
        }
    }

    /**
     * Translates a Python [`ClassDef`](https://docs.python.org/3/library/ast.html#ast.ClassDef)
     * into an [Record].
     */
    private fun handleClassDef(stmt: Python.AST.ClassDef): Record {
        val cls = newRecord(stmt.name, "class", rawNode = stmt)
        stmt.bases.map { cls.superClasses.add(frontend.typeOf(it)) }

        frontend.scopeManager.enterScope(cls)

        stmt.keywords.forEach {
            cls.additionalProblems +=
                newProblemExpression(problem = "could not parse keyword $it in class", rawNode = it)
        }

        for (s in stmt.body) {
            when (s) {
                // In order to be as compatible as possible with existing languages, we try to add
                // declarations directly to the class
                is Python.AST.Def -> {
                    val decl = handle(s)
                    frontend.scopeManager.addDeclaration(decl)
                    cls.addDeclaration(decl)
                }
                // All other statements are added to the statements block of the class
                else -> cls.statements += frontend.statementHandler.handle(s)
            }
        }

        frontend.scopeManager.leaveScope(cls)

        return cls
    }

    /**
     * We have to consider multiple things when matching Python's FunctionDef to the CPG:
     * - A [Python.AST.FunctionDef] could be one of
     *     - a [Constructor] if it appears in a record and its [name] is `__init__`
     *     - a [Method] if it appears in a record, and it isn't a [Constructor]
     *     - a [Function] if neither of the above apply
     *
     * In case of a [Constructor] or[Method]: the first argument is the `receiver` (most often
     * called `self`).
     */
    private fun handleFunctionDef(s: Python.AST.NormalOrAsyncFunctionDef): Function {
        val recordDeclaration =
            (frontend.scopeManager.currentScope as? RecordScope)?.astNode as? Record
        val language = language
        val func =
            if (recordDeclaration != null) {
                if (s.name == IDENTIFIER_INIT) {
                    newConstructor(
                        name = s.name,
                        recordDeclaration = recordDeclaration,
                        rawNode = s,
                    )
                } else if (language is HasOperatorOverloading && s.name.isKnownOperatorName) {
                    val decl =
                        newOperator(
                            name = s.name,
                            recordDeclaration = recordDeclaration,
                            operatorCode = language.operatorCodeFor(s.name) ?: "",
                            rawNode = s,
                        )
                    if (decl.operatorCode == "") {
                        Util.warnWithFileLocation(
                            decl,
                            log,
                            "Could not find operator code for operator {}. This will most likely result in a failure",
                            s.name,
                        )
                    }
                    decl
                } else {
                    newMethod(
                        name = s.name,
                        recordDeclaration = recordDeclaration,
                        isStatic = false,
                        rawNode = s,
                    )
                }
            } else {
                newFunction(name = s.name, rawNode = s)
            }

        // Read decorators (translated into CPG "annotations") before entering the function's
        // scope: Python evaluates decorators in the *enclosing* scope, so a decorator name must
        // not resolve against the function's own parameters or locals. Reading them here (before
        // enterScope) also lets applyModifiers below see the annotations, e.g. to set isStatic for
        // @staticmethod.
        func.annotations += handleAnnotations(s)

        // Let the language turn the declaration's "modifiers" into semantics. For Python this
        // projects the PEP 8 naming convention onto the visibility of record members (methods,
        // constructors and operators); free functions keep the default [Visibility.UNKNOWN]. We
        // have not entered the scope of `func` yet, so the current scope is still the scope
        // surrounding the function, which is exactly what decides whether this is a member.
        language.applyModifiers(func, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(func)

        frontend.statementHandler.addAsyncWarning(s, func)

        // Handle return type and calculate function type
        if (func is Constructor) {
            // Return type of the constructor is always its record declaration type
            func.returnTypes = listOf(recordDeclaration?.toType() ?: unknownType())
        } else {
            func.returnTypes = listOf(frontend.typeOf(s.returns))
        }
        func.type = computeType(func)

        handleArguments(s.args, func, recordDeclaration)

        if (s.body.isNotEmpty()) {
            func.body = frontend.statementHandler.makeBlock(s.body, parentNode = s)
        }

        if (func is Constructor) {
            (func.body as? Block)?.let { block ->
                block.statements +=
                    newReturn().apply {
                        this.isImplicit = true
                        this.returnValue =
                            newReference("self").apply {
                                this.isImplicit = true
                                this.access = AccessValues.READ
                            }
                        this.codeAndLocationFrom(func)
                    }
            }
        }

        frontend.scopeManager.leaveScope(func)

        return func
    }

    /** Adds the arguments to [func] which might be located in a [recordDeclaration]. */
    private fun handleArguments(
        args: Python.AST.arguments,
        func: Function,
        recordDeclaration: Record?,
    ) {
        // We can merge posonlyargs and args because both are positional arguments. We do not
        // enforce that posonlyargs can ONLY be used in a positional style, whereas args can be used
        // both in positional and keyword style.
        var positionalArguments = args.posonlyargs + args.args

        // Handle receiver if it exists and if it is not a static method
        if (recordDeclaration != null && !hasDecorator(func, "staticmethod")) {
            handleReceiverArgument(positionalArguments, args, func, recordDeclaration)
            // Skip the receiver argument for further processing
            positionalArguments = positionalArguments.drop(1)
        }

        // Handle remaining arguments
        handlePositionalArguments(func, positionalArguments, args)

        args.vararg?.let { handleArgument(func, it, isPosOnly = false, isVariadic = true) }
        args.kwarg?.let { handleArgument(func, it, isPosOnly = false, isVariadic = true) }

        handleKeywordOnlyArguments(func, args)
    }

    /**
     * This function creates a [newParameter] for the argument, setting any modifiers (like
     * positional-only or keyword-only) and [defaultValue] if applicable.
     *
     * This also adds the [Parameter] to the [Function.parameters].
     */
    internal fun handleArgument(
        func: Function,
        node: Python.AST.arg,
        isPosOnly: Boolean = false,
        isVariadic: Boolean = false,
        isKwoOnly: Boolean = false,
        defaultValue: Expression? = null,
    ): Parameter {
        return newParameter(
            name = node.arg,
            type = dynamicType(),
            variadic = isVariadic,
            rawNode = node,
            holder = func,
        ) { arg ->
            arg.assignedTypes += frontend.typeOf(node.annotation)
            defaultValue?.let { arg.default = it }
            if (isPosOnly) {
                arg.modifiers += MODIFIER_POSITIONAL_ONLY_ARGUMENT
            }

            if (isKwoOnly) {
                arg.modifiers += MODIFIER_KEYWORD_ONLY_ARGUMENT
            }
        }
    }

    /**
     * This method retrieves the first argument of the [positionalArguments], which is typically the
     * receiver object.
     *
     * A receiver can also have a default value. However, this case is not handled and is therefore
     * passed with a problem expression.
     */
    private fun handleReceiverArgument(
        positionalArguments: List<Python.AST.arg>,
        args: Python.AST.arguments,
        result: Function,
        recordDeclaration: Record,
    ) {
        // first argument is the receiver
        val recvPythonNode = positionalArguments.firstOrNull()
        if (recvPythonNode == null) {
            result.additionalProblems += newProblemExpression("Expected a receiver", rawNode = args)
        } else {
            val tpe = recordDeclaration.toType()
            val recvNode =
                newVariable(
                    name = recvPythonNode.arg,
                    type = tpe,
                    implicitInitializerAllowed = false,
                    rawNode = recvPythonNode,
                )

            // If the number of defaults equals the number of positional arguments, the receiver has
            // a default value
            if (args.defaults.size == positionalArguments.size) {
                val defaultValue =
                    args.defaults.getOrNull(0)?.let { frontend.expressionHandler.handle(it) }
                defaultValue?.let {
                    result.additionalProblems +=
                        newProblemExpression("Receiver with default value", rawNode = args)
                }
            }
            // Add the receiver to the scope so that references to it can be resolved
            frontend.scopeManager.addDeclaration(recvNode)

            when (result) {
                is Constructor,
                is Method -> {
                    result.receiver = recvNode
                    // @classmethod binds the class itself as the receiver (Python descriptor
                    // protocol); tag it so the resolver can recognize `cls()` as a construction.
                    if (hasDecorator(result, "classmethod")) {
                        recvNode.modifiers += MODIFIER_CLASS_RECEIVER
                    }
                }
                else ->
                    result.additionalProblems +=
                        newProblemExpression(
                            problem =
                                "Expected a constructor or method declaration. Got something else.",
                            rawNode = result,
                        )
            }
        }
    }

    /**
     * This method extracts the [positionalArguments] including those that may have default values.
     *
     * In Python only the arguments with default values are stored in `args.defaults`.
     * https://docs.python.org/3/library/ast.html#ast.arguments
     *
     * For example: `def my_func(a, b=1, c=2): pass`
     *
     * In this case, `args.defaults` contains only the defaults for `b` and `c`, while `args.args`
     * includes all arguments (`a`, `b` and `c`). The number of arguments without defaults is
     * determined by subtracting the size of `args.defaults` from the total number of arguments.
     * This matches each default to its corresponding argument.
     *
     * From the Python docs: "If there are fewer defaults, they correspond to the last n arguments."
     */
    private fun handlePositionalArguments(
        func: Function,
        positionalArguments: List<Python.AST.arg>,
        args: Python.AST.arguments,
    ) {
        val nonDefaultArgsCount = positionalArguments.size - args.defaults.size

        for (idx in positionalArguments.indices) {
            val arg = positionalArguments[idx]
            val defaultIndex = idx - nonDefaultArgsCount
            val defaultValue =
                if (defaultIndex >= 0) {
                    args.defaults.getOrNull(defaultIndex)?.let {
                        frontend.expressionHandler.handle(it)
                    }
                } else {
                    null
                }
            handleArgument(
                func,
                arg,
                isPosOnly = arg in args.posonlyargs,
                defaultValue = defaultValue,
            )
        }
    }

    /**
     * This method extracts the keyword-only arguments from [args] and maps them to the
     * corresponding function parameters.
     */
    private fun handleKeywordOnlyArguments(func: Function, args: Python.AST.arguments) {
        for (idx in args.kwonlyargs.indices) {
            val arg = args.kwonlyargs[idx]
            val default = args.kw_defaults.getOrNull(idx)
            handleArgument(
                func,
                arg,
                isPosOnly = false,
                isKwoOnly = true,
                defaultValue = default?.let { frontend.expressionHandler.handle(it) },
            )
        }
    }

    internal fun handleAnnotations(
        node: Python.AST.NormalOrAsyncFunctionDef
    ): Collection<Annotation> {
        return handleDeclaratorList(node, node.decorator_list)
    }

    /**
     * Returns true if [func] has a decorator/annotation with the given [name] (e.g.
     * `staticmethod`).
     */
    internal fun hasDecorator(func: Function, name: String): Boolean =
        func.annotations.any { it.name.localName == name }

    fun handleDeclaratorList(
        node: Python.AST.WithLocation,
        decoratorList: List<Python.AST.BaseExpr>,
    ): List<Annotation> {
        val annotations = mutableListOf<Annotation>()
        for (decorator in decoratorList) {
            val annotation =
                when (decorator) {
                    is Python.AST.Name -> {
                        val parsedDecorator = frontend.expressionHandler.handle(decorator)
                        newAnnotation(name = parsedDecorator.name, rawNode = decorator)
                    }
                    is Python.AST.Attribute -> {
                        val parsedDecorator = frontend.expressionHandler.handle(decorator)
                        val name =
                            if (parsedDecorator is MemberAccess) {
                                parsedDecorator.base.name.fqn(parsedDecorator.name.localName)
                            } else {
                                parsedDecorator.name
                            }
                        newAnnotation(name = name, rawNode = decorator)
                    }
                    is Python.AST.Call -> {
                        val parsedDecorator = frontend.expressionHandler.handle(decorator.func)
                        val name =
                            if (parsedDecorator is MemberAccess) {
                                parsedDecorator.base.name.fqn(parsedDecorator.name.localName)
                            } else {
                                parsedDecorator.name
                            }
                        val annotation = newAnnotation(name = name, rawNode = decorator)
                        for (arg in decorator.args) {
                            val argParsed = frontend.expressionHandler.handle(arg)
                            annotation.members +=
                                newAnnotationMember(
                                    "annotationArg" + decorator.args.indexOf(arg), // TODO
                                    argParsed,
                                    rawNode = arg,
                                )
                        }
                        for (keyword in decorator.keywords) {
                            annotation.members +=
                                newAnnotationMember(
                                    name = keyword.arg,
                                    value = frontend.expressionHandler.handle(keyword.value),
                                    rawNode = keyword,
                                )
                        }
                        annotation
                    }
                    else -> {
                        Util.warnWithFileLocation(
                            frontend,
                            decorator,
                            log,
                            "Decorator is of type ${decorator::class}, cannot handle this (yet).",
                        )
                        continue
                    }
                }

            annotations += annotation
        }

        return annotations
    }
}
