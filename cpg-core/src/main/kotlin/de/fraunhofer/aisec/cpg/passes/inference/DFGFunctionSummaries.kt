/*
 * Copyright (c) 2024, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg.passes.inference

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.readValue
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import de.fraunhofer.aisec.cpg.IncompatibleSignature
import de.fraunhofer.aisec.cpg.Profile
import de.fraunhofer.aisec.cpg.SignatureMatches
import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.frontends.CastNotPossible
import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.graph.ContextProvider
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.applyMetadata
import de.fraunhofer.aisec.cpg.graph.declarations.*
import de.fraunhofer.aisec.cpg.graph.declarations.Function
import de.fraunhofer.aisec.cpg.graph.edges.flows.Dataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.PartialDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.default
import de.fraunhofer.aisec.cpg.graph.expressions.UnknownMemoryValue
import de.fraunhofer.aisec.cpg.graph.newFunction
import de.fraunhofer.aisec.cpg.graph.newParameter
import de.fraunhofer.aisec.cpg.graph.parseName
import de.fraunhofer.aisec.cpg.graph.returns
import de.fraunhofer.aisec.cpg.graph.types.ObjectType
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.graph.unknownType
import de.fraunhofer.aisec.cpg.helpers.functional.PowersetLattice
import de.fraunhofer.aisec.cpg.helpers.functional.equalLinkedHashSetOf
import de.fraunhofer.aisec.cpg.helpers.identitySetOf
import de.fraunhofer.aisec.cpg.helpers.mapFiltered
import de.fraunhofer.aisec.cpg.matchesSignature
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.PointsToPass
import de.fraunhofer.aisec.cpg.tryCast
import java.io.File
import java.io.InputStream
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * If the user of the library registers one or multiple DFG-function summary files (via
 * [TranslationConfiguration.Builder.registerFunctionSummaries]), this class is responsible for
 * parsing the files, caching the result and adding the respective DFG summaries to the [Function].
 */
class DFGFunctionSummaries {
    private constructor()

    /** Caches a mapping of the [FunctionDeclarationEntry] to a list of its [DFGEntry]. */
    @JsonIgnore val functionToDFGEntryMap = mutableMapOf<FunctionDeclarationEntry, List<DFGEntry>>()

    /**
     * The entries of [functionToDFGEntryMap] that come from a [Profile], with their profile. They
     * only describe functions whose code is not available, so they are not applied to a function
     * with a body, nor to a function that the profile does not declare (see
     * [findFunctionDeclarationEntry]).
     */
    private val profileEntries = mutableMapOf<FunctionDeclarationEntry, Profile>()

    fun hasSummary(function: Function) = function.functionSummary.isNotEmpty()

    fun getLastWrites(function: Function): Map<Node, Set<Function.FSEntry>> =
        function.functionSummary

    /** This function returns a list of [DataflowEntry] from the specified file. */
    private fun addEntriesFromFile(file: File): Map<FunctionDeclarationEntry, List<DFGEntry>> {
        return file.inputStream().use { addEntries(it, file.extension) }
    }

    /**
     * Reads the [DataflowEntry]s from [input]. The format is derived from the [extension] (`yaml`
     * or `yml`, everything else is treated as JSON). Entries for an already known function replace
     * the previous ones. [profile] marks the entries as those of a [Profile].
     */
    private fun addEntries(
        input: InputStream,
        extension: String,
        profile: Profile? = null,
    ): Map<FunctionDeclarationEntry, List<DFGEntry>> {
        val mapper =
            if (extension.lowercase() in listOf("yaml", "yml")) {
                    ObjectMapper(YAMLFactory())
                } else {
                    ObjectMapper(JsonFactory())
                }
                .registerKotlinModule()
        val entries = mapper.readValue<List<DataflowEntry>>(input)
        for (entry in entries) {
            functionToDFGEntryMap[entry.functionDeclaration] = entry.dataFlows
            if (profile != null) {
                profileEntries[entry.functionDeclaration] = profile
            } else {
                profileEntries -= entry.functionDeclaration
            }
        }
        return functionToDFGEntryMap
    }

    /**
     * Adds the DFG edges to the [function] depending on the function summaries which are kept in
     * this object. If no suitable entry was found, this method returns `false`.
     */
    fun DFGPass.addFlowsToFunctionDeclaration(function: Function): Boolean {
        val dfgEntries = findFunctionDeclarationEntry(function) ?: return false
        applyDfgEntryToFunction(function, dfgEntries)
        return true
    }

