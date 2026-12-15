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

import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.nodeTypes.NodeWithExtends
import com.github.javaparser.ast.nodeTypes.NodeWithImplements
import com.github.javaparser.ast.nodeTypes.NodeWithTypeParameters
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ReferenceType
import com.github.javaparser.resolution.UnsolvedSymbolException
import de.fraunhofer.aisec.cpg.frontends.Handler
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Constructor
import de.fraunhofer.aisec.cpg.graph.declarations.EnumConstant
import de.fraunhofer.aisec.cpg.graph.declarations.Enumeration
import de.fraunhofer.aisec.cpg.graph.declarations.Field
import de.fraunhofer.aisec.cpg.graph.declarations.Method
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.expressions.ArrayConstruction
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Construction
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.types.FunctionType.Companion.computeType
import de.fraunhofer.aisec.cpg.graph.types.ParameterizedType
import de.fraunhofer.aisec.cpg.graph.types.PointerType
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.matchesSignature
import java.util.function.Supplier

open class DeclarationHandler(lang: JavaLanguageFrontend) :
    Handler<Declaration, BodyDeclaration<*>, JavaLanguageFrontend>(
        Supplier { ProblemDeclaration() },
        lang,
    ) {

    override fun handle(node: BodyDeclaration<*>): Declaration? {
        return when (node) {
            is MethodDeclaration -> handleMethod(node)
            is ConstructorDeclaration -> handleConstructor(node)
            is CompactConstructorDeclaration -> handleCompactConstructor(node)
            is ClassOrInterfaceDeclaration -> handleClassOrInterfaceDeclaration(node)
            is RecordDeclaration -> handleClassOrInterfaceDeclaration(node)
            is FieldDeclaration -> handleField(node)
            is EnumDeclaration -> handleEnumeration(node)
            is EnumConstantDeclaration -> handleEnumConstant(node)
            else -> {
                ProblemDeclaration()
            }
        }
    }

    fun handleCompactConstructor(
        constructorDeclaration: CompactConstructorDeclaration
    ): Constructor {
        val currentRecordDecl = frontend.scopeManager.currentRecord
        val declaration =
            this.newConstructor(
                currentRecordDecl?.name,
                currentRecordDecl,
                rawNode = constructorDeclaration,
            )
        declaration.modifiers =
            constructorDeclaration.modifiers.mapTo(mutableSetOf()) { modifier ->
                modifier.keyword.asString()
            }
        language.applyModifiers(declaration, frontend.scopeManager.currentScope)
        frontend.scopeManager.enterScope(declaration)
        createMethodReceiver(currentRecordDecl, declaration)
        declaration.addThrowTypes(
            constructorDeclaration.thrownExceptions.map { type: ReferenceType ->
                frontend.typeOf(type)
            }
        )

        if (currentRecordDecl != null) {
            val type = currentRecordDecl.toType()
            declaration.type = type
        }

        // check, if constructor has body (i.e. it's not abstract or something)
        val body = constructorDeclaration.body
        addImplicitReturn(body)
        declaration.body = frontend.statementHandler.handle(body)

        // This constructor doesn't have parameters, so we have to add the implicit parameters from
        // the record declaration. We also add two implicit statements which are the assignments of
        // the parameters to the fields of the record.
        currentRecordDecl?.fields?.forEach { field ->
            val param =
                this.newParameter(field.name.localName, field.type, false).apply {
                    isImplicit = true
                }
            frontend.scopeManager.addDeclaration(param)
            declaration.parameters += param
            val assignment =
                newAssign(
                        operatorCode = "=",
                        lhs =
                            listOf(
                                newMemberAccess(
                                        field.name.localName,
                                        newReference("this", declaration.type).apply {
                                            isImplicit = true
                                        },
                                        field.type,
                                    )
                                    .apply { isImplicit = true }
                            ),
                        rhs =
                            listOf(
                                newReference(field.name.localName, field.type).apply {
                                    isImplicit = true
                                }
                            ),
                    )
                    .apply { isImplicit = true }
            (declaration.body as? Block)?.statements?.addFirst(assignment)
        }

        frontend.processAnnotations(declaration, constructorDeclaration)
        frontend.scopeManager.leaveScope(declaration)
        return declaration
    }

    fun handleConstructor(constructorDeclaration: ConstructorDeclaration): Constructor {
        val resolvedConstructor = constructorDeclaration.resolve()
        val currentRecordDecl = frontend.scopeManager.currentRecord
        val declaration =
            this.newConstructor(
                resolvedConstructor.name,
                currentRecordDecl,
                rawNode = constructorDeclaration,
            )
        declaration.modifiers =
            constructorDeclaration.modifiers.mapTo(mutableSetOf()) { modifier ->
                modifier.keyword.asString()
            }
        language.applyModifiers(declaration, frontend.scopeManager.currentScope)
        frontend.scopeManager.enterScope(declaration)
        createMethodReceiver(currentRecordDecl, declaration)
        declaration.addThrowTypes(
            constructorDeclaration.thrownExceptions.map { type: ReferenceType ->
                frontend.typeOf(type)
            }
        )
        for (parameter in constructorDeclaration.parameters) {
            this.newParameter(
                parameter.nameAsString,
                frontend.getTypeAsGoodAsPossible(parameter, parameter.resolve()),
                parameter.isVarArgs,
                rawNode = parameter,
                holder = declaration,
            )
        }

        val record =
            frontend.scopeManager.firstScopeOrNull { it is RecordScope }?.astNode as? Record
        if (record != null) {
            val type = record.toType()
            declaration.type = type
        }

        // check, if constructor has body (i.e. it's not abstract or something)
        val body = constructorDeclaration.body
        addImplicitReturn(body)
        declaration.body = frontend.statementHandler.handle(body)
        frontend.processAnnotations(declaration, constructorDeclaration)
        frontend.scopeManager.leaveScope(declaration)
        return declaration
    }

    fun handleMethod(methodDecl: MethodDeclaration): Method {
        val resolvedMethod = methodDecl.resolve()
        val currentRecordDecl = frontend.scopeManager.currentRecord

        val functionDeclaration =
            this.newMethod(
                resolvedMethod.name,
                methodDecl.isStatic,
                currentRecordDecl,
                rawNode = methodDecl,
            )
        functionDeclaration.modifiers =
            methodDecl.modifiers.mapTo(mutableSetOf()) { modifier -> modifier.keyword.asString() }
        language.applyModifiers(functionDeclaration, frontend.scopeManager.currentScope)

        frontend.scopeManager.enterScope(functionDeclaration)
        createMethodReceiver(currentRecordDecl, functionDeclaration)
        functionDeclaration.addThrowTypes(
            methodDecl.thrownExceptions.map { type: ReferenceType -> frontend.typeOf(type) }
        )
        for (parameter in methodDecl.parameters) {
            var resolvedType: Type? =
                frontend.typeManager.getTypeParameter(
                    functionDeclaration.recordDeclaration,
                    parameter.type.toString(),
                )
            if (resolvedType == null) {
                resolvedType = frontend.getTypeAsGoodAsPossible(parameter, parameter.resolve())
            }
            val param =
                this.newParameter(
                    parameter.nameAsString,
                    resolvedType,
                    parameter.isVarArgs,
                    rawNode = parameter,
                    holder = functionDeclaration,
                )
            frontend.processAnnotations(param, parameter)
        }
        val returnTypes = listOf(frontend.getReturnTypeAsGoodAsPossible(methodDecl, resolvedMethod))
        functionDeclaration.returnTypes = returnTypes
        val type = computeType(functionDeclaration)
        functionDeclaration.type = type

        // check, if method has body (i.e., it's not abstract or something)
        val o = methodDecl.body
        if (o.isEmpty) {
            frontend.scopeManager.leaveScope(functionDeclaration)
            return functionDeclaration
        }
        val body = o.get()
        addImplicitReturn(body)
        functionDeclaration.body = frontend.statementHandler.handle(body)
        frontend.processAnnotations(functionDeclaration, methodDecl)
        frontend.scopeManager.leaveScope(functionDeclaration)
        return functionDeclaration
    }

    private fun createMethodReceiver(recordDeclaration: Record?, functionDeclaration: Method) {
        // create the receiver
        val receiver =
            newVariable("this", recordDeclaration?.toType() ?: unknownType(), false)
                .implicit("this")
        frontend.scopeManager.addDeclaration(receiver)
        functionDeclaration.receiver = receiver
    }

    open fun <T : TypeDeclaration<T>> handleClassOrInterfaceDeclaration(classInterDecl: T): Record {
        // TODO: support other kinds, such as interfaces
        val fqn = classInterDecl.fullyQualifiedName.orElse(classInterDecl.nameAsString)

        // Todo adapt name using a new type of scope "Namespace/Package scope"

        // add a type declaration
        val recordDeclaration = this.newRecord(fqn, "class", rawNode = classInterDecl)

        (classInterDecl as? NodeWithExtends<*>)
            ?.extendedTypes
            ?.map { type -> frontend.getTypeAsGoodAsPossible(type) }
            ?.toMutableList()
            ?.let { recordDeclaration.superClasses = it }

        (classInterDecl as? NodeWithImplements<*>)
            ?.implementedTypes
            ?.map { type -> frontend.getTypeAsGoodAsPossible(type) }
            ?.toMutableList()
            ?.let { recordDeclaration.implementedInterfaces = it }

        recordDeclaration.modifiers =
            classInterDecl.modifiers.mapTo(mutableSetOf()) { modifier ->
                modifier.keyword.asString()
            }
        language.applyModifiers(recordDeclaration, frontend.scopeManager.currentScope)

        frontend.typeManager.addTypeParameter(
            recordDeclaration,
            (classInterDecl as? NodeWithTypeParameters<*>)?.typeParameters?.map {
                ParameterizedType(it.nameAsString, language)
            } ?: listOf(),
        )

        frontend.scopeManager.enterScope(recordDeclaration)
        processRecordMembers(classInterDecl, recordDeclaration)
        frontend.scopeManager.leaveScope(recordDeclaration)

        if (frontend.scopeManager.currentScope is RecordScope) {
            // We need special handling if this is a so called "inner class". In this case we need
            // to store
            // a "this" reference to the outer class, so methods can use a "qualified this"
            // (OuterClass.this.someFunction()). This is the same as the java compiler does. The
            // reference is stored as an implicit field.
            processInnerRecord(recordDeclaration)
        }
        return recordDeclaration
    }

    private fun processInnerRecord(recordDeclaration: Record) {
        // Get all the information of the outer class (its name and the respective type). We
        // need this to generate the field.
        val scope = frontend.scopeManager.currentScope as RecordScope?
        if (scope?.name != null) {
            val fieldType = scope.name.let { this.objectType(it) }

            // Enter the scope of the inner class because the new field belongs there.
            frontend.scopeManager.enterScope(recordDeclaration)
            val field =
                this.newField("this$" + scope.name.localName, fieldType, setOf())
                    .implicit("this$" + scope.name.localName)
            frontend.scopeManager.addDeclaration(field)
            recordDeclaration.fields += field

            frontend.scopeManager.leaveScope(recordDeclaration)
        }
    }

    fun handleField(fieldDecl: FieldDeclaration): DeclarationSequence {
        val declarationSequence = DeclarationSequence()

        for (variable in fieldDecl.variables) {
            val initializer =
                variable.initializer
                    .map { ctx: Expression -> frontend.expressionHandler.handle(ctx) }
                    .orElse(null)
            var type: Type
            try {
                // Resolve type first with ParameterizedType
                type =
                    frontend.typeManager.getTypeParameter(
                        frontend.scopeManager.currentRecord,
                        variable.resolve().type.describe(),
                    ) ?: frontend.typeOf(variable.resolve().type)
            } catch (e: UnsolvedSymbolException) {
                val t = frontend.recoverTypeFromUnsolvedException(e)
                if (t == null) {
                    log.warn("Could not resolve type for {}", variable)
                    type = frontend.typeOf(variable.type)
                } else {
                    type = this.objectType(t)
                    type.typeOrigin = Type.Origin.GUESSED
                }
            } catch (e: UnsupportedOperationException) {
                val t = frontend.recoverTypeFromUnsolvedException(e)
                if (t == null) {
                    log.warn("Could not resolve type for {}", variable)
                    type = frontend.typeOf(variable.type)
                } else {
                    type = this.objectType(t)
                    type.typeOrigin = Type.Origin.GUESSED
                }
            } catch (e: IllegalArgumentException) {
                val t = frontend.recoverTypeFromUnsolvedException(e)
                if (t == null) {
                    log.warn("Could not resolve type for {}", variable)
                    type = frontend.typeOf(variable.type)
                } else {
                    type = this.objectType(t)
                    type.typeOrigin = Type.Origin.GUESSED
                }
            }
            val fieldDeclaration =
                this.newField(
                    variable.name.asString(),
                    type,
                    fieldDecl.modifiers.mapTo(mutableSetOf()) { modifier ->
                        modifier.keyword.asString()
                    },
                    isStatic = fieldDecl.isStatic,
                    initializer = initializer,
                    rawNode = fieldDecl,
                )
            language.applyModifiers(fieldDeclaration, frontend.scopeManager.currentScope)
            frontend.processAnnotations(fieldDeclaration, fieldDecl)
            declarationSequence.addDeclaration(fieldDeclaration)
        }
        return declarationSequence
    }

    fun handleEnumeration(enumDecl: EnumDeclaration): Enumeration {
        val name = enumDecl.nameAsString
        val enumDeclaration = this.newEnumeration(name, rawNode = enumDecl)
        enumDeclaration.modifiers =
            enumDecl.modifiers.mapTo(mutableSetOf()) { modifier -> modifier.keyword.asString() }
        language.applyModifiers(enumDeclaration, frontend.scopeManager.currentScope)

        val superTypes = enumDecl.implementedTypes.map { frontend.getTypeAsGoodAsPossible(it) }
        enumDeclaration.superClasses.addAll(superTypes)

        frontend.scopeManager.enterScope(enumDeclaration)

        processRecordMembers(enumDecl, enumDeclaration)

        val entries = enumDecl.entries.mapNotNull { handle(it) as EnumConstant? }
        entries.forEach {
            it.type = this.objectType(enumDeclaration.name)
            // Add the constant to the scope of the enum, so that we can resolve it (e.g., in
            // `MyEnum.CONSTANT`)
            frontend.scopeManager.addDeclaration(it)
        }
        enumDeclaration.entries = entries.toMutableList()

        frontend.scopeManager.leaveScope(enumDeclaration)

        if (frontend.scopeManager.currentScope is RecordScope) {
            // We need special handling if this is a so called "inner class". In this case we need
            // to store
            // a "this" reference to the outer class, so methods can use a "qualified this"
            // (OuterClass.this.someFunction()). This is the same as the java compiler does. The
            // reference is stored as an implicit field.
            processInnerRecord(enumDeclaration)
        }
        return enumDeclaration
    }

    private fun <T : TypeDeclaration<T>> processRecordMembers(
        typeDecl: T,
        recordDeclaration: Record,
    ) {
        // For [com.github.javaparser.ast.body.RecordDeclaration]s, the fields are defined in the
        // parameters of the record declaration. Therefore, we need to handle them here.
        (typeDecl as? RecordDeclaration)?.parameters?.forEach { parameter ->
            var resolvedType: Type? =
                frontend.typeManager.getTypeParameter(recordDeclaration, parameter.type.toString())
            if (resolvedType == null) {
                resolvedType = frontend.getTypeAsGoodAsPossible(parameter, parameter.resolve())
            }
            val field = this.newField(parameter.nameAsString, resolvedType, rawNode = parameter)

            frontend.scopeManager.addDeclaration(field)
            recordDeclaration.fields += field
        }

        for (decl in typeDecl.members) {
            when (decl) {
                is MethodDeclaration -> {
                    val md = handle(decl) as Method
                    frontend.scopeManager.addDeclaration(md)
                    recordDeclaration.methods += md
                }
                is FieldDeclaration -> {
                    val seq = handle(decl) as DeclarationSequence
                    seq.declarations.filterIsInstance<Field>().forEach {
                        frontend.scopeManager.addDeclaration(it)
                        recordDeclaration.fields += it
                    }
                }
                is ConstructorDeclaration -> {
                    val c = handle(decl) as Constructor
                    frontend.scopeManager.addDeclaration(c)
                    recordDeclaration.constructors += c
                }
                // RecordDeclaration is not a ClassOrInterfaceDeclaration but a sibling of it (both
                // are TypeDeclarations), so nested records need to be listed explicitly
                is ClassOrInterfaceDeclaration,
                is EnumDeclaration,
                is RecordDeclaration -> {
                    val cls = handle(decl) as Record
                    frontend.scopeManager.addDeclaration(cls)
                    recordDeclaration.records += cls
                }
                is InitializerDeclaration -> {
                    val initializerBlock = frontend.statementHandler.handleBlock(decl.body)
                    initializerBlock.isStaticBlock = decl.isStatic
                    recordDeclaration.statements += initializerBlock
                }
                is CompactConstructorDeclaration -> {
                    val c = handle(decl) as Constructor
                    // This constructor doesn't have arguments, so we need to add the implicit
                    // arguments from the record declaration
                    frontend.scopeManager.addDeclaration(c)
                    recordDeclaration.constructors += c
                }
                else -> {
                    log.debug(
                        "MemberAccess {} of type {} is something that we do not parse yet: {}",
                        decl,
                        recordDeclaration.name,
                        decl.javaClass.simpleName,
                    )
                }
            }
        }
        if (recordDeclaration.constructors.isEmpty()) {
            this.newConstructor(
                    recordDeclaration.name.localName,
                    recordDeclaration,
                    holder = recordDeclaration,
                )
                .implicit(recordDeclaration.name.localName)
        }
        frontend.processAnnotations(recordDeclaration, typeDecl)
    }

    /* Not so sure about the place of Annotations in the CPG currently */
    fun handleEnumConstant(enumConstDecl: EnumConstantDeclaration): EnumConstant {
        val currentEnum = frontend.scopeManager.currentRecord
        return this.newEnumConstant(enumConstDecl.nameAsString, rawNode = enumConstDecl) { result ->
            if (enumConstDecl.arguments.isNotEmpty()) {
                val arguments =
                    enumConstDecl.arguments.mapNotNull { frontend.expressionHandler.handle(it) }
                // TODO: This call resolution in the frontend might fail, in particular if we
                // haven't processed the constructor yet. Should be cleaned up in the future but
                // requires changes to the starting points of call/symbol resolution.
                val matchingConstructor =
                    currentEnum?.constructors?.singleOrNull {
                        it.matchesSignature(arguments.map { it.type }).isDirectMatch
                    }

                result.initializer =
                    newConstruction(
                        matchingConstructor?.name ?: currentEnum?.name,
                        rawNode = enumConstDecl,
                    ) { constructExpr ->
                        setEnumConstructorLocation(constructExpr, enumConstDecl)
                        arguments.forEach { constructExpr.addArgument(it) }
                        matchingConstructor?.let { constructExpr.constructor = matchingConstructor }
                    }
            }
        }
    }

    private fun setEnumConstructorLocation(
        construction: Construction,
        enumConstant: EnumConstantDeclaration,
    ) {
        // JavaParser does not expose a node for the parenthesized argument list.
        val nameEnd = enumConstant.name.tokenRange.orElse(null)?.end ?: return
        val lastArgumentEnd = enumConstant.arguments.lastOrNull()?.tokenRange?.orElse(null)?.end
        val afterLastArgument = lastArgumentEnd?.nextToken?.orElse(null) ?: return
        val statementHandler = frontend.statementHandler
        val opening = statementHandler.getNextTokenWith("(", nameEnd)
        val closing = statementHandler.getNextTokenWith(")", afterLastArgument)
        if (opening.text != "(" || closing.text != ")") return

        val location =
            statementHandler.getLocationsFromTokens(construction.location, opening, closing)
        construction.location = location ?: construction.location
        if (ctx.config.codeInNodes) {
            construction.code = statementHandler.getCodeBetweenTokens(opening, closing)
        }
    }

    fun /* TODO refine return type*/ handleAnnotationDeclaration(
        annotationConstDecl: AnnotationDeclaration?
    ): Declaration {
        return ProblemDeclaration(
            "AnnotationDeclaration not supported yet",
            ProblemNode.ProblemType.TRANSLATION,
        )
    }

    fun /* TODO refine return type*/ handleAnnotationMemberDeclaration(
        annotationMemberDecl: AnnotationMemberDeclaration?
    ): Declaration {
        return ProblemDeclaration(
            "AnnotationMemberDeclaration not supported yet",
            ProblemNode.ProblemType.TRANSLATION,
        )
    }

    fun handleVariableDeclarator(
        variable: VariableDeclarator,
        holder: DeclarationHolder? = null,
    ): Variable {
        val resolved = variable.resolve()
        val declarationType = frontend.getTypeAsGoodAsPossible(variable, resolved)
        return newVariable(
            resolved.name,
            declarationType,
            false,
            rawNode = variable,
            holder = holder,
        ) { declaration ->
            if (declarationType is PointerType && declarationType.isArray) {
                declaration.isArray = true
            }
            variable.initializer.ifPresent {
                val initializer = frontend.expressionHandler.handle(it)
                if (initializer is ArrayConstruction) {
                    declaration.isArray = true
                }
                declaration.initializer = initializer
            }
        }
    }

    companion object {
        private fun addImplicitReturn(body: BlockStmt) {
            val statements = body.statements

            // get the last statement
            var lastStatement: Statement? = null
            if (statements.isNotEmpty()) {
                lastStatement = statements[statements.size - 1]
            }
            // make sure, method contains a return statement
            if (lastStatement == null || !lastStatement.isReturnStmt) {
                body.addStatement(ReturnStmt())
            }
        }
    }
}
