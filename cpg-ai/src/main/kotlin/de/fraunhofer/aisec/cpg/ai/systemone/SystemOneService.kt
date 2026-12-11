/*
 * Copyright (c) 2026, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.ai.systemone

import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneClient
import de.fraunhofer.aisec.cpg.ai.clients.SystemOneQuestion
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.LINKED_CONCEPT_PARAMETERS
import de.fraunhofer.aisec.cpg.graph.Backward
import de.fraunhofer.aisec.cpg.graph.Forward
import de.fraunhofer.aisec.cpg.graph.GraphToFollow
import de.fraunhofer.aisec.cpg.graph.Interprocedural
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.calls
import de.fraunhofer.aisec.cpg.graph.conceptNodes
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.declarations.Field
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.declarations.Method
import de.fraunhofer.aisec.cpg.graph.declarations.Parameter
import de.fraunhofer.aisec.cpg.graph.declarations.Variable
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.expressions.MemberCall
import de.fraunhofer.aisec.cpg.graph.expressions.Reference
import de.fraunhofer.aisec.cpg.graph.firstParentOrNull
import de.fraunhofer.aisec.cpg.graph.followDFGEdgesUntilHitNodes
import de.fraunhofer.aisec.cpg.graph.functions
import de.fraunhofer.aisec.cpg.graph.operationNodes
import de.fraunhofer.aisec.cpg.graph.variables
import kotlin.reflect.KClass
import kotlin.reflect.full.isSuperclassOf
import kotlin.time.measureTimedValue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/** How many requests to System One run at the same time (a local server answers one by one). */
private const val MAX_PARALLEL_REQUESTS = 4
/** At most this many questions about nodes are asked in one suggestion run. */
private const val MAX_NODE_QUESTIONS = 300
/** How many DFG steps are followed when looking for a parameter or a concept. */
private const val DFG_STEPS = 16
/** How many of the ranked classes [SystemOneService.rankClasses] returns. */
private const val RANKED_CLASSES = 10

/**
 * Below this probability, a class System One chose for a node is dropped: such answers were almost
 * always wrong in our tests. Answers above it are shown, but only selected from the start from
 * [PRESELECT_PROBABILITY] on.
 */
private const val MIN_CLASS_PROBABILITY = 0.3
/** From this probability on, a class System One chose for a node is selected from the start. */
private const val PRESELECT_PROBABILITY = 0.7

/**
 * Below this probability of the [EXPLAIN_CODE] intent, the action bar is shown although System One
 * chose it.
 */
private const val EXPLAIN_THRESHOLD = 0.6

/** How many items are scored in one coarse-filter System One forward pass. */
private const val COARSE_BATCH_SIZE = 32
/** Minimum function count before the coarse function filter runs (only needed on large repos). */
private const val COARSE_FILTER_MIN_FUNCTIONS = 30
/** Minimum coarse-filter probability for a function to be inspected in detail. */
private const val COARSE_MIN_PROBABILITY = 0.25
/** Minimum probability for a class to be preselected in [SystemOneService.rankClasses]. */
private const val CLASS_PRESELECT_PROBABILITY = 0.60
/** Maximum number of classes preselected by default in [SystemOneService.rankClasses]. */
private const val MAX_PRESELECTED_CLASSES = 4
/** Maximum number of domains expanded in step 2 of [SystemOneService.rankClasses]. */
private const val MAX_RANKED_DOMAINS = 5
/** Minimum domain probability in step 1 of [SystemOneService.rankClasses]. */
private const val MIN_DOMAIN_PROBABILITY = 0.45

/** The intents [SystemOneService.classifyIntent] chooses from, with what System One reads. */
private const val QUERY_OR_CHECK = "QUERY_OR_CHECK"
private const val TAG_CONCEPTS = "TAG_CONCEPTS"
private const val EXPLAIN_CODE = "EXPLAIN_CODE"
private val INTENTS =
    mapOf(
        QUERY_OR_CHECK to
            "Check a security, compliance, or dataflow rule, or find code matching a condition",
        TAG_CONCEPTS to "Tag, find, or classify semantic concepts or operations in the code",
        EXPLAIN_CODE to "Only explain how existing code works without checking a rule or tagging",
    )

/** The option of a question that means "none of the classes fits". */
private const val NONE = "NONE"

/** What the user wants according to [SystemOneService.classifyIntent]. */
@Serializable
data class SystemOneIntentResponseJSON(
    val model: String,
    val latencyMs: Long,
    /** `"QUERY_OR_CHECK"`, `"TAG_CONCEPTS"`, or `"EXPLAIN_CODE"` */
    val intent: String?,
    val intentProbability: Double,
    /** Whether to offer actions at all (not for a plain explanation of code). */
    val offerActions: Boolean,
    /**
     * Whether the question asks about code by its meaning, so that the classes it needs are ranked
     * right away.
     */
    val rankClasses: Boolean,
    /** The prompt for the agent to generate a query. */
    val queryPrompt: String,
)

/** A concept or operation class of the ontology, for the user to choose from. */
@Serializable
data class OntologyClassJSON(
    val name: String,
    val fqn: String,
    /** `"concept"` or `"operation"` */
    val kind: String,
    val domain: String,
    val description: String? = null,
)

/** A class of the ontology that a question needs according to System One. */
@Serializable
data class RankedClassJSON(
    val ontologyClass: OntologyClassJSON,
    /** The probability System One gave the class among all classes of the ontology. */
    val probability: Double,
    /** How many concepts or operations of this class are already in the CPG. */
    val inCpg: Int,
    /** Whether the class is selected from the start. */
    val preselected: Boolean,
)

@Serializable
data class SystemOneClassesResponseJSON(
    val model: String,
    val latencyMs: Long,
    val classes: List<RankedClassJSON>,
)

