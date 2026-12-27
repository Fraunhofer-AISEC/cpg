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
package de.fraunhofer.aisec.cpg.passes

import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.assumptions.AssumptionType
import de.fraunhofer.aisec.cpg.assumptions.assume
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.edges.flows.*
import de.fraunhofer.aisec.cpg.graph.expressions.*
import de.fraunhofer.aisec.cpg.graph.types.ObjectType
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker.IterativeGraphWalker
import de.fraunhofer.aisec.cpg.helpers.Util
import de.fraunhofer.aisec.cpg.passes.configuration.DependsOn
import de.fraunhofer.aisec.cpg.passes.inference.DFGFunctionSummaries
import de.fraunhofer.aisec.cpg.processing.strategy.Strategy

/** Adds the DFG edges for various types of nodes. */
@DependsOn(SymbolResolver::class)
@DependsOn(NonLocalVariablesIdentificationPass::class)
@Description("Adds DFG edges to the graph but without considering the control flow.")
open class DFGPass(ctx: TranslationContext) : ComponentPass(ctx) {
    private val callsInferredFunctions = mutableListOf<Call>()
    private var runsPointsToPassOrCfsDFG: Boolean = false

    override fun accept(component: Component) {
        log.info(
            "Function summaries database has {} entries",
            config.functionSummaries.functionToDFGEntryMap.size,
        )

        val inferDfgForUnresolvedCalls = config.inferenceConfiguration.inferDfgForUnresolvedSymbols

        runsPointsToPassOrCfsDFG =
            config.registeredPasses.flatten().any {
                ControlFlowSensitiveDFGPass::class == it || PointsToPass::class == it
            }

        val walker = IterativeGraphWalker(Strategy::AST_FORWARD)
        walker.registerOnNodeVisit { node, parent ->
            handle(node, parent, inferDfgForUnresolvedCalls, config.functionSummaries)
        }
        for (tu in component.translationUnits) {
            walker.iterate(tu)
        }
        // The PointsToPass should do this now
        if (!runsPointsToPassOrCfsDFG) {
            connectInferredCallArguments(config.functionSummaries)
        }
    }

    /**
     * For inferred functions which have function summaries encoded, we connect the arguments to
     * modified parameter to propagate the changes to the arguments out of the [Function] again.
     */
    protected open fun connectInferredCallArguments(functionSummaries: DFGFunctionSummaries) {
        for (call in callsInferredFunctions) {
            for (invoked in call.invokes.filter { it.isInferred }) {
                val changedParams = invoked.functionSummary
                for ((param, entries) in changedParams) {
                    if (param == (invoked as? Method)?.receiver) {
                        (call as? MemberCall)
                            ?.base
                            ?.prevDFGEdges
                            ?.addContextSensitive(
                                param,
                                callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                            )
                    } else if (param is Parameter) {
                        // A call can have fewer arguments than parameters (e.g. default arguments,
                        // or a C call that does not fit its function)
                        val arg = call.arguments.getOrNull(param.argumentIndex) ?: continue
                        arg.prevDFGEdges.addContextSensitive(
                            param,
                            callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                        )
                        arg.access = AccessValues.READWRITE

                        // A value-level entry (no deref) also names the source it came from
                        // (FSEntry.srcNode). If that's one of this call's own other arguments --
                        // e.g. copy(dst, src)'s "from: param1, to: param0" -- connect them
                        // directly; mirrored in IncrementalUpdate's attach/tearDown. Deref entries
                        // (e.g. memcpy's param1.deref -> param0.deref) are PointsToPass's job.
                        sourceArgumentsFor(call, param, entries).forEach { (srcArg, granularity) ->
                            arg.prevDFGEdges.addContextSensitive(
                                srcArg,
                                granularity = granularity,
                                callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                            )
                        }
                        (arg as? Reference)?.let {
                            // The access value stays on READ. Even if it's a pointer, only the
                            // dereference will be written.
                            // it.access = AccessValues.READWRITE
                            it.refersTo?.let { it1 -> it.nextDFGEdges += it1 }
                        }
                    }
                }
            }
        }
    }