    fun generateFunctionForEntry(
        contextProvider: ContextProvider,
        language: Language<*>,
        declEntry: FunctionDeclarationEntry,
        summary: List<DFGEntry>,
    ): Function {
        val inferredFunction =
            with(contextProvider) { newFunction(language.parseName(declEntry.methodName)) }
        declEntry.signature?.forEachIndexed { i, typeName ->
            val type =
                if (contextProvider.ctx.typeManager.typeExists(typeName)) {
                    contextProvider.ctx.typeManager.lookupResolvedType(typeName)
                } else {
                    val type = ObjectType(typeName, listOf(), false, language)
                    // Apply our usual metadata, such as scope, code, location, if we have any. Make
                    // sure only to refer by the local name because we will treat types as sort of
                    // references when creating them and resolve them later.
                    type.applyMetadata(contextProvider, typeName, doNotPrependNamespace = true)

                    // Piping it through register type will ensure that we know the type and can
                    // resolve it later
                    // contextProvider.ctx.typeManager.registerType(type)
                    type
                } ?: language.unknownType()
            inferredFunction.parameters +=
                with(contextProvider) { newParameter(Name("param$i"), type) }
        }
        applyDfgEntryToFunction(inferredFunction, summary)
        return inferredFunction
    }

    /**
     * It identifies the "best match" of all [FunctionDeclarationEntry]s stored in the
     * [functionToDFGEntryMap] for the given [functionDecl]. It therefore checks that
     * 1) The languages match
     * 2) The method/function names match
     * 3) If there are multiple entries with different signatures, the signature has to match. If
     *    none of the entries with a signature matches, we take the "default" entry without a
     *    signature.
     * 4) If it's a method (i.e., invoked on an object), we also consider which type of the
     *    receiver/base is the most precise one
     *
     * Entries of a [Profile] ([profileEntries]) are left out if the function or its definition has
     * a body: the code describes the function itself, and a summary would replace what the analysis
     * of that code finds. They are also left out if a registered entry matches, since registered
     * summaries take precedence.
     *
     * This method returns the list of [DFGEntry] for the "best match" or `null` if no entry
     * matches.
     */
    private fun DFGPass.findFunctionDeclarationEntry(functionDecl: Function): List<DFGEntry>? {
        if (functionToDFGEntryMap.isEmpty()) return null

        val language = functionDecl.language
        val methodName = functionDecl.name
        val hasCode = (functionDecl.definition ?: functionDecl).hasBody()

        // The language and the method name have to match. If a signature is specified, it also has
        // to match to the one of the Function, null indicates that we accept everything.
        val candidates =
            functionToDFGEntryMap.keys.filter {
                val profile = profileEntries[it]
                if (profile != null && (hasCode || !profile.declares(functionDecl)))
                    return@filter false
                // The language has to match otherwise the remaining comparison is useless
                if (language.matchesOrDerivesFrom(it.language)) {
                    // Split the name if we have a FQN
                    val entryMethodName = language.parseName(it.methodName)
                    val entryRecord =
                        entryMethodName.parent?.let {
                            typeManager.lookupResolvedType(
                                entryMethodName.parent,
                                language = language,
                            )
                        }
                    methodName.lastPartsMatch(
                        entryMethodName.localName
                    ) && // The local name has to match
                        // If it's a method, the record declaration has to be compatible with the
                        // type of the entry's record declaration. We take the type of the method
                        // name's parent and generate a type from it. We then check if this type is
                        // a supertype
                        (entryRecord == null ||
                            (functionDecl as? Method)
                                ?.recordDeclaration
                                ?.toType()
                                ?.tryCast(entryRecord) != CastNotPossible) &&
                        // The parameter types have to match
                        (it.signature == null ||
                            functionDecl.matchesSignature(
                                it.signature.map { signatureType ->
                                    typeManager.lookupResolvedType(
                                        signatureType,
                                        language = language,
                                    ) ?: functionDecl.unknownType()
                                }
                            ) != IncompatibleSignature)
                } else {
                    false
                }
            }
        val matchingEntries = candidates.filter { it !in profileEntries }.ifEmpty { candidates }

        log.debug(
            "Found {} matching entries for function declaration {} with parameter types {} in {}",
            matchingEntries.size,
            functionDecl.name,
            functionDecl.signatureTypes.map(Node::name),
            functionDecl.scope,
        )

        return if (matchingEntries.size == 1) {
            // Only one entry => We take this one.
            functionToDFGEntryMap[matchingEntries.single()]
        } else if (matchingEntries.filter { it.signature != null }.size == 1) {
            // Only one entry with a matching signature => We take this one.
            functionToDFGEntryMap[matchingEntries.single { it.signature != null }]
        } else if (matchingEntries.isNotEmpty() && matchingEntries.all { it.signature == null }) {
            // Multiple entries without a signature => The one for the most specific language wins,
            // e.g. one for CPPLanguage over one for CLanguage in C++ code. Several for the same
            // language are summaries registered twice, so we take the first one and warn.
            val mostSpecific =
                matchingEntries
                    .groupBy { language.derivationDistance(it.language) ?: Int.MAX_VALUE }
                    .minBy { it.key }
                    .value
            if (mostSpecific.size > 1) {
                log.warn(
                    "Found {} function summaries without a signature for {} in the same " +
                        "language, using the first one: {}",
                    mostSpecific.size,
                    functionDecl.name,
                    mostSpecific.first(),
                )
            }
            functionToDFGEntryMap[mostSpecific.first()]
        } else if (matchingEntries.isNotEmpty()) {
            /* There are multiple matching entries. We use the following routine:
             * First, we filter for existing signatures.
             * Second, we filter for the most precise class.
             * If there are still multiple options, we take the longest signature.
             * If this also didn't help to get a precise result, we iterate through the parameters and take the most precise one. We start with index 0 and count upwards, so if param0 leads to a single result, we're done and other entries won't be considered even if all the remaining parameters are more precise or whatever.
             * If nothing helped to get a unique entry, we pick the first remaining entry and hope it's the most precise one.
             */
            val typeEntryList =
                matchingEntries.mapFiltered({ it.signature != null }) {
                    Pair(
                        language.parseName(it.methodName).parent?.let { it1 ->
                            typeManager.lookupResolvedType(it1, language = language)
                        } ?: language.unknownType(),
                        it,
                    )
                }
            val uniqueTypes = typeEntryList.map { it.first }.distinct()
            val targetType =
                language.parseName(functionDecl.name).parent?.let { it1 ->
                    typeManager.lookupResolvedType(it1, language = language)
                } ?: language.unknownType()

            val mostPreciseType =
                uniqueTypes
                    .map { Pair(it, language.tryCast(targetType, it)) }
                    .minByOrNull { it.second.depthDistance }
                    ?.first

            val mostPreciseClassEntries =
                typeEntryList.mapFiltered({ it.first == mostPreciseType }) { it.second }

            val signatureResults = buildMap {
                for (entry in mostPreciseClassEntries) {
                    val result =
                        functionDecl.matchesSignature(
                            entry.signature?.map {
                                typeManager.lookupResolvedType(it, language = language)
                                    ?: language.unknownType()
                            } ?: listOf()
                        )
                    if (result is SignatureMatches) {
                        put(entry, result)
                    }
                }
            }

            val rankings = signatureResults.entries.map { Pair(it.value.ranking, it.key) }

            // Find the best (lowest) rank and find functions with the specific rank
            val bestRanking = rankings.minBy { it.first }.first
            val list = rankings.mapFiltered({ it.first == bestRanking }) { it.second }

            functionToDFGEntryMap[list.first()]
        } else {
            null
        }
    }