/** A constructor argument of a suggested concept or operation. */
@Serializable
data class SuggestedArgumentJSON(
    val name: String,
    /** The value as `cpg_apply_concepts` expects it: a node ID, comma-separated IDs or a name. */
    val value: String,
    /** The value for the user, e.g. the code of the node. */
    val label: String,
)

/** A concept or operation of the ontology that System One suggests for a node. */
@Serializable
data class OverlaySuggestionJSON(
    /** A key of this suggestion within the response. */
    val id: String,
    /** `"concept"` or `"operation"` */
    val kind: String,
    val className: String,
    val fqn: String,
    val domain: String,
    val description: String? = null,
    val nodeId: String,
    val fileName: String? = null,
    val startLine: Int? = null,
    val code: String? = null,
    /** The probability System One gave the class, `null` if the graph derived the suggestion. */
    val confidence: Double? = null,
    /**
     * `"system1"` (chosen by System One) or `"auto"` (auto-created concept required by an
     * operation).
     */
    val source: String,
    /** Whether the suggestion is selected from the start. */
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val preselected: Boolean = false,
    /** For operations: the node ID of the concept it belongs to. */
    val conceptNodeId: String? = null,
    /** For operations: the [id] of the suggested concept it belongs to, if it is a new one. */
    val conceptSuggestionId: String? = null,
    // Always sent: the console omits default values, but the frontend reads the list directly
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault
    val arguments: List<SuggestedArgumentJSON> = emptyList(),
    /** Why the graph derived this suggestion, for [source] other than `"system1"`. */
    val reason: String? = null,
)

@Serializable
data class SystemOneSuggestResponseJSON(
    val model: String,
    val latencyMs: Long,
    /** The number of questions System One answered. */
    val questions: Int,
    /** The number of nodes System One classified (calls of the same function count once each). */
    val classifiedNodes: Int,
    /** The number of nodes that were not classified because of [MAX_NODE_QUESTIONS]. */
    val skippedNodes: Int,
    /** The simple names of the classes the nodes were classified into. */
    val classes: List<String>,
    val suggestions: List<OverlaySuggestionJSON>,
)

/**
 * Nodes System One classifies with one question: the text it sees, the classes it chooses from and
 * the nodes the answer applies to (all calls of the same function, or a single variable or
 * function).
 */
private class Candidate(
    val nodes: List<Node>,
    val state: String,
    val instructions: String,
    val options: List<OntologyClass>,
)

/** A class assigned to a node, by System One or derived by the graph. */
private class Assignment(
    val node: Node,
    val cls: OntologyClass,
    val confidence: Double?,
    val source: String,
    val preselected: Boolean,
    val reason: String? = null,
)

private fun OntologyClass.toJSON() =
    OntologyClassJSON(
        name = simpleName,
        fqn = fqn,
        kind = if (isOperation) "operation" else "concept",
        domain = domain,
        description = description,
    )

/**
 * Uses a System One decision model to classify the nodes of a CPG into the concept and operation
 * classes of the ontology (see [OntologyCatalog]):
 * 0. [classifyIntent]: while the user types, System One decides quickly what the question wants.
 * 1. [rankClasses]: System One ranks the classes of the ontology by how much a question needs them,
 *    and the user confirms or changes them.
 * 2. [suggest]: System One classifies the nodes into the confirmed classes; the graph links
 *    operations to their concepts and fills their arguments.
 */
class SystemOneService(val client: SystemOneClient) {

    val modelName: String
        get() = client.config.model

    /** All concrete ontology classes the user can choose from in the class picker. */
    val catalog: List<OntologyClassJSON> by lazy {
        OntologyCatalog.classes.sortedBy { it.simpleName }.map { it.toJSON() }
    }

    /**
     * The number of concepts and operations per class in the CPG, of the last [rankClasses] call,
     * together with the [TranslationResult] and the revision it was computed for. Collecting them
     * walks the whole graph, so it only happens again when either of them changes.
     */
    @Volatile
    private var overlayCountCache: Triple<TranslationResult, Long, Map<KClass<*>, Int>>? = null

    private fun overlayCounts(result: TranslationResult?, revision: Long): Map<KClass<*>, Int> {
        if (result == null) return emptyMap()
        overlayCountCache?.let { (cachedResult, cachedRevision, counts) ->
            if (cachedResult === result && cachedRevision == revision) return counts
        }
        val counts: Map<KClass<*>, Int> =
            (result.conceptNodes + result.operationNodes).groupingBy { it::class }.eachCount()
        overlayCountCache = Triple(result, revision, counts)
        return counts
    }

    /**
     * Decides quickly what the user wants with [query] in a single fast choice pass
     * (`QUERY_OR_CHECK`, `TAG_CONCEPTS`, or `EXPLAIN_CODE`).
     *
     * For plain code explanations (`EXPLAIN_CODE` above [EXPLAIN_THRESHOLD]), no action bar is
     * shown — the user simply presses Enter and lets the chat agent answer directly. For rule
     * checks and tagging requests, the action bar opens and ranks ontology classes right away.
     */
    suspend fun classifyIntent(query: String): SystemOneIntentResponseJSON {
        val trimmed = query.trim()
        val decision =
            client.decide(
                state = trimmed,
                questions =
                    mapOf(
                        "intent" to
                            SystemOneQuestion(
                                type = "choice",
                                instructions = "What does the user want to do with the code?",
                                criteria = INTENTS,
                            )
                    ),
            )
        val intent = decision.answers["intent"]
        val probability = intent?.probability() ?: 0.0
        val onlyExplain = intent?.choice == EXPLAIN_CODE && probability >= EXPLAIN_THRESHOLD
        val offerActions = !onlyExplain
        return SystemOneIntentResponseJSON(
            model = decision.model,
            latencyMs = decision.latencyMs,
            intent = intent?.choice,
            intentProbability = probability,
            offerActions = offerActions,
            rankClasses = offerActions,
            queryPrompt =
                "Generate a validated CPG Kotlin query for: \"$trimmed\". " +
                    "First call cpg_query_context to see all annotated concepts/operations and exact Kotlin imports, " +
                    "consult cpg_query_api if needed, then call cpg_validate_query to compile and dry-run it. " +
                    "If validation reports a compile, runtime, or empty-result issue, fix the query and re-validate until it succeeds. " +
                    "As soon as cpg_validate_query succeeds, stop calling tools and present the exact validated Kotlin query in a ```kotlin code block.",
        )
    }

