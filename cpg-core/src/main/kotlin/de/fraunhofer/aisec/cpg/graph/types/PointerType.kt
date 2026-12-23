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
package de.fraunhofer.aisec.cpg.graph.types

import de.fraunhofer.aisec.cpg.evaluation.SizeEvaluator
import de.fraunhofer.aisec.cpg.evaluation.ValueEvaluator
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.expressions.Literal
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.persistence.Relationship
import java.util.*

/**
 * PointerTypes represent all references to other Types. For C/CPP this includes pointers, as well
 * as arrays, since technically arrays are pointers. For JAVA the only use case are arrays as there
 * is no such pointer concept.
 */
class PointerType : Type, SecondOrderType {
    @Relationship(value = "ELEMENT_TYPE") override var elementType: Type

    enum class PointerOrigin {
        POINTER,
        ARRAY,
    }

    var pointerOrigin: PointerOrigin? = null
        private set

    constructor(
        elementType: Type,
        pointerOrigin: PointerOrigin?,
    ) : super(
        if (pointerOrigin == PointerOrigin.ARRAY) {
            elementType.name.append("[]")
        } else {
            elementType.name.append("*")
        },
        elementType.language,
    ) {
        this.pointerOrigin = pointerOrigin
        this.elementType = elementType
        this.elementType.secondOrderTypes += this
    }

    /**
     * @return referencing a PointerType results in another PointerType wrapping the first
     *   PointerType, e.g. int**
     */
    override fun reference(pointer: PointerOrigin?): PointerType {
        var origin = pointer
        if (origin == null) {
            origin = PointerOrigin.ARRAY
        }
        return PointerType(this, origin)
    }

    /** @return dereferencing a PointerType yields the type the pointer was pointing towards */
    override fun dereference(): Type {
        return elementType
    }

    override fun refreshNames() {
        if (elementType is PointerType) {
            elementType.refreshNames()
        }
        var localName = elementType.name.localName
        localName +=
            if (pointerOrigin == PointerOrigin.ARRAY) {
                "[]"
            } else {
                "*"
            }
        val fullTypeName = Name(localName, elementType.name.parent, elementType.name.delimiter)
        name = fullTypeName
    }

    val isArray: Boolean
        get() = pointerOrigin == PointerOrigin.ARRAY

    /**
     * For an [isArray] type declared with a fixed length (e.g. `char buf[32]` in C/C++), the
     * expression for that length -- a [Literal] `32`, or an arithmetic expression over such
     * literals (e.g. `char buf[2 * 16]`) -- or `null` for a type with no such length (a plain
     * pointer, a slice/incomplete array type like `[]byte`/`char buf[]`, or a length that isn't
     * statically known without symbol resolution, e.g. a named constant `char buf[N]`).
     *
     * The last case is a deliberate limitation, not an oversight: this property hangs off a [Type],
     * which isn't part of the AST tree the symbol-resolution passes walk, so an expression attached
     * here can never have its own [Reference]s resolved -- a frontend populating this with anything
     * that needs resolution (a named constant, say) would silently produce a [Reference] whose
     * `refersTo` can never be set. A frontend must therefore only populate this when the length is
     * already fully evaluable from the expression alone (see [SizeEvaluator]/[ValueEvaluator],
     * which this is designed to be fed into), and leave it `null` otherwise.
     *
     * This is purely additive metadata; it does not participate in [equals]/[hashCode]/
     * [refreshNames], so it has no effect on type identity, comparison, or caching -- two
     * otherwise-identical array types remain equal regardless of their [arrayLength].
     */
    @Relationship(value = "ARRAY_LENGTH", direction = Relationship.Direction.OUTGOING)
    var arrayLength: Expression? = null

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PointerType) return false
        return super.equals(other) &&
            elementType == other.elementType &&
            pointerOrigin == other.pointerOrigin
    }

    override fun hashCode() = Objects.hash(super.hashCode(), elementType, pointerOrigin)
}