    /**
     * This method parses the [DFGEntry] entries in [dfgEntries] and adds the respective DFG edges
     * between the parameters, receiver and potentially the [functionDeclaration] itself.
     */
    fun applyDfgEntryToFunction(functionDeclaration: Function, dfgEntries: List<DFGEntry>) {
        for (entry in dfgEntries) {
            var srcValueDepth = 1
            var destValueDepth = 1
            var granularity =
                if (entry.dfgType == "partial") PartialDataflowGranularity("hardcoded")
                else default()
            val destNodes: MutableSet<Node> = mutableSetOf()
            val properties = equalLinkedHashSetOf<Any>()
            var subAccessName = ""
            val from: Any? =
                if (entry.from == "function") {
                    functionDeclaration
                } else if (entry.from.startsWith("param")) {
                    try {
                        val e = entry.from.split(".")
                        val paramIndex = e.getOrNull(0)?.removePrefix("param")?.toInt()
                        if (paramIndex != null) {
                            val tmp = functionDeclaration.parameters.getOrNull(paramIndex)
                            if (e.getOrNull(1) == "deref") srcValueDepth = 2
                            tmp
                        } else null
                    } catch (_: NumberFormatException) {
                        null
                    }
                } else if (entry.from.startsWith("NewMemoryAddress")) {
                    Name(entry.from, functionDeclaration.name)
                } else if (entry.from == "base") {
                    (functionDeclaration as? Method)?.receiver
                } else {
                    UnknownMemoryValue(Name(entry.from))
                }
            val to =
                if (entry.to.startsWith("param")) {
                    try {
                        val e = entry.to.split(".")
                        val paramIndex = e.getOrNull(0)?.removePrefix("param")?.toInt()
                        if (e.getOrNull(1) == "deref") destValueDepth = 2
                        else if (e.getOrNull(1) == "address") destValueDepth = 0
                        val paramTo =
                            paramIndex?.let { functionDeclaration.parameters.getOrNull(it) }
                        if (paramTo != null) {
                            destNodes.add(paramTo)
                        }
                        paramTo
                    } catch (_: NumberFormatException) {
                        null
                    }
                } else if (entry.to == "base" && functionDeclaration is Method) {
                    // We'll later in handlePrevDFG fetch the base of the MemberCall, for now we add
                    // the record
                    functionDeclaration.recordDeclaration?.let { destNodes.add(it) }
                    val newGranularity =
                        PartialDataflowGranularity(functionDeclaration.name.localName)
                    // Add a property that this is only a partial write (since it is to the base)
                    properties.add(newGranularity)
                    granularity = newGranularity
                    functionDeclaration.receiver
                } else if (entry.to == "return") {
                    if (functionDeclaration.returns.isNotEmpty())
                        destNodes.addAll(functionDeclaration.returns)
                    else destNodes.add(functionDeclaration)
                    functionDeclaration
                } else if (entry.to.startsWith("return")) {
                    // TODO: It would be nice if we could model the index. Not sure how this is done
                    destNodes.addAll(functionDeclaration.returns)
                    functionDeclaration
                } else {
                    null
                }

            if (from != null && destNodes.isNotEmpty()) {
                destNodes.forEach { destNode ->
                    functionDeclaration.functionSummary
                        .computeIfAbsent(destNode) { identitySetOf() }
                        .add(
                            Function.FSEntry(
                                destValueDepth,
                                from,
                                srcValueDepth,
                                subAccessName,
                                PowersetLattice.Element(
                                    PointsToPass.NodeWithPropertiesKey(destNode, properties)
                                ),
                                equalLinkedHashSetOf(granularity, false),
                            )
                        )
                }
            }

            // TODO: It would make sense to model properties here. Could be the index of a return
            // value, full vs. partial flow or whatever comes to our minds in the future
            // We can't currently draw the edges between ParameterMemoryValues here because we don't
            // yet have them, so we do this in handleEmptyFunction in the pointsToPass
            // Note: When we have a Name for a memoryAddress that does not yet exist, we need to
            // draw the DFG edge later in writeEntry()
            if (destValueDepth == 1 && srcValueDepth == 1)
                to?.let {
                    (from as? Node)?.nextDFGEdges += Dataflow(from, it, granularity = granularity)
                }
        }
    }