    /**
     * Ranks the ontology classes needed for [query] in two compact, independent `noul` passes (no
     * 100-way softmax competition, so multiple classes like `Secret`, `LogWrite`, and `Encrypt` can
     * all score high simultaneously):
     * 1. Score ontology domains independently (`noul` per domain) and keep the top domains.
     * 2. Score the concrete leaf classes inside those domains independently (`noul` per class).
     *
     * @param conceptsRevision A number that changes whenever concepts may have been added to
     *   [result]; the classes in the CPG are only counted again when it changes.
     */
    suspend fun rankClasses(
        query: String,
        result: TranslationResult?,
        conceptsRevision: Long,
    ): SystemOneClassesResponseJSON {
        val trimmed = query.trim()
        val (ranked, duration) =
            measureTimedValue {
                // Step 1a: Score all ontology domains independently via `noul`
                val leavesByDomain = OntologyCatalog.leaves.groupBy { it.domain }
                val domainEntries =
                    leavesByDomain.entries
                        .sortedBy { it.key }
                        .map { (domain, clsList) ->
                            val examples =
                                clsList.map { it.simpleName }.distinct().take(4).joinToString(", ")
                            domain to examples
                        }
                val domainScores = mutableMapOf<String, Double>()
                for (batch in domainEntries.chunked(COARSE_BATCH_SIZE)) {
                    val questions =
                        batch.associate { (domain, examples) ->
                            "dom_$domain" to
                                SystemOneQuestion(
                                    type = "noul",
                                    instructions =
                                        "Does this question involve '$domain' ($examples)?",
                                )
                        }
                    val decision = client.decide(state = trimmed, questions = questions)
                    for ((domain, _) in batch) {
                        domainScores[domain] = decision.answers["dom_$domain"]?.probability() ?: 0.0
                    }
                }

                val sortedDomains = domainScores.entries.sortedByDescending { it.value }
                val chosenDomains =
                    sortedDomains
                        .filter { it.value >= MIN_DOMAIN_PROBABILITY }
                        .take(MAX_RANKED_DOMAINS)
                        .ifEmpty { sortedDomains.take(3) }
                        .map { it.key }
                        .toSet()

                // Step 1b: Score concrete leaf concepts inside the winning domains independently,
                // mentioning each concept's linked operations so System One matches action-oriented
                // questions (e.g. "written to logs" -> ApplicationLogging [LogWrite, LogGet]).
                val candidateClasses =
                    OntologyCatalog.conceptLeaves
                        .filter { it.domain in chosenDomains }
                        .distinctBy { it.fqn }
                val classScores = mutableMapOf<String, Double>()
                for (batch in candidateClasses.chunked(COARSE_BATCH_SIZE)) {
                    val questions =
                        batch.associate { cls ->
                            val ops = OntologyCatalog.operationsFor(cls).map { it.simpleName }
                            val opHint =
                                if (ops.isNotEmpty()) "; operations: ${ops.joinToString(", ")}"
                                else ""
                            "cls_${cls.simpleName}" to
                                SystemOneQuestion(
                                    type = "noul",
                                    instructions =
                                        "Does this question need concept '${cls.simpleName}' (${cls.optionText}$opHint)?",
                                )
                        }
                    val decision = client.decide(state = trimmed, questions = questions)
                    for (cls in batch) {
                        classScores[cls.fqn] =
                            decision.answers["cls_${cls.simpleName}"]?.probability() ?: 0.0
                    }
                }

                val counts = overlayCounts(result, conceptsRevision)
                val sortedClasses =
                    candidateClasses
                        .sortedByDescending { classScores[it.fqn] ?: 0.0 }
                        .take(RANKED_CLASSES)

                val aboveThreshold =
                    sortedClasses.count {
                        (classScores[it.fqn] ?: 0.0) >= CLASS_PRESELECT_PROBABILITY
                    }

                sortedClasses.mapIndexed { index, cls ->
                    val prob = classScores[cls.fqn] ?: 0.0
                    val preselected =
                        if (aboveThreshold > 0) {
                            prob >= CLASS_PRESELECT_PROBABILITY && index < MAX_PRESELECTED_CLASSES
                        } else {
                            index == 0 && prob >= 0.35
                        }
                    RankedClassJSON(
                        ontologyClass = cls.toJSON(),
                        probability = prob,
                        inCpg =
                            counts.entries.sumOf { (overlay, count) ->
                                if (cls.kClass.isSuperclassOf(overlay)) count else 0
                            },
                        preselected = preselected,
                    )
                }
            }
        return SystemOneClassesResponseJSON(
            model = modelName,
            latencyMs = duration.inWholeMilliseconds,
            classes = ranked,
        )
    }

