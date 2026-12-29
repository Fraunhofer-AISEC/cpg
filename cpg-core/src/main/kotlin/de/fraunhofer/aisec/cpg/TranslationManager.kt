/*
 * Copyright (c) 2021, Fraunhofer AISEC. All rights reserved.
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
package de.fraunhofer.aisec.cpg

import de.fraunhofer.aisec.cpg.frontends.*
import de.fraunhofer.aisec.cpg.frontends.LanguageFrontend
import de.fraunhofer.aisec.cpg.frontends.SupportsNewParse
import de.fraunhofer.aisec.cpg.frontends.SupportsParallelParsing
import de.fraunhofer.aisec.cpg.frontends.TranslationException
import de.fraunhofer.aisec.cpg.graph.Component
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.scopes.GlobalScope
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.helpers.Benchmark
import de.fraunhofer.aisec.cpg.passes.executePassesSequentially
import de.fraunhofer.aisec.cpg.sarif.toLocation
import java.io.File
import java.io.PrintWriter
import java.lang.reflect.InvocationTargetException
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.absolute
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.math.max
import kotlin.reflect.full.findAnnotation
import kotlin.time.DurationUnit
import org.slf4j.LoggerFactory

/** Main entry point for all source code translation for all language front-ends. */
class TranslationManager
private constructor(
    /**
     * Returns the current (immutable) configuration of this TranslationManager.
     *
     * @return the configuration
     */
    val config: TranslationConfiguration
) {
    private val isCancelled = AtomicBoolean(false)

    /**
     * Kicks off the analysis and reports progress through [callbacks].
     *
     * @param ctx The [TranslationContext] to use for the analysis. If none is provided, a new one
     *   is created.
     * @param callbacks Callback(s) that are notified after frontend parsing and after each pass.
     * @return a [CompletableFuture] with the [TranslationResult].
     */
    fun analyze(
        ctx: TranslationContext? = null,
        callbacks: Collection<TranslationProgressCallback>? = null,
    ): CompletableFuture<TranslationResult> {
        // We wrap the analysis in a CompletableFuture, i.e. in an async task.
        return CompletableFuture.supplyAsync {
            analyzeNonAsync(ctx = ctx ?: TranslationContext(config), callbacks = callbacks)
        }
    }

    private fun analyzeNonAsync(
        ctx: TranslationContext,
        callbacks: Collection<TranslationProgressCallback>?,
    ): TranslationResult {
        var executedFrontends = setOf<LanguageFrontend<*, *>>()

        // Build a new translation result
        val result = TranslationResult(this, ctx)
        // Compute the execution plan up front (components + ordered pass steps). The frontend
        // portion is filled in after runFrontends, once the file→frontend mapping is known. The
        // plan is storable, so a serialized snapshot carries which passes already ran.
        result.executionPlan = ExecutionPlan.fromConfig(ctx.config)

        val outerBench =
            Benchmark(TranslationManager::class.java, "Translation into full graph", false, result)

        var succeeded = false
        try {
            // Parse Java/C/CPP files
            val bench = Benchmark(this.javaClass, "Executing Language Frontend", false, result)
            executedFrontends = runFrontends(ctx, result)
            callbacks?.forEach { callback ->
                runCatching { callback.afterFrontends(ctx, result, executedFrontends) }
                    .onFailure {
                        log.warn(
                            "Progress callback {} failed after frontend execution",
                            callback::class.simpleName ?: callback.javaClass.simpleName,
                            it,
                        )
                    }
            }
            ctx.executedFrontends.addAll(executedFrontends)
            // Record the frontends that ran in the plan. This part of the plan can only be
            // determined during the file walk (file → language/frontend), not at config time.
            result.executionPlan?.let { plan ->
                plan.frontendsExecuted = true
                plan.frontends =
                    executedFrontends
                        .map {
                            FrontendPlan(
                                it.language::class.java.name,
                                it::class.java.name,
                                emptyList(),
                            )
                        }
                        .toMutableList()
            }
            bench.addMeasurement()

            // If the caller requested a stop after the frontend phase, return early without
            // running passes. frontendsExecuted is true only if the whole phase completed
            // (AfterFrontend with componentName == null); if a specific component was requested,
            // runFrontends returned early and the phase is incomplete.
            val sp = ctx.config.stopPoint
            if (sp is TranslationPoint.AfterFrontend) {
                result.executionPlan?.frontendsExecuted = sp.componentName == null
                succeeded = true
                return result
            }

            executePassesSequentially(ctx, result, executedFrontends, callbacks)
            succeeded = true
        } catch (ex: TranslationException) {
            throw CompletionException(ex)
        } finally {
            outerBench.addMeasurement()
            if (!config.disableCleanup) {
                log.debug("Cleaning up {} Frontends", executedFrontends.size)

                executedFrontends.forEach { it.cleanup() }
            } else if (succeeded) {
                // Frontends (and thus the shared ctx/ScopeManager) were kept alive, so this
                // result remains usable by addSource afterwards. Only mark it live if analysis
                // actually completed -- a partially-failed run must not look safely reusable.
                result.isLive = true
            }
        }

        // ensure LoC is non-zero for division in average time per LoC
        log.info(
            "Translated {} LoC in total ({} / LoC)",
            result.stats.totalLinesOfCode,
            (outerBench.duration / max(result.stats.totalLinesOfCode, 1)).toString(
                DurationUnit.MILLISECONDS,
                decimals = 3,
            ),
        )

        return result
    }

    fun isCancelled(): Boolean {
        return isCancelled.get()
    }

    /**
     * Requests that the currently running (or a subsequent) pass execution loop -- whether the
     * batch driver ([de.fraunhofer.aisec.cpg.passes.executePassesSequentially]) or the incremental
     * one ([de.fraunhofer.aisec.cpg.runDirtyPasses]) -- stop processing further passes as soon as
     * it next checks [TranslationResult.isCancelled], instead of running the remaining queued
     * passes to completion. Already-completed work is not rolled back; the [TranslationResult]
     * returned by [analyze] (or the one passed to `runDirtyPasses`) simply reflects however much
     * was processed before the cancellation was observed. Irreversible: there is no way to resume
     * or un-cancel this [TranslationManager].
     */
    fun cancel() {
        isCancelled.set(true)
    }

    /**
     * Parses all language files using the respective [LanguageFrontend] and creates the initial set
     * of AST nodes.
     *
     * @param result the translation result that is being mutated
     * @param ctx the translation context
     * @throws TranslationException if the language front-end runs into an error and
     *   [TranslationConfiguration.failOnError]
     * * is `true`.
     */
    @Throws(TranslationException::class)
    fun runFrontends(
        ctx: TranslationContext,
        result: TranslationResult,
    ): Set<LanguageFrontend<*, *>> {
        val usedFrontends = mutableSetOf<LanguageFrontend<*, *>>()

        // If loadIncludes is active, the files stored in the include paths are made available for
        // conditional analysis by providing them to the frontends over the
        // [TranslationContext.additionalSources] list.
        if (ctx.config.loadIncludes) {
            ctx.config.includePaths.forEach {
                ctx.additionalSources.addAll(extractAdditionalSources(it.toFile()))
            }
        }

        var useParallelFrontends = ctx.config.useParallelFrontends

        for (sc in ctx.config.softwareComponents.keys) {
            // When resuming, skip components that already exist in the result (their files
            // were already parsed in the original run).
            if (result.components.any { it.name.toString() == sc }) {
                continue
            }
            val component = Component()
            component.name = Name(sc)
            component.location = with(ctx) { component.topLevel()?.toPath()?.toLocation() }
            result.addComponent(component)

            var sourceLocations: List<File> = ctx.config.softwareComponents[sc] ?: listOf()

            val list =
                sourceLocations.flatMap { file ->
                    if (file.isDirectory) {
                        val files =
                            file
                                .walkTopDown()
                                .onEnter { !it.name.startsWith(".") }
                                .filter { it.isFile && !it.name.startsWith(".") }
                                .filter {
                                    ctx.config.exclusionPatternsByString.none { pattern ->
                                        it.absolutePath.contains(pattern)
                                    }
                                }
                                .filter {
                                    ctx.config.exclusionPatternsByRegex.none { pattern ->
                                        pattern.containsMatchIn(it.absolutePath)
                                    }
                                }
                                .toList()
                        files
                    } else {
                        // Retrieve the file's language based on the available languages of the
                        // result
                        val language = with(ctx) { file.language }
                        val frontendClass = language?.frontend
                        val supportsParallelParsing =
                            frontendClass?.findAnnotation<SupportsParallelParsing>()?.supported !=
                                false

                        // By default, the frontends support parallel parsing. But the
                        // SupportsParallelParsing annotation can be set to false and force
                        // to disable it.
                        if (useParallelFrontends && !supportsParallelParsing) {
                            log.warn(
                                "Parallel frontends are not yet supported for the language frontend ${frontendClass.simpleName}"
                            )
                            useParallelFrontends = false
                        }
                        listOf(file)
                    }
                }
            if (ctx.config.useUnityBuild) {
                // A unity build replaces all source files with a single generated file that does
                // nothing but `#include` them. Every declaration therefore reaches the frontend
                // through an inclusion, and frontends skip included content unless
                // TranslationConfiguration.loadIncludes is set - which would leave us with an
                // essentially empty graph. Since that combination is never what anyone wants, and
                // its symptom (an analysis that silently finds nothing) is needlessly hard to
                // diagnose, say so explicitly.
                if (!ctx.config.loadIncludes) {
                    log.warn(
                        "A unity build was requested, but loadIncludes is disabled. Since a unity build " +
                            "consists only of include directives, the resulting graph will be empty. " +
                            "Enable loadIncludes to use a unity build."
                    )
                }

                // If we only have C files in the list, we need to make sure that our unity build is
                // also a .c file
                val cFiles = list.filter { it.extension == "c" }
                val cOnly = cFiles.size == list.size

                val tmpFile =
                    Files.createTempFile(
                            "compile",
                            if (cOnly) {
                                ".c"
                            } else {
                                ".cpp"
                            },
                        )
                        .toFile()
                tmpFile.deleteOnExit()

                PrintWriter(tmpFile).use { writer ->
                    list.forEach { file ->
                        val cxxExtensions = listOf("c", "cpp", "cc", "cxx")
                        if (cxxExtensions.contains(file.extension)) {
                            ctx.config.topLevels[sc]?.let {
                                val topLevel = it.toPath()
                                writer.write(
                                    """
#include "${topLevel.relativize(file.toPath())}"

"""
                                        .trimIndent()
                                )
                            }
                                ?: run {
                                    writer.write(
                                        """
#include "${file.absolutePath}"

"""
                                            .trimIndent()
                                    )
                                }
                        }
                    }
                }

                sourceLocations = listOf(tmpFile)
                ctx.config.compilationDatabase?.addIncludePath(
                    tmpFile,
                    ctx.config.compilationDatabase.allIncludePaths,
                )
            } else {
                sourceLocations = list
            }

            usedFrontends.addAll(
                if (useParallelFrontends) {
                    parseParallel(component, result, ctx, sourceLocations)
                } else {
                    parseSequentially(component, result, ctx, sourceLocations)
                }
            )

            // Collects all used languages used in the main analysis code
            result.usedLanguages.addAll(sourceLocations.mapNotNull { with(ctx) { it.language } })

            // If the caller requested a stop after this specific component's frontend parsing,
            // return early. The remaining components and include-path processing are deferred to
            // a later resume call.
            val sp = ctx.config.stopPoint
            if (sp is TranslationPoint.AfterFrontend && sp.componentName == sc) {
                return usedFrontends
            }
        }

        // Adds all languages provided as additional sources that may be relevant in the main code
        result.usedLanguages.addAll(
            ctx.additionalSources.mapNotNull { with(ctx) { it.relative.language } }
        )

        result.usedLanguages.filterIsInstance<HasBuiltins>().forEach { hasBuiltins ->
            // Includes a file in the analysis, if relative to its rootpath it matches the name of
            // a builtins file candidate.
            val builtinsCandidates = hasBuiltins.builtinsFileCandidates
            ctx.additionalSources
                .filter { builtinsCandidates.contains(it.relative) }
                .forEach { ctx.importedSources.add(it) }
        }

        // A set of processed files from [TranslationContext.additionalSources] that is used as
        // negative to the
        // worklist in ctx.importedSources it is used to filter out files that were already
        // processed and to
        // detect if new files were analyzed.
        val processedAdditionalSources: MutableList<AdditionalSource> = mutableListOf()

        do {
            val oldProcessedSize = processedAdditionalSources.size

            // Distribute all files by their root path prefix, parse them in individual component
            // named like their rootPath local name
            ctx.config.includePaths.forEach { includePath ->
                val unprocessedFilesInIncludePath =
                    ctx.importedSources
                        .filter { !processedAdditionalSources.contains(it) }
                        .filter { it.includePath == includePath.toFile().canonicalFile }
                if (unprocessedFilesInIncludePath.isNotEmpty()) {
                    val compName = Name(includePath.name)
                    var component = result.components.firstOrNull { it.name == compName }
                    if (component == null) {
                        component = Component()
                        component.name = compName
                        component.location = includePath.toLocation()
                        result.addComponent(component)
                        ctx.config.topLevels[includePath.name] = includePath.toFile()
                    }

                    usedFrontends.addAll(
                        if (useParallelFrontends) {
                            parseParallel(
                                component,
                                result,
                                ctx,
                                unprocessedFilesInIncludePath.map { it.absolute },
                            )
                        } else {
                            parseSequentially(
                                component,
                                result,
                                ctx,
                                unprocessedFilesInIncludePath.map { it.absolute },
                            )
                        }
                    )
                    processedAdditionalSources.addAll(unprocessedFilesInIncludePath)
                }
            }
            // If the last run added files to the processed list, we do another run
        } while (processedAdditionalSources.size > oldProcessedSize)

        return usedFrontends
    }

    /**
     * Extracts all files from the given include path as an [AdditionalSource]. If the path is a
     * directory, all files in the directory are returned. If the path is a single file, the file
     * itself is returned.
     */
    private fun extractAdditionalSources(includePath: File): List<AdditionalSource> {
        return when {
            !includePath.exists() -> listOf()
            includePath.isDirectory ->
                includePath.walkTopDown().toList().map {
                    AdditionalSource(it.relativeTo(includePath), includePath.canonicalFile)
                }
            else ->
                listOf(
                    AdditionalSource(includePath.relativeTo(includePath), includePath.canonicalFile)
                )
        }
    }

    private fun parseParallel(
        component: Component,
        result: TranslationResult,
        globalCtx: TranslationContext,
        sourceLocations: Collection<File>,
    ): Set<LanguageFrontend<*, *>> {
        val usedFrontends = mutableSetOf<LanguageFrontend<*, *>>()

        log.info("Parallel parsing started")
        val futures = mutableListOf<CompletableFuture<LanguageFrontend<*, *>?>>()
        val parallelContexts = mutableListOf<TranslationContext>()

        val futureToFile: MutableMap<CompletableFuture<LanguageFrontend<*, *>?>, File> =
            IdentityHashMap()

        for (sourceLocation in sourceLocations) {
            // Build a new translation context for this parallel parsing process. We need to do this
            // until we can use a single scope manager concurrently. We can re-use the global
            // configuration and type manager.
            val ctx =
                TranslationContext(globalCtx.config, globalCtx.typeManager).also {
                    it.currentComponent = component
                }
            parallelContexts.add(ctx)

            val future =
                CompletableFuture.supplyAsync {
                    try {
                        return@supplyAsync parse(component, result, ctx, globalCtx, sourceLocation)
                    } catch (e: TranslationException) {
                        throw RuntimeException("Error parsing $sourceLocation", e)
                    }
                }

            futures.add(future)
            futureToFile[future] = sourceLocation
        }

        for (future in futures) {
            try {
                val f = future.get()
                if (f != null) {
                    handleCompletion(result, usedFrontends, futureToFile[future], f)
                }
            } catch (e: InterruptedException) {
                log.error("Error parsing ${futureToFile[future]}", e)
                Thread.currentThread().interrupt()
            } catch (e: ExecutionException) {
                log.error("Error parsing ${futureToFile[future]}", e)
                // We previously called Thread.currentThread().interrupt here, however
                // it is unsure, why. Therefore, instead of just removing this line, we
                // "disabled" it and left this comment here for future generations. If
                // we see that it is really not needed we can remove it completely at some
                // point.
                // Thread.currentThread().interrupt()
            }
        }

        val b =
            Benchmark(
                TranslationManager::class.java,
                "Merging type and scope information to final context",
            )

        // We want to merge everything into the final scope manager of the result
        globalCtx.scopeManager.mergeFrom(parallelContexts.map { it.scopeManager })
        b.stop()

        log.info("Parallel parsing completed")

        return usedFrontends
    }

    @Throws(TranslationException::class)
    private fun parseSequentially(
        component: Component,
        result: TranslationResult,
        ctx: TranslationContext,
        sourceLocations: Collection<File>,
    ): Set<LanguageFrontend<*, *>> {
        val usedFrontends = mutableSetOf<LanguageFrontend<*, *>>()

        for (sourceLocation in sourceLocations) {
            ctx.currentComponent = component
            val f = parse(component, result, ctx, ctx, sourceLocation)
            if (f != null) {
                handleCompletion(result, usedFrontends, sourceLocation, f)
            }
        }

        return usedFrontends
    }

    private fun handleCompletion(
        result: TranslationResult,
        usedFrontends: MutableSet<LanguageFrontend<*, *>>,
        sourceLocation: File?,
        f: LanguageFrontend<*, *>,
    ) {
        usedFrontends.add(f)

        // remember which frontend parsed each file
        val sfToFe =
            result.scratch.computeIfAbsent(TranslationResult.SOURCE_LOCATIONS_TO_FRONTEND) {
                mutableMapOf<String, String>()
            } as MutableMap<String, String>
        sourceLocation?.name?.let { sfToFe[it] = f.javaClass.simpleName }
    }

    @Throws(TranslationException::class)
    private fun parse(
        component: Component,
        result: TranslationResult,
        ctx: TranslationContext,
        globalCtx: TranslationContext,
        sourceLocation: File,
    ): LanguageFrontend<*, *>? {
        log.info("Parsing {}", sourceLocation.absolutePath)

        var frontend: LanguageFrontend<*, *>? = null
        try {
            frontend = getFrontend(sourceLocation, ctx, globalCtx)

            if (frontend == null) {
                log.error("Found no parser frontend for ${sourceLocation.name}")

                if (config.failOnError) {
                    throw TranslationException(
                        "Found no parser frontend for ${sourceLocation.name}"
                    )
                }
                return null
            }

            // Check, if the frontend supports the new API
            val tu =
                if (frontend is SupportsNewParse) {
                    // Read the file contents and supply it to the frontend. This gives us a chance
                    // to do some statistics here, for example on the lines of code. For now, we
                    // just print it, in a future PR we will gather this information and consolidate
                    // it.
                    val path = sourceLocation.toPath().absolute()
                    val content = path.readText()
                    val linesOfCode = content.linesOfCode

                    log.info("{} has {} LoC", path, linesOfCode)

                    val tu = frontend.parse(content, path)

                    // Add the LoC. This needs to be synchronized on the stats object, because of
                    // parallel parsing
                    synchronized(result.stats) { result.stats.totalLinesOfCode += linesOfCode }
                    tu
                } else {
                    frontend.parse(sourceLocation)
                }
            component.addTranslationUnit(tu)
        } catch (ex: TranslationException) {
            log.error("An error occurred during parsing of ${sourceLocation.name}: ${ex.message}")
            if (config.failOnError) {
                throw ex
            }
        }
        return frontend
    }

    /**
     * Incrementally adds [file] to [component] of an already completed [result], without re-running
     * the full translation. This is intended for cases where new source code is discovered after
     * [analyze] has already produced a graph, e.g. a dynamically loaded file.
     *
     * Only the frontend/parsing step is performed here: the returned [TranslationUnit] is parsed
     * with a fresh, single-use [LanguageFrontend] (see [LanguageFrontend] docs on why frontends
     * must not be reused), added to [component], and its declarations are merged into the shared
     * [TranslationContext.scopeManager] of [result]. No [de.fraunhofer.aisec.cpg.passes.Pass] is
     * executed as part of this call; that is the responsibility of a later, dirty-marking-aware
     * re-run of the pass pipeline.
     *
     * What this call does do, via [updateIncrementally]: every new function-like declaration is
     * marked dirty for [de.fraunhofer.aisec.cpg.passes.SymbolResolver], and if it matches (by
     * symbol) a pre-existing inferred stub, every stale call site that still invokes that stub has
     * its stale `invokes`/DFG edges removed (and its enclosing function marked dirty), so that a
     * later partial pass re-run has a correct starting point instead of phantom edges alongside the
     * new declaration.
     *
     * This function is not thread-safe: it mutates the shared [TranslationContext.scopeManager] of
     * [result] directly (unlike parallel frontend parsing, which gives every thread its own
     * [ScopeManager] and merges afterwards). Do not call this concurrently for the same [result],
     * or concurrently with a pass run on it.
     *
     * @param result a [TranslationResult] previously returned by [analyze], where [analyze] was
     *   called on a [config] with [TranslationConfiguration.disableCleanup] set to `true`. This is
     *   required because otherwise the frontends (and, depending on the frontend, other state
     *   needed for further parsing) are torn down right after [analyze] returns.
     * @param component the [Component] that [file] belongs to. Must already be part of [result].
     * @throws IllegalStateException if [result] was not produced by a [TranslationManager] with
     *   [TranslationConfiguration.disableCleanup] set.
     * @throws IllegalArgumentException if [component] is not part of [result].
     * @throws TranslationException if no frontend could be found for [file], or parsing fails and
     *   [TranslationConfiguration.failOnError] is `true`.
     */
    @Throws(TranslationException::class)
    fun addSource(result: TranslationResult, component: Component, file: File): TranslationUnit? =
        addSourceCommon(result, component, file.name) { ctx ->
            val frontend =
                getFrontend(file, ctx, ctx)
                    ?: throw TranslationException("Found no parser frontend for ${file.name}")

            // Note: we deliberately do NOT call frontend.cleanup() here (unlike runFrontends'
            // handling of frontends created for the initial analyze() call). Some frontends'
            // cleanup() clears JVM-wide static state (e.g. JavaLanguageFrontend.cleanup() calling
            // the static JavaParserFacade.clearInstances()), which would affect other still-alive
            // frontend instances in the same JVM. The frontend created above is single-use and
            // about to go out of scope anyway, so we just let it be garbage collected.
            if (frontend is SupportsNewParse) {
                val path = file.toPath().absolute()
                val content = path.readText()
                frontend.parse(content, path) to content.linesOfCode
            } else {
                frontend.parse(file) to null
            }
        }

    /**
     * Incrementally adds [content] (located at [path]) to [component] of an already completed
     * [result]. This is the [SupportsNewParse] counterpart of [addSource] for callers that have
     * in-memory source code rather than a [File] on disk, e.g. a dynamically generated snippet.
     *
     * [path] is required (unlike [SupportsNewParse.parse]'s optional path) because it is the only
     * way we have to determine which registered [de.fraunhofer.aisec.cpg.frontends.Language] (and
     * therefore which frontend) is responsible for [content].
     *
     * See [addSource] for the remaining semantics (liveness requirement, no passes executed,
     * thread-safety, etc).
     *
     * @throws IllegalStateException if [result] was not produced by a [TranslationManager] with
     *   [TranslationConfiguration.disableCleanup] set.
     * @throws IllegalArgumentException if [component] is not part of [result].
     * @throws TranslationException if no frontend could be found for [path], the frontend does not
     *   support [SupportsNewParse], or parsing fails and [TranslationConfiguration.failOnError] is
     *   `true`.
     */
    @Throws(TranslationException::class)
    fun addSource(
        result: TranslationResult,
        component: Component,
        content: String,
        path: Path,
    ): TranslationUnit? =
        addSourceCommon(result, component, path.toString()) { ctx ->
            val file = path.toFile()
            val frontend =
                getFrontend(file, ctx, ctx)
                    ?: throw TranslationException("Found no parser frontend for $path")
            if (frontend !is SupportsNewParse) {
                throw TranslationException(
                    "Frontend ${frontend.javaClass.simpleName} does not support parsing in-memory content"
                )
            }

            // See addSource(File) for why we deliberately don't call frontend.cleanup() here.
            frontend.parse(content, path) to content.linesOfCode
        }

    /**
     * Incrementally adds [content] to [component] of an already completed [result], using
     * [language] directly to determine the frontend. This is the [Language]-based counterpart of
     * [addSource] for callers that already know the target [Language] and have no (real or
     * synthetic) file [Path] to derive it from, e.g. content associated with a language by other
     * means than a file extension.
     *
     * See [addSource] for the remaining semantics (liveness requirement, no passes executed,
     * thread-safety, etc).
     *
     * @throws IllegalStateException if [result] was not produced by a [TranslationManager] with
     *   [TranslationConfiguration.disableCleanup] set.
     * @throws IllegalArgumentException if [component] is not part of [result], or if [language] is
     *   not one of the [de.fraunhofer.aisec.cpg.TranslationContext.availableLanguages] of
     *   [result]'s [TranslationContext].
     * @throws TranslationException if no frontend could be instantiated for [language], the
     *   frontend does not support [SupportsNewParse], or parsing fails and
     *   [TranslationConfiguration.failOnError] is `true`.
     */
    @Throws(TranslationException::class)
    fun addSource(
        result: TranslationResult,
        component: Component,
        content: String,
        language: Language<*>,
    ): TranslationUnit? {
        // Language is itself a graph Node, so an arbitrary caller-constructed instance would
        // become a duplicate node distinct from the one already used everywhere else in the
        // graph; require the canonical instance registered on this ctx (see
        // TranslationContext.availableLanguage). Note: Language.equals compares only by class, so
        // an identity check is required here -- a separately constructed instance of the same
        // Language class would otherwise incorrectly pass an "in" (equals-based) check.
        require(result.finalCtx.availableLanguages.any { it === language }) {
            "language must be one of result.finalCtx.availableLanguages, e.g. obtained via " +
                "ctx.availableLanguage<T>(), not a separately constructed instance"
        }

        return addSourceCommon(result, component, "content for ${language.name}") { ctx ->
            val frontend =
                newFrontendOrNull(language, ctx)
                    ?: throw TranslationException(
                        "Found no parser frontend for language ${language.name}"
                    )
            if (frontend !is SupportsNewParse) {
                throw TranslationException(
                    "Frontend ${frontend.javaClass.simpleName} does not support parsing in-memory content"
                )
            }

            // See addSource(File) for why we deliberately don't call frontend.cleanup() here.
            frontend.parse(content, path = null) to content.linesOfCode
        }
    }

    /**
     * Shared skeleton of the [addSource] overloads: validates [result]/[component] (see
     * [checkLive]/[requireComponent]), points the shared context at [component], invokes [parse] to
     * obtain the new [TranslationUnit] (and, if non-null, the line count to add to [result]'s
     * stats), wires the unit into [component], and runs [updateIncrementally] bookkeeping.
     * [TranslationException] thrown by [parse] is logged (annotated with [sourceDescription]) and
     * either rethrown or swallowed depending on [TranslationConfiguration.failOnError], matching
     * [addSource]'s documented behavior.
     */
    private fun addSourceCommon(
        result: TranslationResult,
        component: Component,
        sourceDescription: String,
        parse: (ctx: TranslationContext) -> Pair<TranslationUnit, Int?>,
    ): TranslationUnit? {
        checkLive(result)
        requireComponent(result, component)

        val ctx = result.finalCtx
        // Mirrors parseSequentially, which also points the shared ctx at the component that is
        // currently being parsed before invoking the frontend.
        ctx.currentComponent = component

        return try {
            val (tu, linesOfCode) = parse(ctx)
            linesOfCode?.let { synchronized(result.stats) { result.stats.totalLinesOfCode += it } }
            component.addTranslationUnit(tu)
            updateIncrementally(result, tu)
            tu
        } catch (ex: TranslationException) {
            log.error("An error occurred during parsing of $sourceDescription: ${ex.message}")
            if (config.failOnError) {
                throw ex
            }
            null
        }
    }

    /**
     * Ensures that [result] was produced by an [analyze] run with
     * [TranslationConfiguration.disableCleanup] enabled, which keeps its frontends (and thus the
     * shared [TranslationContext.scopeManager]) alive, which [addSource] relies on.
     *
     * Note: this deliberately checks [TranslationResult.isLive] rather than `this.config`, since
     * [result] may not have been produced by this particular [TranslationManager] instance.
     */
    private fun checkLive(result: TranslationResult) {
        check(result.isLive) {
            "addSource requires a TranslationResult produced by analyze() with disableCleanup() " +
                "enabled so that frontend/scope manager state survives after analyze() returns."
        }
    }

    /** Ensures that [component] is actually part of [result], as [addSource] requires. */
    private fun requireComponent(result: TranslationResult, component: Component) {
        require(component in result.components) {
            "component must already be part of result.components"
        }
    }

    private fun getFrontend(
        file: File,
        ctx: TranslationContext,
        globalCtx: TranslationContext,
    ): LanguageFrontend<*, *>? {
        // Retrieve the languages based on the global ctx, so that all frontends share the same
        // language instances.
        //
        // Once we address https://github.com/Fraunhofer-AISEC/cpg/issues/2109 we can remove the
        // globalCtx parameter
        val language = with(globalCtx) { file.language }

        return language?.let { newFrontendOrNull(it, ctx) }
    }

    /**
     * Constructs a new frontend for [language] via [Language.newFrontend], returning `null` (and
     * logging) instead of throwing if the frontend could not be instantiated, e.g. because it has
     * no accessible no-arg-equivalent constructor. [InstantiationException],
     * [IllegalAccessException], [InvocationTargetException], and [NoSuchMethodException] are all
     * [ReflectiveOperationException]s; other exceptions propagate.
     */
    private fun newFrontendOrNull(
        language: Language<*>,
        ctx: TranslationContext,
    ): LanguageFrontend<*, *>? {
        return try {
            language.newFrontend(ctx)
        } catch (e: ReflectiveOperationException) {
            log.error("Could not instantiate language frontend {}", language.frontend.simpleName, e)
            null
        }
    }

    /**
     * An additional source file that was originally part of [TranslationConfiguration.includePaths]
     * and that is potentially included in the analysis.
     *
     * To make it easier for language frontends to match specific patterns on this file, e.g.,
     * whether its path is corresponding to a package structure, we provide a path (relative to the
     * original include path).
     */
    data class AdditionalSource(val relative: File, val includePath: File) {
        /**
         * Returns the absolute path of this [AdditionalSource] by resolving the relative path
         * against the include path.
         */
        val absolute: File
            get() = includePath.resolve(relative).canonicalFile
    }

    /**
     * Resumes a previously stopped (or serialized-and-deserialized) [TranslationResult] to
     * completion.
     *
     * Two use cases:
     * - **UC4 — re-execute the whole plan**: reset all [PassStep]s in
     *   [TranslationResult.executionPlan] to [StepState.PENDING], then call this function. Every
     *   pass runs again from scratch, producing a fresh graph (useful after patching the graph
     *   between runs).
     * - **UC5 — resume after a persisted snapshot**: the [ExecutionPlan] was serialized with DONE
     *   markers for the passes that already ran. Just call this function; only the not-yet-DONE
     *   steps execute, so the graph continues exactly where it left off.
     *
     * By default, any [TranslationPoint] that caused the translation to stop is *cleared*: resume
     * means "continue to completion", not "stop again at the same point". Without this, a
     * [TranslationPoint.BeforePass] would re-trigger on every resume since the targeted pass is
     * still PENDING. Pass a non-null [resumePoint] to set a *new* translation point for this resume
     * run instead.
     *
     * If the frontend phase did not complete ([ExecutionPlan.frontendsExecuted] != `true`),
     * [runFrontends] is called first for components not already present in [result] (components
     * whose name is already in [result.components] are skipped). Then
     * [de.fraunhofer.aisec.cpg.passes.executePassesSequentially] runs the remaining pass steps.
     *
     * @param result a [TranslationResult] previously returned by [analyze] (possibly serialized and
     *   deserialized) whose [TranslationResult.executionPlan] is set; resume() will fail if it is
     *   null (e.g. a snapshot whose plan could not be restored).
     * @param resumePoint an optional new [TranslationPoint] to stop at during this resume. `null`
     *   (default) clears any previous translation point and runs to completion.
     * @return [result], mutated in place.
     */
    fun resume(
        result: TranslationResult,
        resumePoint: TranslationPoint? = null,
    ): TranslationResult {
        val ctx = result.finalCtx
        val plan =
            result.executionPlan
                ?: error(
                    "resume() will fail because the snapshot has no execution plan; there is " +
                        "no record of which passes already ran."
                )

        // Apply the effective stop point only for the duration of this resume, without mutating
        // the shared config beyond it: resume means "continue from where we stopped", not "stop
        // again at the same point". Restoring the original holder in a finally keeps the config
        // usable for a later analyze()/resume() even if resume throws.
        val config = ctx.config
        val originalHolder = config.translationPointHolder
        config.translationPointHolder = resumePoint?.let { TranslationPointHolder(it) }
        try {
            if (plan.frontendsExecuted != true) {
                val newFrontends = runFrontends(ctx, result)
                ctx.executedFrontends.addAll(newFrontends)
                plan.frontendsExecuted = true
                plan.frontends =
                    ctx.executedFrontends
                        .map {
                            FrontendPlan(
                                it.language::class.java.name,
                                it::class.java.name,
                                emptyList(),
                            )
                        }
                        .toMutableList()
            }

            executePassesSequentially(ctx, result, ctx.executedFrontends)
            return result
        } finally {
            config.translationPointHolder = originalHolder
        }
    }

    class Builder {
        private var config: TranslationConfiguration? = null

        fun config(config: TranslationConfiguration): Builder {
            this.config = config
            return this
        }

        fun build(): TranslationManager {
            return TranslationManager(config ?: TranslationConfiguration.builder().build())
        }
    }

    companion object {
        internal val log = LoggerFactory.getLogger(TranslationManager::class.java)

        @JvmStatic
        fun builder(): Builder {
            return Builder()
        }
    }
}

/**
 * This function loops through the list of [Type] nodes and updates the [Type.scope] of all nodes
 * that have a [GlobalScope] as their scope to [newGlobalScope].
 *
 * This is needed because we currently have multiple global scopes (one per [ScopeManager]) and we
 * need to update all types with the merged global scope.
 */
private fun MutableList<Type>.updateGlobalScope(newGlobalScope: GlobalScope?) {
    for (type in this) {
        if (type.scope is GlobalScope) {
            type.scope = newGlobalScope
        }

        type.secondOrderTypes.updateGlobalScope(newGlobalScope)
    }
}

/**
 * This returns a VERY trivial count of the lines of code (mainly just the line count). This can be
 * extended to a real LoC algorithm at some point.
 */
val String.linesOfCode: Int
    get() {
        return this.count { it == '\n' }
    }