    /**
     * This class summarizes a data flow entry. Consists of the [functionDeclaration] for which it
     * is relevant and a list [dataFlows] of data flow summaries.
     *
     * This is the same JSON shape the summary input files use (see [addEntries]), so the serialized
     * form of the function summaries is human-readable and matches the input format.
     *
     * [profileName] records whether the entry came from a [Profile] (and which one), so the profile
     * association can be restored on deserialization via [fromEntries].
     */
    data class DataflowEntry(
        val functionDeclaration: FunctionDeclarationEntry = FunctionDeclarationEntry(),
        val dataFlows: List<DFGEntry> = listOf(),
        val profileName: String? = null,
    )

    /**
     * The serialized form of all parsed function summary entries. Used by
     * [TranslationConfiguration] to round-trip the summaries without the original input files.
     * Entries that came from a [Profile] carry its name in [DataflowEntry.profileName] so the
     * profile association can be restored by [fromEntries].
     */
    val entries: List<DataflowEntry>
        get() =
            functionToDFGEntryMap.entries.map {
                DataflowEntry(it.key, it.value, profileEntries[it.key]?.name)
            }

    /** This class is used to identify the [Function] of interest for the specified flows. */
    data class FunctionDeclarationEntry(
        /** The FQN of the [Language] for which this flow is relevant. */
        val language: String = "",
        /** The FQN of the [Function] or [Method]. */
        val methodName: String = "",
        /**
         * The signature of the [Function]. We use a list of the FQN of the [Type]s of parameter.
         * This is optional and if not specified, we perform the matching only based on the
         * [methodName].
         */
        val signature: List<String>? = null,
    )