    /**
     * Suggests concepts and operations of the classes [classFqns] for the nodes of [result]:
     * 1. System One classifies the calls of external, unresolved or leaf functions (see [isLeaf])
     *    into operation classes, and variables and leaf functions into concept classes (or none).
     *    All calls of the same function get one question together. Only the classes [classFqns] are
     *    suggested, but System One chooses from more: all operation classes of other domains for
     *    calls, and the concepts of [alternativeFqns] (e.g. the other classes [rankClasses] ranked
     *    high) of other domains for variables and functions. With only the wanted classes and
     *    "none" to choose from, it forced unrelated nodes into them with high confidence
     *    (`ValueError(...)` as `CreateSecret`).
     * 2. Every operation is linked to a concept of the class it needs: one on the object it is
     *    called on, on the called function, on the function it is in, or on data that flows from or
     *    into the call. If there is none, a new concept is suggested ("implied").
     * 3. The arguments of the classes are filled from the graph (the concept, the arguments of the
     *    call, other concepts flowing into it) and enum arguments by System One.
     */
    suspend fun suggest(
        result: TranslationResult,
        query: String,
        classFqns: List<String>,
        alternativeFqns: List<String> = emptyList(),
    ): SystemOneSuggestResponseJSON {
        val selectedClasses = classFqns.mapNotNull { OntologyCatalog.byFqn(it) }.distinct()
        // Auto-expand each selected concept to include its linked operations (and vice versa if the
        // user manually picked an operation via the class picker) so concepts and operations are
        // always discovered together as a cohesive unit.
        val expandedOps = selectedClasses.flatMap { OntologyCatalog.operationsFor(it) }
        val expandedConcepts =
            selectedClasses
                .filter { it.isOperation }
                .mapNotNull { op ->
                    op.linkedConcept?.let { req ->
                        OntologyCatalog.classes.firstOrNull {
                            it.kClass == req && !it.kClass.isAbstract
                        }
                    }
                }
        val classes = (selectedClasses + expandedOps + expandedConcepts).distinctBy { it.fqn }
        val wantedConcepts = classes.filter { !it.isOperation }.toSet()
        val wantedOperations = classes.filter { it.isOperation }.toSet()

        // Alternatives only come from other domains: a class of the same domain as a wanted one
        // (`LogOutput` next to `LogWrite`) is a near-synonym that splits the probability with it
        // and won calls that belong to the wanted class
        val wantedDomains = classes.map { it.domain }.toSet()
        fun isAlternative(cls: OntologyClass) = cls !in classes && cls.domain !in wantedDomains
        var questions = 0
        var asked = emptyList<Candidate>()
        var candidates = emptyList<Candidate>()
        val (suggestions, duration) =
            measureTimedValue {
                // Step 1 (coarse filter): on non-trivial projects, shortlist relevant functions in
                // 1-2 batched System One passes instead of classifying every variable/call in the
                // entire codebase. Purely model-driven, zero hardcoding.
                val (shortlistedFunctions, coarseQuestions) =
                    shortlistFunctions(result, query, classes)
                questions += coarseQuestions

                val conceptOptions =
                    wantedConcepts.toList() +
                        alternativeFqns
                            .mapNotNull { OntologyCatalog.byFqn(it) }
                            .filter { !it.isOperation && isAlternative(it) }
                            .distinct()
                val operationOptions =
                    wantedOperations.toList() +
                        OntologyCatalog.operationLeaves.filter { isAlternative(it) }

                // Phase 1: Classify Concepts first (variables & functions) with rich context
                val conceptCandidates =
                    buildConceptCandidates(
                        result = result,
                        query = query,
                        wantedConcepts = wantedConcepts,
                        allowedFunctions = shortlistedFunctions,
                        conceptOptions = conceptOptions,
                    )
                val askedConcepts = conceptCandidates.take(MAX_NODE_QUESTIONS)
                questions += askedConcepts.size
                val chosenConcepts = classify(askedConcepts, wantedConcepts)
                val knownConceptsByNode: Map<Node, List<OntologyClass>> =
                    chosenConcepts.groupBy({ it.node }, { it.cls })

                // Phase 2: Classify Operations (calls) using Phase-1 concepts + callee context
                val remainingBudget = (MAX_NODE_QUESTIONS - askedConcepts.size).coerceAtLeast(0)
                val operationCandidates =
                    buildOperationCandidates(
                        result = result,
                        query = query,
                        wantedOperations = wantedOperations,
                        allowedFunctions = shortlistedFunctions,
                        operationOptions = operationOptions,
                        knownConceptsByNode = knownConceptsByNode,
                    )
                val askedOperations = operationCandidates.take(remainingBudget)
                questions += askedOperations.size
                val chosenOperations = classify(askedOperations, wantedOperations)

                candidates = conceptCandidates + operationCandidates
                asked = askedConcepts + askedOperations

                val suggestions = Suggestions()
                chosenConcepts.forEach { suggestions.addConcept(it) }
                chosenOperations.forEach { suggestions.addOperation(it) }
                questions += suggestions.fillEnumArguments(query)
                suggestions.all()
            }

        return SystemOneSuggestResponseJSON(
            model = modelName,
            latencyMs = duration.inWholeMilliseconds,
            questions = questions,
            classifiedNodes = asked.sumOf { it.nodes.size },
            skippedNodes = candidates.drop(MAX_NODE_QUESTIONS).sumOf { it.nodes.size },
            classes = classes.map { it.simpleName },
            suggestions = suggestions,
        )
    }

