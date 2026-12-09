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
package de.fraunhofer.aisec.cpg.frontends.python

import de.fraunhofer.aisec.cpg.evaluation.CouldNotResolve
import de.fraunhofer.aisec.cpg.evaluation.ValueEvaluator
import de.fraunhofer.aisec.cpg.frontends.*
import de.fraunhofer.aisec.cpg.graph.HasOverloadedOperation
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.Visibility
import de.fraunhofer.aisec.cpg.graph.declarations.Declaration
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Parameter
import de.fraunhofer.aisec.cpg.graph.declarations.Record
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.BinaryOperator
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.UnaryOperator
import de.fraunhofer.aisec.cpg.graph.primitiveType
import de.fraunhofer.aisec.cpg.graph.scopes.RecordScope
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.graph.scopes.Symbol
import de.fraunhofer.aisec.cpg.graph.types.*
import de.fraunhofer.aisec.cpg.graph.unknownType
import de.fraunhofer.aisec.cpg.helpers.Util.warnWithFileLocation
import de.fraunhofer.aisec.cpg.persistence.Convert
import de.fraunhofer.aisec.cpg.persistence.DoNotPersist
import de.fraunhofer.aisec.cpg.persistence.converters.SimpleNameConverter
import java.io.File
import kotlin.reflect.KClass