    /** Represents a data flow entry. */
    data class DFGEntry(
        /**
         * The start of the DFG edge. Can be a parameter (`paramX`, where X is a number), or `base`.
         */
        val from: String = "",
        /**
         * The end of the DFG edge. Can be a parameter (`paramX`, where X is a number), `base`, or
         * the return value (`returnX`, where X is optional and a number indicating an index).
         */
        val to: String = "",
        /**
         * A property which can give us more information. Currently, it's ignored, but it would make
         * sense to add e.g. partial flows based on PR 1421.
         */
        val dfgType: String = "",
    )

    companion object {
        /** Generates a [DFGFunctionSummaries] object from the given [files]. */
        fun fromFiles(files: List<File>): DFGFunctionSummaries {
            val dfgFunctionSummaries = DFGFunctionSummaries()
            files.forEach { dfgFunctionSummaries.addEntriesFromFile(it) }
            return dfgFunctionSummaries
        }

        /**
         * Rebuilds a [DFGFunctionSummaries] from previously serialized [entries] (see
         * [DFGFunctionSummaries.entries]). Used during config deserialization to restore the parsed
         * summaries without the original input files.
         *
         * The profile association is preserved: entries that carry a [DataflowEntry.profileName]
         * are matched against [profiles] and restored in the [profileEntries] map, so the matching
         * logic continues to skip profile entries for functions whose code is available.
         *
         * Entries whose [DataflowEntry.profileName] does not match any active profile are treated
         * as plain (non-profile) entries — the profile may have been removed from the config.
         */
        fun fromEntries(
            entries: List<DataflowEntry>,
            profiles: List<Profile> = listOf(),
        ): DFGFunctionSummaries {
            val dfgFunctionSummaries = DFGFunctionSummaries()
            val profilesByName = profiles.associateBy { it.name }
            for (entry in entries) {
                dfgFunctionSummaries.functionToDFGEntryMap[entry.functionDeclaration] =
                    entry.dataFlows
                val profile = entry.profileName?.let { profilesByName[it] }
                if (profile != null) {
                    dfgFunctionSummaries.profileEntries[entry.functionDeclaration] = profile
                }
            }
            return dfgFunctionSummaries
        }

        /**
         * Generates a [DFGFunctionSummaries] object from the summaries of the [profiles] and the
         * [files]. The [files] are read last, so they override the summaries of a profile.
         */
        fun fromProfilesAndFiles(profiles: List<Profile>, files: List<File>): DFGFunctionSummaries {
            val dfgFunctionSummaries = DFGFunctionSummaries()
            for (profile in profiles) {
                for (resource in profile.functionSummaries) {
                    val stream = profile.classLoader.getResourceAsStream(resource)
                    if (stream == null) {
                        log.error(
                            "Could not find function summaries {} of profile {}",
                            resource,
                            profile.name,
                        )
                        continue
                    }
                    stream.use {
                        dfgFunctionSummaries.addEntries(
                            it,
                            resource.substringAfterLast('.'),
                            profile = profile,
                        )
                    }
                }
            }
            files.forEach { dfgFunctionSummaries.addEntriesFromFile(it) }
            return dfgFunctionSummaries
        }

        val log: Logger = LoggerFactory.getLogger(DFGFunctionSummaries::class.java)
    }
}

/**
 * Returns `true` if [function] can be one of the functions that this profile summarizes: a function
 * (not a method) that is declared globally or in one of the [Profile.summaryNamespaces].
 */
private fun Profile.declares(function: Function): Boolean =
    function !is Method &&
        function.name.parent.let { it == null || it.toString() in summaryNamespaces }

/**
 * Returns `true` if this language class or one of its superclasses matches [targetLanguageName].
 *
 * This allows function summaries configured for a base language (e.g., `CLanguage`) to also match
 * derived languages (e.g., `CPPLanguage`).
 *
 * For backwards compatibility, both fully qualified class names and simple class names are
 * supported, since existing summary YAMLs may use entries such as `CPPLanguage`.
 */
private fun Language<*>.matchesOrDerivesFrom(targetLanguageName: String): Boolean =
    derivationDistance(targetLanguageName) != null

/**
 * The number of superclasses between this language class and the one [targetLanguageName] names (0
 * if it is this language's class itself), or `null` if it is none of them. See
 * [matchesOrDerivesFrom] for the names.
 */
private fun Language<*>.derivationDistance(targetLanguageName: String): Int? {
    var currentClass: Class<*>? = this.javaClass
    var distance = 0

    while (currentClass != null) {
        if (
            currentClass.name == targetLanguageName || currentClass.simpleName == targetLanguageName
        ) {
            return distance
        }
        currentClass = currentClass.superclass
        distance++
    }

    return null
}