    /**
     * Coarse-to-fine pre-filter: scores defined functions in batches of [COARSE_BATCH_SIZE] via
     * independent `noul` questions so unrelated helper/UI/math functions are skipped before
     * node-level classification. Returns `null` when the project is small enough to inspect
     * directly without pre-filtering.
     */
    private suspend fun shortlistFunctions(
        result: TranslationResult,
        query: String,
        classes: List<OntologyClass>,
    ): Pair<Set<Function>?, Int> {
        val defined = result.functions.filter { !it.isImplicit && it.body != null }
        if (defined.size < COARSE_FILTER_MIN_FUNCTIONS) return null to 0

        val classSummary = classes.joinToString(", ") { it.simpleName }
        val kept = mutableSetOf<Function>()
        var asked = 0
        for (batch in defined.chunked(COARSE_BATCH_SIZE)) {
            val state = buildString {
                appendLine("Developer question: ${query.trim()}")
                appendLine("Target ontology classes: $classSummary")
                appendLine("Functions:")
                batch.forEachIndexed { idx, fn ->
                    val params = fn.parameters.joinToString(", ") { it.name.localName }
                    val locals =
                        fn.variables
                            .filter { !it.isImplicit && it.name.localName.isNotBlank() }
                            .map { it.name.localName }
                            .distinct()
                            .take(6)
                            .joinToString(", ")
                    val callees =
                        fn.calls
                            .map { it.name.localName }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .take(6)
                            .joinToString(", ")
                    append("- fn_$idx: ${fn.name.localName}($params) at ${location(fn)}")
                    if (locals.isNotEmpty()) append(" vars [$locals]")
                    if (callees.isNotEmpty()) append(" calls [$callees]")
                    appendLine()
                }
            }
            val questions =
                batch
                    .mapIndexed { idx, fn ->
                        "fn_$idx" to
                            SystemOneQuestion(
                                type = "noul",
                                instructions =
                                    "Could function '${fn.name.localName}' contain or relate to any of: $classSummary?",
                            )
                    }
                    .toMap()
            asked += questions.size
            val decision = client.decide(state = state, questions = questions)
            batch.forEachIndexed { idx, fn ->
                val prob = decision.answers["fn_$idx"]?.probability() ?: 0.0
                if (prob >= COARSE_MIN_PROBABILITY) kept += fn
            }
        }
        // Safety fallback: if nothing crossed the threshold, inspect everything rather than empty.
        return (if (kept.isEmpty()) null else kept) to asked
    }

    /**
     * Groups calls by receiver hint + local name so `logger.write(...)` and `file.write(...)` are
     * classified separately instead of sharing one decision.
     */
    private fun callGroupKey(call: Call): String {
        val receiver =
            if (call is MemberCall) {
                val base = call.base
                val typeName =
                    base?.type?.name?.localName?.takeIf { it.isNotBlank() && it != "UNKNOWN" }
                typeName ?: base?.code?.trim()?.take(32) ?: ""
            } else {
                ""
            }
        return "$receiver::${call.name}"
    }

    /** Phase 1 candidates: variables and leaf functions that may represent a semantic concept. */
    private fun buildConceptCandidates(
        result: TranslationResult,
        query: String,
        wantedConcepts: Set<OntologyClass>,
        allowedFunctions: Set<Function>?,
        conceptOptions: List<OntologyClass>,
    ): List<Candidate> {
        if (wantedConcepts.isEmpty()) return emptyList()

        val header =
            "Developer question: ${query.trim()}\n" +
                "Task: Identify which semantic CPG concept (e.g. a secret/key variable, logger, cipher implementation, or config) this node represents. Choose $NONE if it is a generic helper or unrelated.\n"
        val candidates = mutableListOf<Candidate>()
        // The receiver of a method (`self`, `this`) stands for the whole object
        val receivers = result.functions.mapNotNull { (it as? Method)?.receiver }.toSet()
        result.variables
            .filter {
                !it.isImplicit &&
                    it.name.localName.isNotBlank() &&
                    it.location != null &&
                    it !in receivers &&
                    it.inScope(allowedFunctions)
            }
            .distinctBy { location(it) to it.name.localName }
            .forEach { variable ->
                val what = if (variable is Field) "field" else "variable"
                candidates +=
                    Candidate(
                        listOf(variable),
                        header + variableContext(variable),
                        "Which ontology concept does the $what `${variable.name.localName}` represent?",
                        conceptOptions,
                    )
            }
        result.functions
            .filter {
                !it.isImplicit &&
                    it.body != null &&
                    isLeaf(it) &&
                    (allowedFunctions == null || it in allowedFunctions)
            }
            .forEach { function ->
                candidates +=
                    Candidate(
                        listOf(function),
                        header + functionContext(function),
                        "Which ontology concept does the function `${function.name.localName}` implement or represent?",
                        conceptOptions,
                    )
            }
        return candidates
    }

    /** Phase 2 candidates: leaf/external calls that may perform an operation on a concept. */
    private fun buildOperationCandidates(
        result: TranslationResult,
        query: String,
        wantedOperations: Set<OntologyClass>,
        allowedFunctions: Set<Function>?,
        operationOptions: List<OntologyClass>,
        knownConceptsByNode: Map<Node, List<OntologyClass>>,
    ): List<Candidate> {
        if (wantedOperations.isEmpty()) return emptyList()

        val header =
            "Developer question: ${query.trim()}\n" +
                "Task: Identify which semantic CPG operation this function call performs, using the call arguments, target implementation, and already-identified concepts. Choose $NONE if unrelated.\n"
        val candidates = mutableListOf<Candidate>()
        // Calls with the same receiver/target get one question, asked with the first's context
        result.calls
            .filter {
                !it.isImplicit &&
                    it.name.localName.isNotBlank() &&
                    it.inScope(allowedFunctions) &&
                    it.invokes.all { function -> isLeaf(function) }
            }
            .groupBy { callGroupKey(it) }
            .values
            .forEach { calls ->
                val call = calls.first()
                candidates +=
                    Candidate(
                        calls,
                        header + callContext(call, knownConceptsByNode),
                        "Which ontology operation does the call `${firstLine(call)}` perform?",
                        operationOptions,
                    )
            }
        return candidates
    }