    override open fun cleanup() {
        // Nothing to do
    }

    companion object {
        /**
         * The argument(s) of [call] that a value-level (no deref) entry of [entries] names as the
         * source of [param]'s new value, each paired with the [Granularity] that entry specifies.
         * An entry whose source is [param] itself is skipped, to avoid a self-loop. Shared with
         * [de.fraunhofer.aisec.cpg.attachFunctionSummaryDerivedDfgEdges] and
         * [de.fraunhofer.aisec.cpg.tearDownFunctionSummaryDerivedDfgEdges], which must mirror
         * exactly what this adds.
         */
        internal fun sourceArgumentsFor(
            call: Call,
            param: Node,
            entries: Collection<Function.FSEntry>,
        ): List<Pair<Node, Granularity>> =
            entries
                .filter { it.destValueDepth == 1 && it.srcValueDepth == 1 }
                .mapNotNull { entry ->
                    val srcParam = entry.srcNode as? Parameter ?: return@mapNotNull null
                    if (srcParam === param) return@mapNotNull null
                    val srcArg =
                        call.arguments.getOrNull(srcParam.argumentIndex) ?: return@mapNotNull null
                    srcArg to
                        (entry.properties.filterIsInstance<Granularity>().firstOrNull()
                            ?: default())
                }
    }

    protected open fun handle(
        node: Node?,
        parent: Node?,
        inferDfgForUnresolvedSymbols: Boolean,
        functionSummaries: DFGFunctionSummaries,
    ) {
        when (node) {
            // Expressions
            is CollectionComprehension -> handleCollectionComprehension(node)
            is Comprehension -> handleComprehension(node)
            is Call -> handleCall(node, inferDfgForUnresolvedSymbols)
            is Cast -> handleCast(node)
            is BinaryOperator -> handleBinaryOp(node, parent)
            is Assign -> handleAssign(node)
            is ArrayConstruction -> handleArrayConstruction(node)
            is Subscription -> handleSubscription(node)
            is Conditional -> handleConditional(node)
            is MemberAccess -> handleMemberAccess(node)
            is PointerReference -> handlePointerReference(node)
            is PointerDereference -> handlePointerDereference(node)
            is Reference -> handleReference(node)
            is ExpressionList -> handleExpressionList(node)
            is New -> handleNew(node)
            // We keep the logic for the InitializerList in that class because the
            // performance would decrease too much.
            is InitializerList -> handleInitializerList(node)
            is KeyValue -> handleKeyValue(node)
            is Lambda -> handleLambda(node)
            is UnaryOperator -> handleUnaryOperator(node)
            is Synchronized -> handleSynchronized(node)
            is Try -> handleTry(node)
            is Label -> handleLabel(node)
            is DeclarationStatement -> handleDeclarationStatement(node)
            is CatchClause -> handleCatchClause(node)
            is Break -> handleBreak(node)
            is Assert -> handleAssert(node)
            is Block -> handleBlock(node)
            is Return -> handleReturn(node)
            is ForEach -> handleForEach(node)
            is DoWhile -> handleDoWhile(node)
            is While -> handleWhile(node)
            is For -> handleFor(node)
            is Switch -> handleSwitch(node)
            is IfElse -> handleIfElse(node)
            is Throw -> handleThrow(node)
            // Declarations
            is Field -> handleField(node)
            is Function -> handleFunction(node, functionSummaries)
            is Tuple -> handleTuple(node)
            is Variable -> handleVariable(node)
            is ObjectDeconstruction -> handleObjectDeconstruction(node)
            is AlternativeDeconstruction -> handleAlternativeDeconstruction(node)
            is NamedDeconstruction -> handleNamedDeconstruction(node)
        }
    }

