/*
 * Copyright (c) 2019, Fraunhofer AISEC. All rights reserved.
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

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.ArrayCreationLevel
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter as JPParameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.expr.Expression as JPExpression
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ArrayType as JPArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.Type as JPType
import com.github.javaparser.ast.type.UnknownType as JPUnknownType
import com.github.javaparser.resolution.UnsolvedSymbolException
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic
import com.github.javaparser.resolution.types.ResolvedPrimitiveType
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade
import de.fraunhofer.aisec.cpg.frontends.Handler
import de.fraunhofer.aisec.cpg.frontends.HandlerInterface
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.types.FunctionType.Companion.computeType
import de.fraunhofer.aisec.cpg.graph.types.Type
import java.util.function.Supplier
import kotlin.jvm.optionals.getOrNull
import org.slf4j.LoggerFactory

class ExpressionHandler(lang: JavaLanguageFrontend) :
    Handler<Expression, JPExpression, JavaLanguageFrontend>(
        Supplier { ProblemExpression() },
        lang,
    ) {

    private fun handleLambdaExpr(expr: JPExpression): Expression {
        val lambdaExpr = expr.asLambdaExpr()
        val lambda = newLambda(rawNode = lambdaExpr)
        val anonymousFunction = newFunction("", rawNode = lambdaExpr)
        frontend.scopeManager.enterScope(anonymousFunction)
        for (parameter in lambdaExpr.parameters) {
            val resolvedType = frontend.getTypeAsGoodAsPossible(parameter.type)
            val param =
                newParameter(
                    parameter.nameAsString,
                    resolvedType,
                    parameter.isVarArgs,
                    holder = anonymousFunction,
                )
            frontend.processAnnotations(param, parameter)
        }

        // TODO: We cannot easily identify the signature of the lambda
        // val type = lambdaExpr.calculateResolvedType()
        val functionType = computeType(anonymousFunction)
        anonymousFunction.type = functionType
        anonymousFunction.body = frontend.statementHandler.handle(lambdaExpr.body)
        frontend.scopeManager.leaveScope(anonymousFunction)

        lambda.function = anonymousFunction

        return lambda
    }

    /**
     * Translates a method reference (e.g., `Foo::bar`, `obj::bar`, `Foo::new`) by desugaring it
     * into the equivalent lambda expression in the JavaParser AST and then handling that lambda:
     * - `Foo::staticMethod` becomes `(arg0, ...) -> Foo.staticMethod(arg0, ...)`
     * - `Foo::instanceMethod` becomes `(arg0, arg1, ...) -> arg0.instanceMethod(arg1, ...)`
     * - `expr::method` becomes `(arg0, ...) -> expr.method(arg0, ...)`
     * - `Foo::new` becomes `(arg0, ...) -> new Foo(arg0, ...)` (or `new Foo[arg0]` for arrays)
     *
     * The parameters are derived from the resolved method (or constructor) or, if that is not
     * possible, from the functional interface the method reference is converted to.
     */
    private fun handleMethodReferenceExpr(expr: JPExpression): Expression {
        val methodRef = expr.asMethodReferenceExpr()
        val scope = methodRef.scope
        val identifier = methodRef.identifier

        val resolved =
            try {
                methodRef.resolve()
            } catch (_: Exception) {
                null
            }
        val functionalArity =
            targetTypeOf(methodRef)?.let {
                try {
                    FunctionalInterfaceLogic.getFunctionalMethod(it)
                        .map { m -> m.noParams }
                        .getOrNull()
                } catch (_: Exception) {
                    null
                }
            }

        // JavaParser always parses the scope of `a.b::c` as a type, even if it is an expression,
        // so we need to check whether it really is a type.
        val scopeType = (scope as? TypeExpr)?.type
        val isTypeScope = scopeType != null && isType(scopeType)
        val args = { from: Int, count: Int ->
            NodeList<JPExpression>((from until from + count).map { NameExpr("arg$it") })
        }

        // The parameter types of the resolved method, so that the calls in our lambda match its
        // signature. If we cannot resolve the method, we fall back to the functional interface.
        val resolvedTypes =
            resolved?.let {
                (0 until it.numberOfParams).map { i -> astTypeOf(it.getParam(i).type) }
            }
        val fallbackTypes = List(functionalArity ?: 0) { JPUnknownType() }

        val (parameterTypes, body) =
            when {
                identifier == "new" && scopeType is JPArrayType -> {
                    listOf(PrimitiveType.intType()) to
                        ArrayCreationExpr(
                            scopeType.elementType.clone(),
                            NodeList(ArrayCreationLevel(NameExpr("arg0"))),
                            null,
                        )
                }
                identifier == "new" && scopeType is ClassOrInterfaceType -> {
                    // JavaParser cannot resolve constructor references, so we look up the
                    // constructor ourselves
                    val types =
                        constructorParameterTypes(scopeType, functionalArity) ?: fallbackTypes
                    types to ObjectCreationExpr(null, scopeType.clone(), args(0, types.size))
                }
                isTypeScope && resolvedTypes != null && resolved?.isStatic == false -> {
                    // An unbound receiver, the first parameter is the object to call the method on
                    listOf(scopeType.clone()) + resolvedTypes to
                        MethodCallExpr(NameExpr("arg0"), identifier, args(1, resolvedTypes.size))
                }
                isTypeScope -> {
                    val types = resolvedTypes ?: fallbackTypes
                    val typeName =
                        (scopeType as? ClassOrInterfaceType)?.nameWithScope ?: scopeType.toString()
                    types to
                        MethodCallExpr(
                            StaticJavaParser.parseExpression(typeName),
                            identifier,
                            args(0, types.size),
                        )
                }
                else -> {
                    // A bound receiver, the scope is an expression (e.g., `this` or a variable)
                    val receiver =
                        if (scope is TypeExpr) StaticJavaParser.parseExpression(scope.toString())
                        else scope.clone()
                    val types = resolvedTypes ?: fallbackTypes
                    types to MethodCallExpr(receiver, identifier, args(0, types.size))
                }
            }

        val parameters =
            NodeList(parameterTypes.mapIndexed { i, type -> JPParameter(type, "arg$i") })
        val lambdaExpr = LambdaExpr(parameters, body)

        // Our synthetic nodes should point to the location of the original method reference
        lambdaExpr.walk { it.setRange(methodRef.range.getOrNull()) }
        methodRef.tokenRange.ifPresent { lambdaExpr.setTokenRange(it) }

        // Replace the method reference in the AST, so that symbol resolution in the lambda works
        methodRef.replace(lambdaExpr)

        return handleLambdaExpr(lambdaExpr)
    }

    /**
     * The functional interface type that [methodRef] is converted to. JavaParser can only infer it
     * if the method reference is an argument of a call, so for other positions we take it from the
     * context: the declared type of a variable, the target of an assignment, or the return type of
     * the enclosing method.
     */
    private fun targetTypeOf(methodRef: MethodReferenceExpr): ResolvedType? {
        try {
            return methodRef.calculateResolvedType()
        } catch (_: Exception) {
            // Not an argument of a call, see below
        }

        return try {
            when (val parent = methodRef.parentNode.getOrNull()) {
                is VariableDeclarator -> parent.type.resolve()
                is AssignExpr -> parent.target.calculateResolvedType()
                is ReturnStmt ->
                    parent.findAncestor(MethodDeclaration::class.java).getOrNull()?.type?.resolve()
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * The parameter types of the constructor that `Foo::new` refers to, if there is exactly one
     * constructor of [type] with [arity] parameters (or exactly one constructor at all, if the
     * arity is unknown).
     */
    private fun constructorParameterTypes(type: ClassOrInterfaceType, arity: Int?): List<JPType>? {
        return try {
            val declaration =
                type.resolve().asReferenceType().typeDeclaration.getOrNull() ?: return null
            val constructor =
                declaration.constructors
                    .filter { arity == null || it.numberOfParams == arity }
                    .singleOrNull() ?: return null
            (0 until constructor.numberOfParams).map { astTypeOf(constructor.getParam(it).type) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Converts a [ResolvedType] back into a JavaParser AST type, so that we can use it for the
     * parameters of a synthetic lambda. Type variables and wildcards cannot be expressed outside of
     * their declaration, so we leave them unknown.
     */
    private fun astTypeOf(type: ResolvedType): JPType {
        if (type.isTypeVariable || type.isWildcard) {
            return JPUnknownType()
        }

        return try {
            StaticJavaParser.parseType(type.describe())
        } catch (_: Exception) {
            JPUnknownType()
        }
    }

    /** Checks whether [type], which is the scope of a method reference, really is a type. */
    private fun isType(type: JPType): Boolean {
        if (type !is ClassOrInterfaceType) {
            return true
        }

        return try {
            type.resolve()
            true
        } catch (_: Exception) {
            // If we cannot resolve it, we fall back to the naming conventions of Java
            type.nameAsString.firstOrNull()?.isUpperCase() == true
        }
    }

    private fun handleCastExpr(expr: JPExpression): Expression {
        val castExpr = expr.asCastExpr()
        return newCast(rawNode = expr) { castExpression ->
            castExpression.expression =
                handle(castExpr.expression) ?: newProblemExpression("could not parse expression")
            castExpression.setCastOperator(2)
            castExpression.castType = frontend.getTypeAsGoodAsPossible(castExpr.type)
            if (castExpr.type.isPrimitiveType) {
                // Set Type based on the Casting type as it will result in a conversion for
                // primitive types
                castExpression.type = frontend.typeOf(castExpr.type.resolve().asPrimitive())
            } else {
                // Get Runtime type from cast expression for complex types;
                // castExpression.expression.registerTypeListener(castExpression)
            }
        }
    }

    /**
     * Creates a new [ArrayConstruction], which is usually used as an initializer of a [Variable].
     *
     * @param expr the expression
     * @return the [ArrayConstruction]
     */
    private fun handleArrayCreationExpr(expr: JPExpression): Expression {
        val arrayCreationExpr = expr as ArrayCreationExpr

        // in Java, an array creation expression either specifies an initializer or dimensions
        return newArrayConstruction(rawNode = expr) { creationExpression ->
            // parse initializer, if present
            arrayCreationExpr.initializer.ifPresent {
                creationExpression.initializer = handle(it) as? InitializerList
            }

            // dimensions are only present if you specify them explicitly, such as new int[1]
            for (lvl in arrayCreationExpr.levels) {
                lvl.dimension.ifPresent { handle(it)?.let { creationExpression.addDimension(it) } }
            }
        }
    }

    private fun handleArrayInitializerExpr(expr: JPExpression): Expression {
        val arrayInitializerExpr = expr as ArrayInitializerExpr

        // We need to go back to the parent to get the array type
        val arrayType =
            when (val parent = expr.parentNode.getOrNull()) {
                is ArrayCreationExpr -> frontend.typeOf(parent.elementType).array()
                is VariableDeclarator -> frontend.typeOf(parent.type)
                else -> unknownType()
            }

        // ArrayInitializerExpressions are converted into InitializerLists to reduce the
        // syntactic distance a CPP and JAVA CPG
        return newInitializerList(arrayType, rawNode = expr) { initList ->
            initList.initializers =
                arrayInitializerExpr.values
                    .map { handle(it) }
                    .map { Expression::class.java.cast(it) }
                    .toMutableList()
        }
    }

    private fun handleArrayAccessExpr(expr: JPExpression): Subscription {
        val arrayAccessExpr = expr as ArrayAccessExpr
        val arraySubsExpression = newSubscription(rawNode = expr)
        handle(arrayAccessExpr.name)?.let { arraySubsExpression.arrayExpression = it }

        handle(arrayAccessExpr.index)?.let { arraySubsExpression.subscriptExpression = it }

        return arraySubsExpression
    }

    private fun handleEnclosedExpression(expr: JPExpression): Expression? {
        return handle((expr as EnclosedExpr).inner)
    }

    private fun handleConditional(expr: JPExpression): Conditional {
        val conditionalExpr = expr.asConditionalExpr()
        val superType = resolveExpressionType(conditionalExpr)
        val condition =
            handle(conditionalExpr.condition) ?: newProblemExpression("Could not parse condition")
        val thenExpr = handle(conditionalExpr.thenExpr)
        val elseExpr = handle(conditionalExpr.elseExpr)
        return newConditional(condition, thenExpr, elseExpr, superType)
    }

    private fun resolveExpressionType(expr: JPExpression): Type =
        try {
            frontend.typeOf(expr.calculateResolvedType())
        } catch (e: RuntimeException) {
            val s = frontend.recoverTypeFromUnsolvedException(e)
            if (s != null) {
                this.objectType(s)
            } else {
                unknownType()
            }
        } catch (e: NoClassDefFoundError) {
            val s = frontend.recoverTypeFromUnsolvedException(e)
            if (s != null) {
                this.objectType(s)
            } else {
                unknownType()
            }
        }

    private fun handleAssignmentExpression(expr: JPExpression): Assign {
        val assignExpr = expr.asAssignExpr()

        // first, handle the target. this is the first argument of the operator call
        val lhs = handle(assignExpr.target) ?: newProblemExpression("could not parse lhs")

        // second, handle the value. this is the second argument of the operator call
        val rhs = handle(assignExpr.value) ?: newProblemExpression("could not parse lhs")
        return newAssign(
            assignExpr.operator.asString(),
            listOf(lhs),
            listOf(rhs),
            rawNode = assignExpr,
        )
    }

    // Not sure how to handle this exactly yet
    private fun handleVariableExpr(expr: JPExpression): DeclarationStatement {
        val variableDeclarationExpr = expr.asVariableDeclarationExpr()
        val declarationStatement = newDeclarationStatement(rawNode = expr)
        for (variable in variableDeclarationExpr.variables) {
            val declaration =
                frontend.declarationHandler.handleVariableDeclarator(
                    variable,
                    holder = declarationStatement,
                )
            frontend.processAnnotations(declaration, variableDeclarationExpr)
        }
        return declarationStatement
    }

    /**
     * Translates a Java
     * [field access expression](https://docs.oracle.com/javase/specs/jls/se23/html/jls-15.html#jls-15.11)
     * into a [MemberAccess], or into a [Reference] with a fully qualified name if it accesses a
     * static field (or enum constant) through the name of its type.
     */
    private fun handleFieldAccessExpression(fieldAccessExpr: FieldAccessExpr): Expression {
        // If the scope is the name of a type (e.g., `Errors` in `Errors.NOT_ALLOWED`), this is an
        // access to a static field (or an enum constant). We model this as a reference with the
        // fully qualified name of the field, so that we do not mistake the type for a field of the
        // current class.
        val symbol =
            try {
                fieldAccessExpr.resolve()
            } catch (ex: RuntimeException) {
                log.debug("Could not resolve field access {}: {}", fieldAccessExpr, ex.message)
                null
            } catch (ex: NoClassDefFoundError) {
                // JavaParser throws this (an Error) if the classpath is incomplete
                log.debug("Could not resolve field access {}: {}", fieldAccessExpr, ex.message)
                null
            }
        val declaringType =
            when {
                symbol == null -> null
                symbol.isField ->
                    symbol.asField().takeIf { it.isStatic }?.declaringType()?.qualifiedName
                symbol.isEnumConstant -> symbol.type.describe()
                else -> null
            }
        if (symbol == null || declaringType != null) {
            val typeName = staticScopeType(fieldAccessExpr.scope, declaringType)
            if (typeName != null) {
                return newReference(
                        parseName(typeName).fqn(fieldAccessExpr.nameAsString),
                        type = symbol?.let { frontend.typeOf(it.type) } ?: unknownType(),
                        rawNode = fieldAccessExpr,
                    )
                    .apply { isStaticAccess = true }
            }
        }

        var baseType = unknownType()
        var fieldType = unknownType()

        // We can "try" to resolve the field using JavaParser's logic. The main reason we WANT to do
        // this is to get information about system types, as long as we are not fully doing that on
        // our own.
        try {
            // The type of the scope is only needed to detect the length of an array
            var scopeType: ResolvedType? =
                if (fieldAccessExpr.nameAsString == "length") {
                    JavaParserFacade.get(frontend.nativeTypeResolver).getType(fieldAccessExpr.scope)
                } else {
                    null
                }

            if (scopeType?.isConstraint == true) {
                scopeType = scopeType.asConstraintType().bound
            }

            if (scopeType?.isArray == true) {
                fieldType = frontend.typeOf(ResolvedPrimitiveType.INT)
                baseType = frontend.typeOf(scopeType.asArrayType().componentType)
            } else if (symbol != null) {
                // Reuse the symbol resolved above instead of resolving a second time
                fieldType = frontend.typeOf(symbol.type)

                if (symbol.isField) {
                    baseType = objectType(symbol.asField().declaringType().qualifiedName)
                }
            }
        } catch (ex: RuntimeException) {
            // Besides unresolved symbols, JavaParser can fail with various exceptions, e.g. while
            // inferring the parameter types of a lambda in a constructor argument
            log.debug(
                "Could not resolve types for field access {}: {}",
                fieldAccessExpr,
                ex.message,
            )
        } catch (ex: NoClassDefFoundError) {
            // JavaParser throws this (an Error) if the classpath is incomplete
            log.debug(
                "Could not resolve types for field access {}: {}",
                fieldAccessExpr,
                ex.message,
            )
        }

        var base = handle(fieldAccessExpr.scope) as Expression
        base.type = baseType

        return newMemberAccess(
            fieldAccessExpr.name.identifier,
            base,
            fieldType,
            operatorCode = ".",
            rawNode = fieldAccessExpr,
        )
    }

    private fun handleLiteralExpression(expr: JPExpression): Literal<*>? {
        return when (val literalExpr = expr.asLiteralExpr()) {
            is IntegerLiteralExpr ->
                newLiteral(
                    literalExpr.asIntegerLiteralExpr().asNumber(),
                    this.primitiveType("int"),
                    rawNode = expr,
                )
            is StringLiteralExpr ->
                newLiteral(
                    literalExpr.asStringLiteralExpr().asString(),
                    this.primitiveType("java.lang.String"),
                    rawNode = expr,
                )
            is BooleanLiteralExpr ->
                newLiteral(
                    literalExpr.asBooleanLiteralExpr().value,
                    this.primitiveType("boolean"),
                    rawNode = expr,
                )
            is CharLiteralExpr ->
                newLiteral(
                    literalExpr.asCharLiteralExpr().asChar(),
                    this.primitiveType("char"),
                    rawNode = expr,
                )
            is DoubleLiteralExpr ->
                newLiteral(
                    literalExpr.asDoubleLiteralExpr().asDouble(),
                    if (literalExpr.value.endsWith("f", true)) this.primitiveType("float")
                    else this.primitiveType("double"),
                    rawNode = expr,
                )
            is LongLiteralExpr ->
                newLiteral(
                    literalExpr.asLongLiteralExpr().asNumber(),
                    this.primitiveType("long"),
                    rawNode = expr,
                )
            is NullLiteralExpr -> newLiteral(null, this.objectType("null"), rawNode = expr)
            else -> null
        }
    }

    private fun handleClassExpression(expr: JPExpression): Reference {
        val classExpr = expr.asClassExpr()
        val type = frontend.typeOf(classExpr.type)
        val thisExpression =
            newReference(
                classExpr.toString().substring(classExpr.toString().lastIndexOf('.') + 1),
                type,
                rawNode = expr,
            )
        thisExpression.isStaticAccess = true
        return thisExpression
    }

    private fun handleThisExpression(expr: JPExpression): Reference {
        val thisExpr = expr.asThisExpr()
        val qualifiedName = frontend.scopeManager.currentRecord?.name.toString()
        var type = this.objectType(qualifiedName)
        var name = thisExpr.toString()

        // If the typeName is specified, then this a "qualified this" and we need to handle it
        // carefully. Basically, we are simulating the behaviour of the java compiler, in which the
        // qualified this refers to a hidden field called "this$n", where n is the n'th enclosing
        // outer
        // class. Since we do not want to count, we replace the number with the simple class name.
        val typeName = thisExpr.typeName
        if (typeName.isPresent) {
            name = "this$" + typeName.get().identifier
            type = unknownType() // will be filled later by the symbol resolver
        }
        val thisExpression = newReference(name, type, rawNode = expr)
        return thisExpression
    }

    private fun handleSuperExpression(expr: JPExpression): Reference {
        // The actual type is hard to determine at this point, as we may not have full information
        // about the inheritance structure. Thus, we delay the resolving to the variable resolving
        // process
        val superExpression = newReference(expr.toString(), unknownType(), rawNode = expr)
        return superExpression
    }

    /**
     * Translates a Java
     * [expression name](https://docs.oracle.com/javase/specs/jls/se23/html/jls-6.html#jls-ExpressionName)
     * into an [Expression].
     *
     * Since a name can be a multitude of different things the result can either be a [Reference] or
     * a [MemberAccess].
     */
    private fun handleNameExpression(nameExpr: NameExpr): Expression? {
        // Try to resolve it. We will remove this in a future where we do not rely on the
        // javaparser symbols anymore. This is mainly needed to resolve implicit "this.field" access
        // as well as access to static fields of other classes - which we could resolve once we
        // fully leverage the import system in the Java frontend.
        try {
            val symbol = nameExpr.resolve()
            if (symbol.isField) {
                val field = symbol.asField()
                if (field.isStatic) {
                    // A static field (e.g., of the current class or from a static import) is a
                    // static reference with the fully qualified name of the field
                    val typeName = field.declaringType().qualifiedName
                    return newReference(
                            parseName(typeName).fqn(field.name),
                            type = frontend.typeOf(field.type),
                            rawNode = nameExpr,
                        )
                        .apply { isStaticAccess = true }
                }

                // handle it as a field expression
                return handle(field.toFieldAccessExpr(nameExpr))
            }
        } catch (_: UnsolvedSymbolException) {}

        val name = this.parseName(nameExpr.nameAsString)
        return newReference(name, rawNode = nameExpr)
    }

    private fun handleInstanceOfExpression(expr: JPExpression): BinaryOperator {
        val binaryExpr = expr.asInstanceOfExpr()
        return newBinaryOperator("instanceof", rawNode = binaryExpr) { binaryOperator ->
            // first, handle the target. this is the first argument of the operator call
            binaryOperator.lhs =
                handle(binaryExpr.expression) ?: newProblemExpression("could not parse lhs")

            // second, handle the value. this is the second argument of the operator call
            binaryOperator.rhs =
                newLiteral(
                    frontend.getTypeAsGoodAsPossible(binaryExpr.type).typeName,
                    this.objectType("class"),
                    rawNode = binaryExpr,
                )
        }
    }

    private fun handleUnaryExpression(expr: JPExpression): UnaryOperator {
        val unaryExpr = expr.asUnaryExpr()
        return newUnaryOperator(
            unaryExpr.operator.asString(),
            unaryExpr.isPostfix,
            unaryExpr.isPrefix,
            rawNode = unaryExpr,
        ) { unaryOperator ->
            // handle the 'inner' expression, which is affected by the unary expression
            unaryOperator.input =
                handle(unaryExpr.expression) ?: newProblemExpression("could not parse input")
        }
    }

    private fun handleBinaryExpression(expr: JPExpression): BinaryOperator {
        val binaryExpr = expr.asBinaryExpr()
        return newBinaryOperator(binaryExpr.operator.asString(), rawNode = binaryExpr) {
            binaryOperator ->
            // first, handle the target. this is the first argument of the operator call
            binaryOperator.lhs =
                handle(binaryExpr.left) ?: newProblemExpression("could not parse lhs")

            // second, handle the value. this is the second argument of the operator call
            binaryOperator.rhs =
                handle(binaryExpr.right) ?: newProblemExpression("could not parse rhs")
        }
    }

    private fun handleMethodCall(expr: JPExpression): Call {
        val methodCallExpr = expr.asMethodCallExpr()
        val callExpression: Call
        val o = methodCallExpr.scope
        val qualifiedName = frontend.getQualifiedMethodNameAsGoodAsPossible(methodCallExpr)
        var name = qualifiedName
        if (name.contains(".")) {
            name = name.substring(name.lastIndexOf('.') + 1)
        }
        var typeString: String? = null
        var isStatic = false
        var resolved: ResolvedMethodDeclaration? = null
        try {
            // try resolving the method to learn more about it
            resolved = methodCallExpr.resolve()
            isStatic = resolved.isStatic
            typeString = resolved.returnType.describe()
        } catch (ignored: NoClassDefFoundError) {
            // Unfortunately, JavaParser also throws a simple RuntimeException instead of an
            // UnsolvedSymbolException within resolve() if it fails to resolve it under certain
            // circumstances, we catch all that and continue on our own
            log.debug("Could not resolve method {}", methodCallExpr)
        } catch (ignored: RuntimeException) {
            log.debug("Could not resolve method {}", methodCallExpr)
        }

        // Or if the base is a reference to an import
        if (frontend.getQualifiedNameFromImports(qualifiedName) != null) {
            isStatic = true
        }
        val base: Expression
        // the scope could either be a variable or also the class name (static call!)
        // thus, only because the scope is present, this is not automatically a member call
        if (o.isPresent) {
            val scope = o.get()
            base = handle(scope) ?: newProblemExpression("Could not parse base")

            // If the base directly refers to a record, then this is a static call
            if (base is Reference && base.refersTo is Record) {
                isStatic = true
            }

            // If the scope is the name of a type (e.g., `Arrays` in `Arrays.asList()`), we set the
            // type of the base to the (fully qualified) declaring type, so that the call can be
            // resolved (or inferred) even if the type is not part of our graph.
            val declaringType =
                if (resolved != null && !resolved.isStatic) {
                    null
                } else {
                    staticScopeType(scope, resolved?.declaringType()?.qualifiedName)
                }
            if (base is Reference && declaringType != null) {
                isStatic = true
                base.isStaticAccess = true
                base.type = this.objectType(declaringType)
            }
        } else {
            // If the call does not have any base, there are two possibilities:
            // a) The "this" could be omitted, making it a member call to the current class
            // b) It could refer to some method that was statically imported using an asterisks
            // import
            //
            // Luckily, the resolved method already hints whether this is a static call
            if (isStatic) {
                // In case this is a static call, we need some additional information from the
                // resolved
                // method
                val baseType: Type
                val baseName =
                    if (resolved != null) {
                        this.parseName(resolved.declaringType().qualifiedName)
                    } else {
                        this.parseName(qualifiedName).parent
                    }
                baseType = this.objectType(baseName ?: Type.UNKNOWN_TYPE_STRING)
                base = newReference(baseName, baseType)
            } else {
                // Since it is possible to omit the "this" keyword, some methods in java do not have
                // a base.
                // However, they are still scoped to the local class, meaning we should insert an
                // implicit
                // "this" reference, to make the life for our call resolver easier.
                base = createImplicitThis()
            }
        }
        val member = newMemberAccess(name, base, unknownType(), ".", rawNode = methodCallExpr.name)
        callExpression = newMemberCall(member, isStatic, rawNode = expr)
        callExpression.type = typeString?.let { this.objectType(it) } ?: unknownType()
        val arguments = methodCallExpr.arguments

        // handle the arguments
        for (i in arguments.indices) {
            val argument = handle(arguments[i])
            argument?.argumentIndex = i
            callExpression.addArgument(
                argument ?: newProblemExpression("Could not parse the argument")
            )
        }
        return callExpression
    }

    /**
     * Returns the fully qualified name of the type that [scope] refers to, if [scope] is the name
     * of a type rather than a value, e.g., `Arrays` in `Arrays.asList()` or `Errors` in
     * `Errors.NOT_ALLOWED`. We use [declaringType], i.e., the declaring type of the member that
     * JavaParser resolved, if available. Otherwise, we try the imports and the implicitly imported
     * `java.lang` package.
     */
    private fun staticScopeType(scope: JPExpression, declaringType: String?): String? {
        // If the name resolves to a value (e.g., a variable or a field), it is not a type
        val isValue =
            try {
                val resolved =
                    when (scope) {
                        is NameExpr -> scope.resolve()
                        is FieldAccessExpr -> scope.resolve()
                        else -> return null
                    }
                // Newer JavaParser versions also resolve names of types
                !resolved.isType()
            } catch (ex: RuntimeException) {
                log.debug("Could not resolve scope {} as a value: {}", scope, ex.message)
                false
            } catch (ex: NoClassDefFoundError) {
                // JavaParser can throw this with a partial classpath. We cannot tell, so we assume
                // it is not a value
                log.debug("Could not resolve scope {} as a value: {}", scope, ex.message)
                false
            }
        if (isValue) {
            return null
        }

        if (declaringType != null) {
            return declaringType
        }

        // Without a resolved member, we can only handle simple names
        if (scope !is NameExpr) {
            return null
        }

        // Static imports (`import static a.B.LOG;`) import a member and not a type
        return frontend
            .getQualifiedNameFromImports(scope.nameAsString, includeStatic = false)
            ?.toString()
            ?: frontend.nativeTypeResolver
                .tryToSolveType("java.lang.${scope.nameAsString}")
                .takeIf { it.isSolved }
                ?.correspondingDeclaration
                ?.qualifiedName
    }

    /**
     * Creates an implicit "this" reference and already connects it to the current method receiver.
     *
     * @return the "this" reference expression
     */
    private fun createImplicitThis(): Expression {
        val base: Expression
        val thisType = frontend.scopeManager.currentRecord?.toType() ?: unknownType()
        base = newReference("this", thisType).implicit("this")
        return base
    }

    private fun handleObjectCreationExpr(expr: JPExpression): New {
        val objectCreationExpr = expr.asObjectCreationExpr()

        // scope refers to the constructor arguments
        val o = objectCreationExpr.scope
        if (o.isPresent) {
            // TODO: what to do with it?
            log.warn("Scope {}", o)
        }

        val t = frontend.getTypeAsGoodAsPossible(objectCreationExpr.type)
        val constructorName = t.name.localName

        // To be consistent with other languages, we need to create a New (for the "new X"
        // part) as well as a Construction (for the constructor call)
        val newExpression = newNew(t, rawNode = expr)
        val arguments = objectCreationExpr.arguments

        val ctor = newConstruction(rawNode = expr)
        ctor.type = t

        // handle the arguments
        for (i in arguments.indices) {
            val argument = handle(arguments[i]) ?: continue
            argument.argumentIndex = i
            ctor.addArgument(argument)
        }
        newExpression.initializer = ctor

        if (objectCreationExpr.anonymousClassBody.isPresent) {
            // We have an anonymous class and will create a Record for it and add all the
            // implemented methods.
            val locationHash = frontend.locationOf(objectCreationExpr)?.hashCode()

            // We use the hash of the location to distinguish multiple instances of the anonymous
            // class' superclass
            val anonymousClassName = "$constructorName$locationHash"
            val anonymousRecord = newRecord(anonymousClassName, "class")
            anonymousRecord.isImplicit = true

            frontend.scopeManager.enterScope(anonymousRecord)

            anonymousRecord.addSuperClass(objectType(constructorName))
            val anonymousClassBody = objectCreationExpr.anonymousClassBody.get()
            for (classBody in anonymousClassBody) {
                // Whatever is implemented in the anonymous class has to be added to the record
                // declaration
                val classBodyDecl = frontend.declarationHandler.handle(classBody)
                classBodyDecl?.let { anonymousRecord.addDeclaration(it) }
            }

            if (anonymousRecord.constructors.isEmpty()) {
                val constructorDeclaration =
                    newConstructor(
                            anonymousRecord.name.localName,
                            anonymousRecord,
                            holder = anonymousRecord,
                        )
                        .implicit(anonymousRecord.name.localName)

                ctor.arguments.forEachIndexed { i, arg ->
                    constructorDeclaration.parameters += newParameter("arg${i}", arg.type)
                }
                ctor.anonymousClass = anonymousRecord

                frontend.scopeManager.leaveScope(anonymousRecord)
            }
        }

        return newExpression
    }

    companion object {
        private val log = LoggerFactory.getLogger(ExpressionHandler::class.java)
    }

    init {
        map[AssignExpr::class.java] = HandlerInterface { handleAssignmentExpression(it) }
        map[FieldAccessExpr::class.java] = HandlerInterface {
            handleFieldAccessExpression(it.asFieldAccessExpr())
        }
        map[LiteralExpr::class.java] = HandlerInterface { handleLiteralExpression(it) }
        map[ThisExpr::class.java] = HandlerInterface { handleThisExpression(it) }
        map[SuperExpr::class.java] = HandlerInterface { handleSuperExpression(it) }
        map[ClassExpr::class.java] = HandlerInterface { handleClassExpression(it) }
        map[NameExpr::class.java] = HandlerInterface { handleNameExpression(it.asNameExpr()) }
        map[InstanceOfExpr::class.java] = HandlerInterface { handleInstanceOfExpression(it) }
        map[UnaryExpr::class.java] = HandlerInterface { handleUnaryExpression(it) }
        map[BinaryExpr::class.java] = HandlerInterface { handleBinaryExpression(it) }
        map[VariableDeclarationExpr::class.java] = HandlerInterface { handleVariableExpr(it) }
        map[MethodCallExpr::class.java] = HandlerInterface { handleMethodCall(it) }
        map[ObjectCreationExpr::class.java] = HandlerInterface { handleObjectCreationExpr(it) }
        map[ConditionalExpr::class.java] = HandlerInterface { handleConditional(it) }
        map[SwitchExpr::class.java] = HandlerInterface {
            val expr = it.asSwitchExpr()
            frontend.statementHandler.handleSwitchNode(expr).apply {
                type = resolveExpressionType(expr)
            }
        }
        map[EnclosedExpr::class.java] = HandlerInterface { handleEnclosedExpression(it) }
        map[ArrayAccessExpr::class.java] = HandlerInterface { handleArrayAccessExpr(it) }
        map[ArrayCreationExpr::class.java] = HandlerInterface { handleArrayCreationExpr(it) }
        map[ArrayInitializerExpr::class.java] = HandlerInterface { handleArrayInitializerExpr(it) }
        map[CastExpr::class.java] = HandlerInterface { handleCastExpr(it) }
        map[LambdaExpr::class.java] = HandlerInterface { handleLambdaExpr(it) }
        map[MethodReferenceExpr::class.java] = HandlerInterface { handleMethodReferenceExpr(it) }
    }
}

/**
 * Converts a [ResolvedFieldDeclaration] to a [FieldAccessExpr] with the given name (as [NameExpr]).
 */
fun ResolvedFieldDeclaration.toFieldAccessExpr(expr: NameExpr): FieldAccessExpr {
    // Convert to FieldAccessExpr
    val fieldAccessExpr =
        if (this.isStatic) {
            FieldAccessExpr(NameExpr(this.declaringType().className), this.name)
        } else {
            FieldAccessExpr(ThisExpr(), this.name)
        }

    expr.range.ifPresent { fieldAccessExpr.setRange(it) }
    expr.tokenRange.ifPresent { fieldAccessExpr.setTokenRange(it) }
    expr.parentNode.ifPresent { fieldAccessExpr.setParentNode(it) }
    expr.replace(fieldAccessExpr)
    fieldAccessExpr.parentNode.ifPresent { expr.setParentNode(it) }

    return fieldAccessExpr
}