    /**
     * Asks System One for the class of every candidate, at most [MAX_PARALLEL_REQUESTS] at once,
     * and assigns it to all nodes of the candidate if it is one of the [wanted] classes.
     */
    private suspend fun classify(
        candidates: List<Candidate>,
        wanted: Set<OntologyClass>,
    ): List<Assignment> {
        val requests = Semaphore(MAX_PARALLEL_REQUESTS)
        return coroutineScope {
                candidates.map { candidate ->
                    async {
                        requests.withPermit {
                            // Only the wanted classes come with their description: the
                            // alternatives are there so that System One can say "something
                            // else", and their names are enough for that at a fraction of the
                            // tokens (with descriptions, a question took about four times as long)
                            val criteria =
                                candidate.options.associate {
                                    it.simpleName to
                                        if (it in wanted) it.optionText else it.simpleName
                                } +
                                    (NONE to
                                        "something else: none of the listed classes describes it")
                            val answer =
                                client
                                    .decide(
                                        state = candidate.state,
                                        questions =
                                            mapOf(
                                                "class" to
                                                    SystemOneQuestion(
                                                        type = "choice",
                                                        instructions = candidate.instructions,
                                                        criteria = criteria,
                                                    )
                                            ),
                                    )
                                    .answers["class"]
                            val cls =
                                candidate.options.firstOrNull { it.simpleName == answer?.choice }
                            val probability = answer?.probability() ?: 0.0
                            if (
                                cls == null || cls !in wanted || probability < MIN_CLASS_PROBABILITY
                            ) {
                                emptyList()
                            } else {
                                candidate.nodes
                                    .filter { !hasOverlay(it, cls) }
                                    .map {
                                        Assignment(
                                            node = it,
                                            cls = cls,
                                            confidence = probability,
                                            source = "system1",
                                            preselected = probability >= PRESELECT_PROBABILITY,
                                        )
                                    }
                            }
                        }
                    }
                }
            }
            .awaitAll()
            .flatten()
    }