    /**
     * Handles a collection comprehension. The data flow from
     * `comprehension.comprehensionExpressions[i]` to `comprehension.comprehensionExpressions[i+1]`
     * and for the last `comprehension.comprehensionExpressions[i]`, it flows to the
     * `comprehension.statement`.
     */
    protected open fun handleCollectionComprehension(comprehension: CollectionComprehension) {
        if (comprehension.comprehensionExpressions.isNotEmpty()) {
            comprehension.comprehensionExpressions
                .subList(0, comprehension.comprehensionExpressions.size - 1)
                .forEachIndexed { i, expr ->
                    expr.nextDFG += comprehension.comprehensionExpressions[i + 1]
                }
            comprehension.comprehensionExpressions.last().nextDFG += comprehension.statement
        }
        comprehension.prevDFG += comprehension.statement
    }

    /**
     * The iterable flows to the variable which flows into the whole expression together with the
     * predicate(s).
     */
    protected open fun handleComprehension(comprehension: Comprehension) {
        comprehension.iterable.nextDFG += comprehension.variable
        comprehension.prevDFG += comprehension.variable
        comprehension.predicate?.let { comprehension.prevDFG += it }
    }

    /** Handle a [Throw]. The exception and parent exception flow into the node. */
    protected open fun handleThrow(node: Throw) {
        node.exception?.let { node.prevDFGEdges += it }
        node.parentException?.let { node.prevDFGEdges += it }
        handleBreakableNodesAsExpressions(node)
    }

    protected open fun handleAssign(node: Assign) {
        // If this is a compound assign, we also need to model a dataflow to the node itself
        if (node.isCompoundAssignment) {
            node.lhs.firstOrNull()?.let {
                node.prevDFGEdges += it
                node.nextDFGEdges += it
            }
            node.rhs.firstOrNull()?.let { node.prevDFGEdges += it }
        } else {
            // Find all targets of rhs and connect them
            node.rhs.forEach {
                val targets = node.findTargets(it)
                targets.forEach { target -> it.nextDFGEdges += Dataflow(start = it, end = target) }
            }
        }

        // If the assignment is used as an expression, we also model a data flow from the (first)
        // rhs to the node itself
        if (node.usedAsExpression) {
            node.expressionValue?.nextDFGEdges += node
        }
    }

    /**
     * For a [MemberAccess], the base flows from/to the expression, depending on the
     * [MemberAccess.access].
     */
    protected open fun handleMemberAccess(node: MemberAccess) {
        when (node.access) {
            AccessValues.WRITE -> {
                node.nextDFGEdges.add(node.base) {
                    (node.refersTo as? Field)?.let { granularity = field(it) }
                }
            }

            AccessValues.READWRITE -> {
                node.nextDFGEdges.add(node.base) {
                    (node.refersTo as? Field)?.let { granularity = field(it) }
                }
                // We do not make an edge in the other direction on purpose as a workaround for
                // nested field accesses on the lhs of an assignment.
            }

            else -> {
                node.prevDFGEdges.add(node.base) {
                    (node.refersTo as? Field)?.let { granularity = field(it) }
                }
            }
        }
    }

    /** Adds the DFG edges for a [Tuple]. The data flows from initializer to the tuple elements. */
    protected open fun handleTuple(node: Tuple) {
        node.initializer?.let { initializer ->
            node.prevDFG += initializer
            node.elements.forEachIndexed { idx, variable ->
                variable.prevDFGEdges.add(node) { granularity = indexed(idx) }
            }
        }
    }

