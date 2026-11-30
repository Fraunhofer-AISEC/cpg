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
package de.fraunhofer.aisec.cpg.serialization

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.ValueDeclaration
import de.fraunhofer.aisec.cpg.graph.expressions.Block
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.CatchClause
import de.fraunhofer.aisec.cpg.graph.expressions.Expression
import de.fraunhofer.aisec.cpg.graph.expressions.IfElse
import de.fraunhofer.aisec.cpg.graph.expressions.Loop
import de.fraunhofer.aisec.cpg.graph.expressions.OperatorCall
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.expressions.Switch

/*
 * How the nodes of the graph are aggregated to statements, for the graphs of statements of slices
 * (see Slicing.kt and [GraphSliceJSON]).
 */

/** Whether this node is the body of the control flow statement [parent], e.g. its then branch. */
private fun Node.isBodyOf(parent: Node): Boolean =
    when (parent) {
        is IfElse -> this === parent.thenStatement || this === parent.elseStatement
        is Loop -> this === parent.statement || this === parent.elseStatement
        is Switch -> this === parent.statement
        else -> false
    }

/**
 * The statement a node belongs to: the outermost expression that is not part of another statement.
 *
 * The CPG has no type for statements, they are expressions as well. A statement is an expression in
 * the position of a statement, e.g. an element of [Block.statements]. The header of an if or a loop
 * (its condition, the initializer and iteration of a for loop) belongs to it, while its body
 * consists of statements of their own. Likewise, the variables of a declaration with their
 * initializers belong to the declaration.
 */
internal fun Node.enclosingStatement(): Node {
    var current: Node = this
    while (true) {
        val parent = current.astParent ?: return current
        if (parent.isDeclaredInStatement) {
            current = parent
            continue
        }
        if (parent !is Expression || parent is Block || current.isBodyOf(parent)) return current
        current = parent
    }
}

/**
 * Whether this is a variable declared by a statement, e.g. by a declaration statement. A variable
 * is no expression, so it would otherwise end the search for the statement of its initializer.
 */
private val Node.isDeclaredInStatement: Boolean
    get() =
        this is ValueDeclaration &&
            this !is Function &&
            astParent.let { it is Expression && it !is Block }

/** The nodes of a statement, without the statements in its body or in nested blocks. */
internal fun Node.statementMembers(): List<Node> =
    (this as? AstNode)?.allChildren<Node>(
        stopAtNode = { it !== this && (it is Block || it.astParent?.let(it::isBodyOf) == true) }
    ) ?: listOf(this)

internal val Node.isBranching: Boolean
    get() = this is IfElse || this is Loop || this is Switch || this is CatchClause

internal fun Node.toGraphNode(kind: GraphNodeKind, depth: Int, more: Int): GraphNodeJSON {
    // Stubs are shown as they are, without everything they contain
    val members = if (kind == GraphNodeKind.STUB) listOf(this) else statementMembers()
    val calls = members.filterIsInstance<Call>()
    val statuses = calls.filter { it !is OperatorCall }.map { it.status }
    val node = toRefJSON()
    val endLine =
        if (isBranching) (this as? BranchingNode)?.branchedBy?.location?.region?.endLine
        else location?.region?.endLine
    return GraphNodeJSON(
        kind = kind,
        node = node,
        endLine = maxOf(endLine ?: node.startLine, node.startLine),
        depth = depth,
        more = more,
        concept = members.any { m -> m.overlays.any { it is Concept || it is Operation } },
        unresolved = statuses.any { it == CallStatus.UNRESOLVED },
        external =
            if (kind == GraphNodeKind.STUB) isInferred || location == null
            else statuses.any { it == CallStatus.EXTERNAL },
        warning = members.any { it is ProblemNode },
    )
}

/** The name a value has when it reaches [node], to label the edge to its statement. */
internal fun valueName(node: Node): String? =
    when (node) {
        is Reference,
        is ValueDeclaration -> node.name.localName.ifEmpty { null }
        else -> null
    }