    /** The suggestions of one run, with the links between operations and concepts. */
    private inner class Suggestions {
        private val suggestions = linkedMapOf<String, OverlaySuggestionJSON>()
        /** The suggested concepts by the node they are on. */
        private val conceptsByNode = mutableMapOf<Node, MutableList<OverlaySuggestionJSON>>()
        /**
         * The implied concepts for calls of functions that are not defined in the project, by their
         * class and the name of the called function: all calls of `log.info` share one.
         */
        private val impliedByCallee = mutableMapOf<Pair<String, String>, OverlaySuggestionJSON>()
        /**
         * The operation suggestions with enum arguments that System One still has to fill, by the
         * code of the call, the function it is in and the class: identical calls in the same
         * function get one question. (The same function called elsewhere may need other values,
         * e.g. the log level of a `printf` depends on where it is called.)
         */
        private val enumQuestions =
            linkedMapOf<Triple<String, String?, OntologyClass>, MutableList<String>>()

        /**
         * All suggestions. An implied concept is selected from the start if one of its operations
         * is.
         */
        fun all(): List<OverlaySuggestionJSON> {
            val selectedConcepts =
                suggestions.values
                    .filter { it.kind == "operation" && it.preselected }
                    .mapNotNull { it.conceptSuggestionId }
                    .toSet()
            return suggestions.values
                .map {
                    if (it.source == "auto") it.copy(preselected = it.id in selectedConcepts)
                    else it
                }
                .sortedWith(compareBy({ it.kind != "concept" }, { it.fileName }, { it.startLine }))
        }

        fun addConcept(assignment: Assignment): OverlaySuggestionJSON {
            val suggestion =
                suggestionOf(
                    id = "concept:${assignment.node.id}:${assignment.cls.simpleName}",
                    kind = "concept",
                    assignment = assignment,
                )
            suggestions[suggestion.id] = suggestion
            conceptsByNode.getOrPut(assignment.node) { mutableListOf() } += suggestion
            return suggestion
        }

        fun addOperation(assignment: Assignment) {
            val required = assignment.cls.linkedConcept ?: return
            val call = assignment.node
            val (conceptNodeId, conceptSuggestion) =
                findConcept(call, required) ?: impliedConcept(call, required) ?: return

            val id = "operation:${call.id}:${assignment.cls.simpleName}"
            suggestions[id] =
                suggestionOf(id, "operation", assignment)
                    .copy(
                        conceptNodeId = conceptNodeId,
                        conceptSuggestionId = conceptSuggestion?.id,
                        arguments = graphArguments(assignment.cls, call),
                    )
            if (enumParameters(assignment.cls).isNotEmpty()) {
                enumQuestions.getOrPut(
                    Triple(
                        firstLine(call),
                        call.firstParentOrNull<Function>()?.name?.localName,
                        assignment.cls,
                    )
                ) {
                    mutableListOf()
                } += id
            }
        }

        /**
         * Lets System One choose the enum arguments of the suggested operations, e.g. the
         * `logLevel` of a `LogWrite`. Returns the number of questions asked.
         */
        suspend fun fillEnumArguments(query: String): Int {
            var asked = 0
            for ((key, ids) in enumQuestions) {
                val cls = key.third
                val node = suggestions[ids.first()]?.let { findNode(it.nodeId) } ?: continue
                val parameters = enumParameters(cls)
                val questions =
                    parameters.associate { (name, enumClass) ->
                        name to
                            SystemOneQuestion(
                                type = "choice",
                                instructions =
                                    "Which $name does the ${cls.simpleName} `${firstLine(node)}` have?",
                                criteria =
                                    enumClass.java.enumConstants.associate {
                                        (it as Enum<*>).name to it.name.lowercase()
                                    },
                            )
                    }
                asked += questions.size
                val answers =
                    client
                        .decide(
                            state = "Developer question: ${query.trim()}\n" + callContext(node),
                            questions = questions,
                        )
                        .answers
                val chosen =
                    parameters.mapNotNull { (name, _) ->
                        answers[name]?.choice?.let { SuggestedArgumentJSON(name, it, it) }
                    }
                for (id in ids) {
                    val suggestion = suggestions[id] ?: continue
                    suggestions[id] = suggestion.copy(arguments = suggestion.arguments + chosen)
                }
            }
            return asked
        }

        private val nodesById = mutableMapOf<String, Node>()

        private fun findNode(id: String): Node? = nodesById[id]

        private fun conceptOn(
            place: Node,
            required: KClass<*>,
        ): Pair<String, OverlaySuggestionJSON?>? {
            conceptsByNode[place]
                ?.firstOrNull { required.isSuperclassOf(it.classOf()) }
                ?.let {
                    return it.nodeId to it
                }
            if (place.overlays.any { it is Concept && required.isInstance(it) }) {
                return place.id.toString() to null
            }
            return null
        }

        /**
         * A concept of class [required] for the operation [call]: on the object it is called on, on
         * the called function, on the function the call is in, or on data flowing from the call or
         * into its arguments.
         */
        private fun findConcept(
            call: Node,
            required: KClass<*>,
        ): Pair<String, OverlaySuggestionJSON?>? {
            val directPlaces = buildList {
                ((call as? MemberCall)?.base as? Reference)?.refersTo?.let { add(it) }
                (call as? Call)?.invokes?.filter { it.body != null }?.let { addAll(it) }
                call.firstParentOrNull<Function>()?.let { add(it) }
            }
            for (place in directPlaces) {
                conceptOn(place, required)?.let {
                    return it
                }
            }
            call
                .reachableViaDfg(forward = true) { conceptOn(it, required) != null }
                .firstNotNullOfOrNull { conceptOn(it, required) }
                ?.let {
                    return it
                }
            if (call is Call) {
                for (arg in call.arguments) {
                    arg.reachableViaDfg(forward = false) { conceptOn(it, required) != null }
                        .firstNotNullOfOrNull { conceptOn(it, required) }
                        ?.let {
                            return it
                        }
                }
            }
            return null
        }

        /**
         * A new concept of class [required] for the operation [call]:
         * - on the variable the method is called on (`cipher` for `cipher.encrypt(...)`), unless it
         *   is the receiver of the calling method (`self`, `this`), which stands for the whole
         *   object,
         * - otherwise on the called function, if it is defined in the code,
         * - otherwise one concept for all calls of the same function, on the first of them.
         */
        private fun impliedConcept(
            call: Node,
            required: KClass<*>,
        ): Pair<String, OverlaySuggestionJSON?>? {
            val cls = OntologyCatalog.classes.firstOrNull { it.kClass == required } ?: return null
            if (cls.kClass.isAbstract) return null
            val receiver = (call.firstParentOrNull<Function>() as? Method)?.receiver
            val base =
                ((call as? MemberCall)?.base as? Reference)?.refersTo?.takeIf {
                    (it is Variable || it is Parameter) && it != receiver
                }
            val definedCallee = (call as? Call)?.invokes?.firstOrNull { it.body != null }
            val place = base ?: definedCallee
            val calleeKey = cls.fqn to call.name.toString()
            if (place == null) {
                impliedByCallee[calleeKey]?.let {
                    return it.nodeId to it
                }
            }
            val node = place ?: call
            conceptsByNode[node]
                ?.firstOrNull { it.fqn == cls.fqn }
                ?.let {
                    return it.nodeId to it
                }
            val suggestion =
                addConcept(
                    Assignment(
                        node = node,
                        cls = cls,
                        confidence = null,
                        source = "auto",
                        preselected = false,
                        reason =
                            "Auto-created because `${call.name.localName}` requires a ${cls.simpleName} concept",
                    )
                )
            if (place == null) impliedByCallee[calleeKey] = suggestion
            return suggestion.nodeId to suggestion
        }

        /**
         * The arguments of [cls] for [call] that the graph knows: the arguments of the call for a
         * list of nodes and other concepts whose data flows into the call.
         */
        private fun graphArguments(cls: OntologyClass, call: Node): List<SuggestedArgumentJSON> {
            val parameters =
                cls.kClass.constructors.singleOrNull()?.parameters ?: return emptyList()
            val arguments = mutableListOf<SuggestedArgumentJSON>()
            for (parameter in parameters) {
                val name = parameter.name ?: continue
                if (name == "underlyingNode" || name in LINKED_CONCEPT_PARAMETERS) continue
                val classifier = parameter.type.classifier as? KClass<*> ?: continue
                when {
                    classifier == List::class && call is Call && call.arguments.isNotEmpty() ->
                        arguments +=
                            SuggestedArgumentJSON(
                                name,
                                call.arguments.joinToString(",") { it.id.toString() },
                                call.arguments.joinToString(", ") { firstLine(it) },
                            )
                    Concept::class.isSuperclassOf(classifier) && call is Call -> {
                        val source =
                            call.arguments.firstNotNullOfOrNull { arg ->
                                arg.reachableViaDfg(forward = false) { place ->
                                        place !is Function && conceptOn(place, classifier) != null
                                    }
                                    .firstOrNull()
                            }
                        if (source != null) {
                            arguments +=
                                SuggestedArgumentJSON(
                                    name,
                                    source.id.toString(),
                                    "${firstLine(source)} (${location(source)})",
                                )
                        }
                    }
                }
            }
            return arguments
        }

        private fun suggestionOf(
            id: String,
            kind: String,
            assignment: Assignment,
        ): OverlaySuggestionJSON {
            val node = assignment.node
            nodesById[node.id.toString()] = node
            return OverlaySuggestionJSON(
                id = id,
                kind = kind,
                className = assignment.cls.simpleName,
                fqn = assignment.cls.fqn,
                domain = assignment.cls.domain,
                description = assignment.cls.description,
                nodeId = node.id.toString(),
                fileName = node.location?.artifactLocation?.uri?.path,
                startLine = node.location?.region?.startLine,
                code = firstLine(node),
                confidence = assignment.confidence,
                source = assignment.source,
                preselected = assignment.preselected,
                reason = assignment.reason,
            )
        }

        private fun OverlaySuggestionJSON.classOf(): KClass<*> =
            OntologyCatalog.byFqn(fqn)?.kClass ?: Any::class
    }

    /** The enum parameters of the constructor of [cls], by name. */
    private fun enumParameters(cls: OntologyClass): List<Pair<String, KClass<*>>> =
        cls.kClass.constructors.singleOrNull()?.parameters.orEmpty().mapNotNull { parameter ->
            val classifier = parameter.type.classifier as? KClass<*> ?: return@mapNotNull null
            if (classifier.java.isEnum && parameter.name != null) parameter.name!! to classifier
            else null
        }