/** The Python language. */
open class PythonLanguage :
    Language<PythonLanguageFrontend>(),
    HasShortCircuitOperators,
    HasOperatorOverloading,
    HasFunctionStyleConstruction,
    HasMemberAmbiguity,
    HasBuiltins,
    HasDefaultArguments {
    override val fileExtensions = listOf("py", "pyi")
    override val namespaceDelimiter = "."
    @Convert(value = SimpleNameConverter::class)
    override val builtinsNamespace: Name = Name("builtins")
    override val builtinsFileCandidates = nameToLanguageFiles(builtinsNamespace)

    @DoNotPersist
    override val frontend: KClass<out PythonLanguageFrontend> = PythonLanguageFrontend::class
    override val conjunctiveOperators = listOf("and")
    override val disjunctiveOperators = listOf("or")

    /**
     * You can either use `=` or `:=` in Python. But the latter is only available in a "named
     * expression" (`a = (x := 1)`). We still need to include both however, otherwise
     * [Reference.access] will not be set correctly in "named expressions".
     */
    override val simpleAssignmentOperators: Set<String>
        get() = setOf("=", ":=")

    /**
     * All operators which perform and assignment and an operation using lhs and rhs. See
     * https://docs.python.org/3/library/operator.html#in-place-operators
     */
    override val compoundAssignmentOperators =
        setOf("+=", "-=", "*=", "**=", "/=", "//=", "%=", "<<=", ">>=", "&=", "|=", "^=", "@=")

    // https://docs.python.org/3/reference/datamodel.html#special-method-names
    @DoNotPersist
    override val overloadedOperatorNames:
        Map<Pair<KClass<out HasOverloadedOperation>, String>, Symbol> =
        mapOf(
            UnaryOperator::class of
                "[]" to
                "__getitem__", // ... then x[i] is roughly equivalent to type(x).__getitem__(x, i)
            BinaryOperator::class of "<" to "__lt__",
            BinaryOperator::class of "<=" to "__le__",
            BinaryOperator::class of "==" to "__eq__",
            BinaryOperator::class of "!=" to "__ne__",
            BinaryOperator::class of ">" to "__gt__",
            BinaryOperator::class of ">=" to "__ge__",
            BinaryOperator::class of "+" to "__add__",
            BinaryOperator::class of "-" to "__sub__",
            BinaryOperator::class of "*" to "__mul__",
            BinaryOperator::class of "@" to "__matmul__",
            BinaryOperator::class of "/" to "__truediv__",
            BinaryOperator::class of "//" to "__floordiv__",
            BinaryOperator::class of "%" to "__mod__",
            BinaryOperator::class of "**" to "__pow__",
            BinaryOperator::class of "<<" to "__lshift__",
            BinaryOperator::class of ">>" to "__rshift__",
            BinaryOperator::class of "&" to "__and__",
            BinaryOperator::class of "^" to "__xor__",
            BinaryOperator::class of "|" to "__or__",
            BinaryOperator::class of "+=" to "__iadd__",
            BinaryOperator::class of "-=" to "__isub__",
            BinaryOperator::class of "*=" to "__imul__",
            BinaryOperator::class of "@=" to "__imatmul__",
            BinaryOperator::class of "/=" to "__itruediv__",
            BinaryOperator::class of "//=" to "__ifloordiv__",
            BinaryOperator::class of "%=" to "__imod__",
            BinaryOperator::class of "**=" to "__ipow__",
            BinaryOperator::class of "<<=" to "__ilshift__",
            BinaryOperator::class of ">>=" to "__irshift__",
            BinaryOperator::class of "&=" to "__iand__",
            BinaryOperator::class of "^=" to "__ixor__",
            BinaryOperator::class of "|=" to "__ior__",
            UnaryOperator::class of "-" to "__neg__",
            UnaryOperator::class of "+" to "__pos__",
            UnaryOperator::class of "~" to "__invert__",
            UnaryOperator::class of
                "()" to
                "__call__", // ... x(arg1, arg2, ...) roughly translates to type(x).__call__(x,
            // arg1, ...)
        )

    /** See [Documentation](https://docs.python.org/3/library/stdtypes.html#). */
    @DoNotPersist
    override val builtInTypes =
        mapOf(
            "bool" to BooleanType(typeName = "bool", language = this),
            "int" to
                IntegerType(
                    typeName = "int",
                    bitWidth = Integer.MAX_VALUE,
                    language = this,
                    modifier = NumericType.Modifier.NOT_APPLICABLE,
                ), // Unlimited precision
            "float" to
                FloatingPointType(
                    typeName = "float",
                    bitWidth = 32,
                    language = this,
                    modifier = NumericType.Modifier.NOT_APPLICABLE,
                ), // This depends on the implementation
            "complex" to
                NumericType(
                    typeName = "complex",
                    bitWidth = null,
                    language = this,
                    modifier = NumericType.Modifier.NOT_APPLICABLE,
                ), // It's two floats
            "str" to
                StringType(
                    typeName = "str",
                    language = this,
                    generics = listOf(),
                    primitive = false,
                    mutable = false,
                ),
            "list" to
                ListType(
                    typeName = "list",
                    elementType =
                        ObjectType(
                            typeName = "object",
                            generics = listOf(),
                            primitive = false,
                            mutable = true,
                            language = this,
                        ),
                    language = this,
                ),
            "tuple" to
                ListType(
                    typeName = "tuple",
                    elementType =
                        ObjectType(
                            typeName = "object",
                            generics = listOf(),
                            primitive = false,
                            mutable = true,
                            language = this,
                        ),
                    language = this,
                    primitive = true,
                ),
            "dict" to
                MapType(
                    typeName = "dict",
                    elementType =
                        ObjectType(
                            typeName = "object",
                            generics = listOf(),
                            primitive = false,
                            mutable = true,
                            language = this,
                        ),
                    language = this,
                ),
            "set" to
                SetType(
                    typeName = "set",
                    elementType =
                        ObjectType(
                            typeName = "object",
                            generics = listOf(),
                            primitive = false,
                            mutable = true,
                            language = this,
                        ),
                    language = this,
                ),
        )

    @DoNotPersist
    override val evaluator: ValueEvaluator
        get() = PythonValueEvaluator()

    /**
     * In Python, `None`, `False`, numeric zero, and empty strings/collections are "falsy", and
     * every other value is "truthy". See
     * https://docs.python.org/3/reference/expressions.html#truth-value-testing
     */
    override fun isTruthy(value: Any?): Boolean? =
        when {
            value is CouldNotResolve -> null
            value is Boolean -> value
            value is Number -> value.toDouble() != 0.0
            value is String -> value.isNotEmpty()
            value is Collection<*> -> value.isNotEmpty()
            value is Map<*, *> -> value.isNotEmpty()
            value == null -> false // None
            else -> null
        }

    override fun propagateTypeOfBinaryOperation(
        operatorCode: String?,
        lhsType: Type,
        rhsType: Type,
        hint: BinaryOperator?,
    ): Type {
        when (operatorCode) {
            "/" if lhsType is NumericType && rhsType is NumericType -> {
                // In Python, the / operation automatically casts the result to a float
                return primitiveType("float")
            }

            "*" if lhsType is StringType && rhsType is NumericType -> {
                return lhsType
            }

            "//" if lhsType is NumericType && rhsType is NumericType -> {
                return if (lhsType is IntegerType && rhsType is IntegerType) {
                    // In Python, the // operation keeps the type as an int if both inputs are
                    // integers
                    // or casts it to a float otherwise.
                    primitiveType("int")
                } else {
                    primitiveType("float")
                }
            }
            /**
             * Python boolean operators 'or' and 'and' are interpreted as follows:
             * - `x or y` return `x` if `x` is truthy, else `y`
             * - `x and y` returns `x` if `x` is falsy, else `y`.
             *
             * Since we cannot determine the boolean value of `x`, one of the operands could be
             * returned. We return `lhsType` if both sides have the same type, otherwise we fall
             * back to `unknownType()`. The concrete possible types are tracked via
             * [HasType.assignedTypes] in [propagateAssignedTypesOfBinaryOperation], with which we
             * model `union types` here.
             *
             * See https://docs.python.org/3/reference/expressions.html#boolean-operations
             * *
             */
            "or",
            "and" -> {
                return if (lhsType == rhsType) lhsType else unknownType()
            }

            // The rest behaves like other languages
            else ->
                return super.propagateTypeOfBinaryOperation(operatorCode, lhsType, rhsType, hint)
        }
    }

    override fun propagateAssignedTypesOfBinaryOperation(
        operatorCode: String?,
        lhs: Expression,
        rhs: Expression,
    ): Set<Type> {
        // Python's "or" and "and" can return either operand at runtime, so we merge the
        // assignedTypes of both sides.
        return when (operatorCode) {
            "or",
            "and" -> lhs.assignedTypes + rhs.assignedTypes
            else -> emptySet()
        }
    }

    override fun tryCast(
        type: Type,
        targetType: Type,
        hint: HasType?,
        targetHint: HasType?,
    ): CastResult {
        // Parameters in python do not have a static type. Therefore, we need to match for all types
        // when trying to cast one type to the type of a function parameter at *runtime*
        if (targetHint is Parameter) {
            // However, if we find type hints, we at least want to issue a warning if the types
            // would not match
            if (hint != null && targetType !is UnknownType && targetType !is AutoType) {
                val match = super.tryCast(type, targetType, hint, targetHint)
                if (match == CastNotPossible) {
                    warnWithFileLocation(
                        hint as Node,
                        log,
                        "Argument type of call to {} ({}) does not match type annotation on the function parameter ({}), but since Python does have runtime checks, we ignore this",
                        hint.astParent?.name,
                        type.name,
                        targetType.name,
                    )
                }
            }

            return DirectMatch
        }

        return super.tryCast(type, targetType, hint, targetHint)
    }

    /**
     * Python knows no access control modifiers at all. What we can interpret is the name of the
     * [declaration] itself, i.e., the PEP 8 leading-underscore convention mapped by
     * [visibilityForName], and the `@staticmethod` decorator, which marks a method as
     * [Declaration.isStatic].
     *
     * Both only carry meaning for *record members*, which is why we restrict them to declarations
     * appearing in a [RecordScope] (methods, constructors, operators and fields). Module-level
     * functions and local variables keep the default [Visibility.UNKNOWN] and are never static.
     */
    override fun applyModifiers(declaration: Declaration, scope: Scope?) {
        if (scope is RecordScope) {
            declaration.visibility = visibilityForName(declaration.name.localName)
            if (declaration is Function && declaration.hasDecorator("staticmethod")) {
                declaration.isStatic = true
            }
        }
    }

    /**
     * A `@classmethod` receiver (tagged with [MODIFIER_CLASS_RECEIVER]) denotes the defining
     * [Record] — at runtime `cls` is the class object. We return the record from the receiver's
     * type so that `cls()` can be recognized as a construction.
     *
     * Approximation: this returns the *defining* class, not the most-derived subclass through which
     * a classmethod is accessed at runtime (e.g. `Sub.from_value()` still constructs `Base`). That
     * runtime fact depends on the access site; no static IR surveyed captures it.
     *
     * Known limitation: if `cls` is reassigned in the body (e.g. `cls = Other; cls()`), the name
     * still resolves to the tagged receiver variable, so the call still constructs the defining
     * class rather than `Other`.
     */
    override fun classObjectOf(decl: Declaration): Record? {
        if (decl is Variable && MODIFIER_CLASS_RECEIVER in decl.modifiers) {
            return decl.type.root.recordDeclaration
        }
        return null
    }

    /**
     * Python has **no enforced access control**; the visibility of a member is purely a PEP 8
     * naming convention (see https://peps.python.org/pep-0008/#descriptive-naming-styles and
     * https://docs.python.org/3/tutorial/classes.html#private-variables). We therefore map the
     * (local) name of a declaration onto the canonical [Visibility] *heuristically*:
     * - A name with a **leading double underscore** that is **not** a trailing "dunder" (e.g.
     *   `__x`, but not `__init__`) triggers Python's name-mangling and is conventionally "private"
     *   → [Visibility.PRIVATE].
     * - A **single leading underscore** (e.g. `_x`) marks a "non-public"/"internal use" member. We
     *   map it to [Visibility.PROTECTED]: since this mapping is applied primarily to record
     *   members, the record-relative axis (protected) is a closer fit than the module-relative
     *   [Visibility.PACKAGE], and it matches how subclasses conventionally still use such members.
     * - Everything else (including dunders such as `__init__`) is conventionally public →
     *   [Visibility.PUBLIC].
     *
     * Because none of this is enforced by the language, the frontend deliberately does **not**
     * declare [de.fraunhofer.aisec.cpg.frontends.HasVisibilityModifiers]; it only records the
     * conventional visibility so that passes may read it, without ever discarding a resolution
     * candidate.
     */
    internal fun visibilityForName(localName: String): Visibility {
        return when {
            // Leading double underscore, but not a trailing dunder → name-mangled → "private".
            localName.startsWith("__") && !localName.endsWith("__") -> Visibility.PRIVATE
            // Single leading underscore (but not a dunder like `__init__`) → "non-public".
            localName.startsWith("_") && !localName.startsWith("__") -> Visibility.PROTECTED
            // Public names (including dunders such as `__init__`).
            else -> Visibility.PUBLIC
        }
    }

    /**
     * Returns the files that can represent the given name. This includes all possible file
     * extensions and the name plus the `__init__` identifier, as this is the name for declaration
     * files if the namespace has sub-namespaces.
     */
    fun nameToLanguageFiles(name: Name): Set<File> {
        val filesForNamespace =
            fileExtensions.flatMapTo(mutableSetOf()) { extension ->
                setOf(name, Name(IDENTIFIER_INIT, name)).map {
                    File(
                        it.toString().replace(language.namespaceDelimiter, File.separator) +
                            "." +
                            extension
                    )
                }
            }
        return filesForNamespace
    }

    companion object {
        /**
         * This is a "modifier" to differentiate parameters in functions that are "positional" only.
         * This information will be stored in [Parameter.modifiers] so that we can use is later in
         * call resolving.
         */
        const val MODIFIER_POSITIONAL_ONLY_ARGUMENT = "posonlyarg"

        /**
         * This is a "modifier" to differentiate parameters in functions that are "keyword" only.
         * This information will be stored in [Parameter.modifiers] so that we can use is later in
         * call resolving.
         */
        const val MODIFIER_KEYWORD_ONLY_ARGUMENT = "kwonlyarg"

        /**
         * A "modifier" marking a method receiver as the class itself (Python `@classmethod`). At
         * runtime `cls` is the class object; we model it as the defining [Record] (see
         * [PythonLanguage.classObjectOf]). Stored in the receiver [Variable]'s
         * [HasModifiers.modifiers].
         */
        const val MODIFIER_CLASS_RECEIVER = "classreceiver"

        /**
         * The initialization identifier of python, used for constructors and as name for module
         * initialization.
         */
        const val IDENTIFIER_INIT = "__init__"
    }
}

/**
 * Returns whether this function has a decorator (translated into an annotation) with the local name
 * [name], e.g. `staticmethod`.
 */
internal fun Function.hasDecorator(name: String): Boolean =
    annotations.any { it.name.localName == name }