    /** Adds the DFG edge for a [Variable]. The data flows from initializer to the variable. */
    protected open fun handleVariable(node: Variable) {
        node.initializer?.let { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edge for a [Function]. The data flows from the return statement(s) to the
     * function.
     */
    protected open fun handleFunction(node: Function, functionSummaries: DFGFunctionSummaries) {
        with(functionSummaries) { addFlowsToFunctionDeclaration(node) }
    }

    /** Adds the DFG edge for a [Field]. The data flows from the initializer to the field. */
    protected open fun handleField(node: Field) {
        node.initializer?.let { node.prevDFGEdges += it }
    }

    /** Adds the DFG edge for a [Return]. The data flows from the return value to the statement. */
    protected open fun handleReturn(node: Return) {
        node.returnValues.forEach { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edge for a [Block]. The data flows from the last statement which is used as an
     * expression to the block itself. This depends on whether the block contains an expression used
     * as such.
     */
    protected open fun handleBlock(node: Block) {
        // If the Block is used as an Expression, we use the last subchild as an expression
        if (node.usedAsExpression) {
            node.statements.lastOrNull()?.let { node.prevDFGEdges += it }
        }
    }

    /**
     * Adds the DFG edge for a [ForEach]. The data flows from the [ForEach.iterable] to the
     * [ForEach.variable]. However, since the [ForEach.variable] is a [Expression], we have to
     * identify the variable which is used in the loop. In most cases, we should have a
     * [DeclarationStatement] which means that we can unwrap the [Variable]. If this is not the
     * case, we assume that the last [Variable] in the statement is the one we care about.
     */
    protected open fun handleForEach(node: ForEach) {
        node.iterable?.let { iterable ->
            if (node.variable is DeclarationStatement) {
                (node.variable as DeclarationStatement).declarations.forEach {
                    it.prevDFGEdges += iterable
                }
            } else {
                node.variable.variables.lastOrNull()?.prevDFGEdges += iterable
                node.assume(
                    AssumptionType.AmbiguityAssumption,
                    "We assume that the last Variable in the statement kept in \"variable\" is the variable we care about in the ForEach if there is no DeclarationStatement related to the iterable.\n\n" +
                        "To verify this assumption, we need to check if the last Variable of the variable is indeed the one where we assign the iterable's elements to.",
                )
                // Also draw the DFG-Edge from the variable itself to the iterable
                node.variable?.prevDFGEdges += iterable
            }
        }

        node.variable?.let { node.prevDFGEdges += it }
        if (node.usedAsExpression) {
            node.statement?.let { node.prevDFGEdges += it }
            node.elseStatement?.let { node.prevDFGEdges += it }
        }
        handleBreakableNodesAsExpressions(node)
    }

    /**
     * Adds the DFG edge from [ForEach.variable] to the [ForEach] to show the dependence between
     * data and the branching node.
     */
    protected open fun handleDoWhile(node: DoWhile) {
        node.condition?.let { node.prevDFGEdges += it }
        if (node.usedAsExpression) {
            node.statement?.let { node.prevDFGEdges += it }
            node.elseStatement?.let { node.prevDFGEdges += it }
        }
        handleBreakableNodesAsExpressions(node)
    }

    /**
     * Adds the DFG edge from [For.condition] or [For.conditionDeclaration] to the [For] to show the
     * dependence between data and the branching node. Usage of one or the other in the statement is
     * mutually exclusive.
     */
    protected open fun handleFor(node: For) {

        if (node.usedAsExpression) {
            node.statement?.let { node.prevDFGEdges += it }
            node.elseStatement?.let { node.prevDFGEdges += it }
        }
        handleBreakableNodesAsExpressions(node)
    }

    /**
     * Adds the DFG edge from [IfElse.condition] or [IfElse.conditionDeclaration] to the [IfElse] to
     * show the dependence between data and the branching node. Usage of one or the other in the
     * statement is mutually exclusive.
     */
    protected open fun handleIfElse(node: IfElse) {

        if (node.usedAsExpression) {
            node.thenStatement?.let { node.prevDFGEdges += it }
            node.elseStatement?.let { node.prevDFGEdges += it }
        }
    }

    /**
     * Adds the DFG edge from [Switch.statement] to the [Switch] when used as an expression, unless
     * its value is provided by yields targeting this switch.
     */
    protected open fun handleSwitch(node: Switch) {
        if (
            node.usedAsExpression &&
                node.breaks.none { it.isYield && it.findYieldTarget() === node }
        ) {
            node.statement?.let {
                node.prevDFGEdges += it
                it.usedAsExpression = true
            }
        }
        handleBreakableNodesAsExpressions(node)
    }

    /**
     * Adds the DFG edge from [While.condition] or [While.conditionDeclaration] to the [While] to
     * show the dependence between data and the branching node. Usage of one or the other in the
     * statement is mutually exclusive.
     */
    protected open fun handleWhile(node: While) {

        if (node.usedAsExpression) {
            node.statement?.let { node.prevDFGEdges += it }
            node.elseStatement?.let { node.prevDFGEdges += it }
        }

        handleBreakableNodesAsExpressions(node)
    }

    /**
     * Adds the DFG edges for an [UnaryOperator]. The data flow from the input to this node and, in
     * case of the operators "++" and "--" also from the node back to the input.
     */
    protected open fun handleUnaryOperator(node: UnaryOperator) {
        if ((node.input as? Reference)?.access == AccessValues.WRITE) {
            // The unary operator should no longer be a type observer of the input. This is the
            // default case but could cause loops
            (node.input as? Reference)?.let { it.unregisterTypeObserver(node) }
            node.input.let { node.nextDFGEdges += it }
        } else {
            node.input.let {
                node.prevDFGEdges += it
                if (node.operatorCode == "++" || node.operatorCode == "--") {
                    node.nextDFGEdges += it
                }
            }
        }
    }

    /**
     * Adds the DFG edge for a [Lambda]. The data flow from the function representing the lambda to
     * the expression.
     */
    protected open fun handleLambda(node: Lambda) {
        node.function?.let { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edges for an [KeyValue]. The value flows to this expression. TODO: Check with
     * python and JS implementation
     */
    protected open fun handleKeyValue(node: KeyValue) {
        // TODO: Doesn't the node also contain the key?? Should the value be "partial" or "full"?
        node.prevDFGEdges += node.value
    }

    /**
     * Adds the DFG edges for an [InitializerList]. All values in the initializer flow to this
     * expression.
     */
    protected open fun handleInitializerList(node: InitializerList) {
        node.initializers.forEachIndexed { idx, it ->
            val astParent = node.astParent
            if (
                astParent is Assign && node in astParent.lhs ||
                    astParent is Comprehension && node == astParent.variable
            ) {
                // If we're the target of an assignment or the variable of a comprehension
                // expression, the DFG flows from the node to the initializers.
                node.nextDFGEdges.add(it) { granularity = indexed(idx) }
            } else {
                node.prevDFGEdges.add(it) { granularity = indexed(idx) }
            }
        }
    }

    /**
     * Adds the DFG edge to an [ExpressionList]. The data of the last expression flow to the whole
     * list.
     */
    protected open fun handleExpressionList(node: ExpressionList) {
        node.expressions.lastOrNull()?.let { node.prevDFGEdges += it }
    }

    /** Adds the DFG edge to an [New]. The data of the initializer flow to the whole expression. */
    protected open fun handleNew(node: New) {
        node.initializer?.let { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edges to a [Reference] as follows:
     * - If the variable is written to, data flows from this node to the variable declaration.
     * - If the variable is read from, data flows from the variable declaration to this node.
     * - For a combined read and write, both edges for data flows are added.
     */
    protected open fun handleReference(node: Reference) {
        // We only do this for global references, the rest will be done by the PointsToPass (if it
        // will be run)
        node.refersTo?.let {
            if (isGlobal(it) || !runsPointsToPassOrCfsDFG) {
                when (node.access) {
                    AccessValues.WRITE -> node.nextDFGEdges += it
                    AccessValues.READ -> node.prevDFGEdges += Dataflow(start = it, end = node)
                    else -> {
                        node.nextDFGEdges += it
                        node.prevDFGEdges += Dataflow(start = it, end = node)
                    }
                }
            }
        }
    }

    /**
     * Adds the DFG edges to a [PointerReference] as follows:
     * - A partial DFG edge from the input to the PointerReference
     */
    protected open fun handlePointerReference(node: PointerReference) {
        node.input.let {
            node.prevDFGEdges +=
                Dataflow(it, node, granularity = PartialDataflowGranularity("PointerReference"))
        }
    }

    /**
     * Adds the DFG edges to a [PointerDereference] as follows:
     * - A partial DFG edge from the input to the PointerReference
     */
    protected open fun handlePointerDereference(node: PointerDereference) {
        node.input.let {
            node.prevDFGEdges +=
                Dataflow(it, node, granularity = PartialDataflowGranularity("PointerDereference"))
        }
    }

    /**
     * Adds the DFG edge to a [Conditional]. Data flows from the then and the else expression to the
     * whole expression.
     */
    protected open fun handleConditional(node: Conditional) {
        node.thenExpression?.let { node.prevDFGEdges += it }
        node.elseExpression?.let { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edge to an [Subscription]. The whole array `x` flows to the result `x[i]` or
     * vice versa depending on the access value.
     */
    protected open fun handleSubscription(node: Subscription) {
        if (node.access == AccessValues.WRITE) {
                node.nextDFGEdges
            } else {
                node.prevDFGEdges
            }
            .add(node.arrayExpression) {
                val literalValue = (node.subscriptExpression as? Literal<*>)?.value
                granularity =
                    when (literalValue) {
                        is Number -> indexed(literalValue)
                        is String -> indexed(literalValue)
                        else -> partial(node.subscriptExpression)
                    }
            }
    }

    /** Adds the DFG edge to an [ArrayConstruction]. The initializer flows to the expression. */
    protected open fun handleArrayConstruction(node: ArrayConstruction) {
        node.initializer?.let { node.prevDFGEdges += it }
    }

    /**
     * Adds the DFG edge to an [BinaryOperator]. The value flows to the target of an assignment or
     * to the whole expression.
     */
    protected open fun handleBinaryOp(node: BinaryOperator, parent: Node?) {
        when (node.operatorCode) {
            "=" -> {
                node.rhs.let { node.lhs.prevDFGEdges += it }
                // There are cases where we explicitly want to connect the rhs to the =.
                // E.g., this is the case in C++ where subexpressions can make the assignment.
                // Examples: a + (b = 1)  or  a = a == b ? b = 2: b = 3
                // When the parent is a compound statement (or similar block of code), we can safely
                // assume that we're not in such a sub-expression
                if (parent == null || parent !is Block) {
                    node.rhs.nextDFGEdges += node
                }
            }

            in node.language.compoundAssignmentOperators -> {
                node.lhs.let {
                    node.prevDFGEdges += it
                    node.nextDFGEdges += it
                }
                node.rhs.let { node.prevDFGEdges += it }
            }

            else -> {
                node.lhs.let { node.prevDFGEdges += it }
                node.rhs.let { node.prevDFGEdges += it }
            }
        }
    }

    /** Adds the DFG edge to a [Cast]. The inner expression flows to the cast expression. */
    protected open fun handleCast(castExpression: Cast) {
        castExpression.expression.let { castExpression.prevDFGEdges += it }
    }

    /** Adds the DFG edges to a [Call]. */
    open fun handleCall(call: Call, inferDfgForUnresolvedSymbols: Boolean) {
        // Remove existing DFG edges since they are no longer valid (e.g. after updating the
        // Call with the invokes edges to the called functions)
        call.prevDFGEdges.clear()

        if (call.invokes.isEmpty() && inferDfgForUnresolvedSymbols) {
            // Unresolved call expression
            handleUnresolvedCalls(call, call)
        } else if (call.invokes.isNotEmpty()) {
            call.invokes.forEach {
                if (!runsPointsToPassOrCfsDFG) {
                    // If none of the other two passes runs, we also add the DFG edges between
                    // arguments and parameters here.
                    Util.attachCallParameters(it, call)
                }
                call.prevDFGEdges.addContextSensitive(
                    it,
                    callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                )
                if (it.isInferred) {
                    callsInferredFunctions.add(call)
                }
            }
        }
    }

    /** Adds the DFG edges to a previously unresolved [Call]. */
    // TODO: This should be handled by the PointsToPass
    open fun handlePreviouslyUnresolvedCallExpression(
        call: Call,
        inferDfgForUnresolvedSymbols: Boolean,
    ) {
        // Remove existing DFG edges since they are no longer valid (e.g. after updating the
        // CallExpression with the invokes edges to the called functions)
        call.prevDFGEdges.clear()

        if (call.invokes.isEmpty() && inferDfgForUnresolvedSymbols) {
            // Unresolved call expression
            handleUnresolvedCalls(call, call)
        } else if (call.invokes.isNotEmpty()) {
            call.invokes.forEach {
                Util.attachCallParameters(it, call)
                call.prevDFGEdges.addContextSensitive(
                    it,
                    callingContexts = listOf(CallingContextOut(mutableListOf(call))),
                )
                if (it.isInferred) {
                    callsInferredFunctions.add(call)
                }
            }
        }
    }

    /**
     * Adds DFG edges for unresolved function calls as follows:
     * - from base (if available) to the Call
     * - from all arguments to the Call
     */
    protected open fun handleUnresolvedCalls(call: Call, dfgTarget: Node) {
        if (call is MemberCall && !call.isStatic) {
            call.base?.let { dfgTarget.prevDFGEdges += it }
        }

        call.arguments.forEach { dfgTarget.prevDFGEdges += it }
    }

    /**
     * If the expression is marked as [Expression.usedAsExpression] draws a DFG edge to the
     * synchronized node from the block and marks the block as [Expression.usedAsExpression].
     */
    protected open fun handleSynchronized(node: Synchronized) {
        if (node.usedAsExpression) {
            node.block?.let { node.prevDFGEdges += it }
        }
    }

    /**
     * If the expression is marked as [Expression.usedAsExpression] draw edges from the try block,
     * catches and finally blocks, depending on which subchildren exist and marks the block as
     * [Expression.usedAsExpression].
     */
    protected open fun handleTry(node: Try) {
        if (node.usedAsExpression) {
            node.finallyBlock?.let { node.prevDFGEdges += it }
                ?: {
                    node.tryBlock?.let { node.prevDFGEdges += it }
                    node.catchClauses.forEach { node.prevDFGEdges += it }
                }
        }
    }

    /**
     * If the expression is marked as [Expression.usedAsExpression] draws a DFG edge to the label
     * from the [Label.subStatement] inside and marks it as [Expression.usedAsExpression].
     */
    protected open fun handleLabel(node: Label) {
        if (node.usedAsExpression) {
            node.subStatement?.let { node.prevDFGEdges += it }
        }
    }

    /**
     * If the expression is marked as [Expression.usedAsExpression] draws a DFG edge to the label
     * from the [Label.subStatement] inside and marks it as [Expression.usedAsExpression].
     */
    protected open fun handleDeclarationStatement(node: DeclarationStatement) {
        if (node.usedAsExpression) {

            val inDeconstruction =
                node.astParent?.let { parent -> node.prevDFG.contains(parent) } ?: false

            node.declarations.forEach {
                if (it is Variable) {
                    // Expression case:
                    // [parent: Expression] -> [DeclarationStatement] <- [Initializer] -> [Variable]
                    //                                                               ^-- [children:
                    // Expression]
                    // If the parent of the declaration Statement is a Deconstruction, the dfg needs
                    // to go from the
                    // declaration statement to the initializer of the variable, because the
                    // initializer potentially
                    // deconstructs the variable further. The DFG handling for variables should
                    // naturally draw a DFG
                    // edge from the initializer to the variable, creating a path to properly bind
                    // the value to the
                    // variable that goes over the deconstruction that may hold type information.
                    // [parent: Deconstruction] -> [DeclarationStatement] -> [Initializer] ->
                    // [Variable]
                    //                                                                   '-->
                    // [children: Deconstruction]
                    // Todo: what happens if there are nested bindings that i would depict as
                    // declaration statements with
                    // variables and their initializers are declarations statements?

                    // The default for the dfg targets are the initializers
                    val dfgTarget = it.initializer ?: it
                    // If there is no initializer, the variable is the target
                    if (inDeconstruction) {
                        node.nextDFGEdges += dfgTarget
                    } else {
                        node.prevDFGEdges += dfgTarget
                    }
                }
            }
        }
    }

    protected open fun handleCatchClause(node: CatchClause) {
        if (node.usedAsExpression) {
            node.body?.let { node.prevDFGEdges += it }
        }
    }

    protected open fun handleBreak(node: Break) {
        if (node.usedAsExpression) {
            node.expr?.let { node.prevDFGEdges += it }
        }
    }

    protected open fun handleAssert(node: Assert) {
        if (node.usedAsExpression) {
            node.condition?.let { node.prevDFGEdges += it }
        }
    }

    /**
     * For nodes which can be used as expressions and contain a break providing and expression, we
     * need to connect the break statements to the expression as well to make sure that the data
     * flow is propagated properly. This is especially important for languages like Rust where break
     * statements can provide and expression, to be returned by a loop.
     */
    protected open fun handleBreakableNodesAsExpressions(node: Expression) {
        var breaksOfNode = mutableSetOf<Break>()
        if (node.usedAsExpression) {
            val breaks = node.breaks

            breaksOfNode +=
                breaks.filter {
                    if (it.isYield) return@filter it.findYieldTarget() === node
                    it.label == null &&
                        it.firstParentOrNull { p: Node -> p is Loop || p is Try || p is Switch } ==
                            node
                }

            (node.astParent as? Label)?.let { label ->
                breaksOfNode += breaks.filter { it.label != null && it.label == label.label }
            }

            breaksOfNode.forEach { node.prevDFGEdges += it }
        }
    }

    protected fun handleObjectDeconstruction(node: ObjectDeconstruction) {
        // If this Deconstruction has no incoming DFG, the data comes from the previously evaluated
        // node, e.g. the switch or initializer
        if (node.prevDFG.isEmpty()) {
            node.prevEOG.forEach { node.prevDFGEdges += it }
        }

        node.components.forEach {
            node.nextDFGEdges.add(it) {
                granularity =
                    if (node.components.size == 1) full()
                    else if (it is NamedDeconstruction)
                        getField(node, it)?.let { field(it) } ?: indexed(it.name.toString())
                    else indexed(node.components.indexOf(it))
            }
        }
    }

    fun getField(
        objectDeconstruction: ObjectDeconstruction,
        namedDeconstruction: NamedDeconstruction,
    ): Field? {
        val type = objectDeconstruction.type
        if (type is ObjectType) {
            return type.recordDeclaration?.fields?.firstOrNull {
                it.name == namedDeconstruction.name
            }
        }
        return null
    }

    protected fun handleAlternativeDeconstruction(node: AlternativeDeconstruction) {
        // If this Deconstruction has no incoming DFG, the data comes from the previously evaluated
        // node, e.g. the switch or initializer
        if (node.prevDFG.isEmpty()) {
            node.prevEOG.forEach { node.prevDFGEdges += it }
        }
        node.alternatives.forEach { node.nextDFGEdges += it }
    }

    protected fun handleNamedDeconstruction(node: NamedDeconstruction) {
        // If this Deconstruction has no incoming DFG, the data comes from the previously evaluated
        // node, e.g. the switch or initializer
        if (node.prevDFG.isEmpty()) {
            node.prevEOG.forEach { node.prevDFGEdges += it }
        }
        node.value.let { node.nextDFGEdges += it }
    }
}