    /**
     * Whether [function] only calls functions that are not defined in the project. System One only
     * classifies leaf functions and calls of them: it tends to give a wrapper the class of what it
     * wraps, even if it does not pass on the data. Interprocedural DFG analysis already tracks
     * flows through wrappers to the underlying leaf operation.
     */
    private fun isLeaf(function: Function): Boolean =
        function.calls.none { call -> call.invokes.any { it.body != null && it != function } }

    private fun Node.inScope(allowedFunctions: Set<Function>?): Boolean {
        if (allowedFunctions == null) return true
        val enclosing = firstParentOrNull<Function>() ?: return true // keep top-level / fields
        return enclosing in allowedFunctions
    }

    private fun hasOverlay(node: Node, cls: OntologyClass): Boolean =
        node.overlays.any { it::class == cls.kClass }

    /**
     * Nodes matching [predicate] reachable from [this] along the DFG in at most [DFG_STEPS] steps,
     * using CPG's context- and field-sensitive traversal.
     */
    private fun Node.reachableViaDfg(forward: Boolean, predicate: (Node) -> Boolean): Set<Node> =
        followDFGEdgesUntilHitNodes(
            direction = if (forward) Forward(GraphToFollow.DFG) else Backward(GraphToFollow.DFG),
            scope = Interprocedural(maxSteps = DFG_STEPS),
        ) {
            it != this && predicate(it)
        }

    /**
     * The context of a call for System One. Whether the called function is defined in the project,
     * known but external, or could not be resolved at all is taken from the graph, since an
     * unresolved call (e.g. a method of an object of unknown type) may well be defined in the
     * project.
     */
    private fun callContext(
        call: Node,
        knownConceptsByNode: Map<Node, List<OntologyClass>> = emptyMap(),
    ): String {
        val text = StringBuilder("Call `${firstLine(call)}` at ${location(call)}")
        call.firstParentOrNull<Function>()?.name?.localName?.let { text.append(" in function $it") }
        text.append('.')
        if (call is Call) {
            val name = call.name.localName
            val targets = call.invokes.filter { !it.isInferred }
            val definedTarget = targets.firstOrNull { it.body != null }
            when {
                definedTarget != null -> {
                    text.append(" The called function `$name` is defined in the project.")
                    val body =
                        definedTarget.body?.code?.split(Regex("\\s+"))?.joinToString(" ")?.take(220)
                    if (!body.isNullOrBlank()) text.append(" Callee body: $body")
                }
                targets.isNotEmpty() ->
                    text.append(" The called function `$name` is external (a library function).")
                else -> text.append(" The analysis could not resolve which function is called.")
            }
            if (knownConceptsByNode.isNotEmpty()) {
                val hints = linkedSetOf<String>()
                targets.forEach { fn ->
                    knownConceptsByNode[fn]?.forEach { cls ->
                        hints += "callee `${fn.name.localName}` is ${cls.simpleName}"
                    }
                }
                ((call as? MemberCall)?.base as? Reference)?.refersTo?.let { base ->
                    knownConceptsByNode[base]?.forEach { cls ->
                        hints += "receiver `${base.name.localName}` is ${cls.simpleName}"
                    }
                }
                call.arguments.forEach { arg ->
                    val argName = (arg as? Reference)?.name?.localName ?: firstLine(arg)
                    arg.reachableViaDfg(forward = false) { it in knownConceptsByNode }
                        .forEach { src ->
                            knownConceptsByNode[src]?.forEach { cls ->
                                hints += "argument `$argName` carries ${cls.simpleName}"
                            }
                        }
                }
                if (hints.isNotEmpty()) {
                    text.append(" Known concepts: ${hints.take(5).joinToString("; ")}.")
                }
            }
        }
        return text.toString()
    }

    private fun variableContext(variable: Variable): String {
        val what = if (variable is Field) "Field" else "Variable"
        val text =
            StringBuilder(
                "$what `${firstLine(variable)}` of type ${variable.type.name.localName} at ${location(variable)}"
            )
        variable.firstParentOrNull<Function>()?.name?.localName?.let {
            text.append(" in function $it")
        }
        variable.initializer?.let {
            val init = firstLine(it)
            if (init != firstLine(variable)) text.append(", initialized with `$init`")
        }
        val usages =
            variable.usages
                .mapNotNull { ref -> (ref.astParent as? Call)?.takeIf { ref in it.arguments } }
                .distinct()
                .take(4)
        if (usages.isNotEmpty()) {
            text.append(". Passed as argument to: ")
            text.append(
                usages.joinToString("; ") {
                    "${firstLine(it)} (in ${it.firstParentOrNull<Function>()?.name?.localName})"
                }
            )
        }
        return text.append('.').toString()
    }

    private fun functionContext(function: Function): String {
        val signature =
            "${function.returnTypes.joinToString { it.name.localName }} ${function.name.localName}(" +
                function.parameters.joinToString {
                    "${it.type.name.localName} ${it.name.localName}"
                } +
                ")"
        val calls = function.calls.map { it.name.localName }.distinct()
        val callers =
            function.calledBy
                .mapNotNull { it.firstParentOrNull<Function>()?.name?.localName }
                .distinct()
                .take(4)
        val body = function.body?.code?.split(Regex("\\s+"))?.joinToString(" ")?.take(350)
        return buildString {
            append("Function `$signature` defined at ${location(function)}.")
            if (callers.isNotEmpty()) append(" Called from: ${callers.joinToString(", ")}.")
            append(" Its body calls: ${calls.joinToString(", ").ifEmpty { "nothing" }}.")
            if (!body.isNullOrBlank()) append(" Body: $body")
        }
    }

    private fun firstLine(node: Node): String =
        (node.code ?: node.name.localName).trim().lines().firstOrNull()?.take(160) ?: ""

    private fun location(node: Node): String =
        "${node.location?.artifactLocation?.fileName}:${node.location?.region?.startLine}"
}
