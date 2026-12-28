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
package de.fraunhofer.aisec.cpg.frontends.cxx

import de.fraunhofer.aisec.cpg.TranslationConfiguration
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.passes.DFGPass
import de.fraunhofer.aisec.cpg.passes.EvaluationOrderGraphPass
import de.fraunhofer.aisec.cpg.passes.ImportResolver
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.passes.TypeHierarchyResolver
import de.fraunhofer.aisec.cpg.passes.TypeResolver
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Tests that translation is deterministic: translating the same source files multiple times in the
 * same JVM produces graphs with identical node counts, edge counts, and node fingerprints.
 *
 * Without deterministic [IdentitySet] iteration, the [SymbolResolver] and [TypeResolver] create
 * different inference nodes across runs because [IdentityHashMap] iteration order (used internally
 * by [IdentitySet]) depends on [System.identityHashCode], which varies with object memory layout.
 *
 * The deterministic unit test for [IdentitySet] itself is in
 * `cpg-core/.../helpers/IdentitySetTest.testIteratorReturnsInsertionOrder`.
 */
class DeterminismTest {

    private val sampleFiles =
        listOf(
            "lambdas.cpp",
            "recordstmt.cpp",
            "access_control.cpp",
            "using.cpp",
            "objcreation.cpp",
            "alias.cpp",
            "explicit_type_conversion.cpp",
            "parenthesis.cpp",
            "functiondecl.cpp",
            "static_semantics.cpp",
        )

    private data class GraphSnapshot(
        val nodeCount: Int,
        val edgeCount: Int,
        /** Sorted list of fingerprints, so duplicate node names are caught, not just count. */
        val fingerprints: List<String>,
    )

    private fun snapshot(result: TranslationResult): GraphSnapshot {
        val nodes = result.allChildrenWithOverlays<Node>()
        val edges = IdentitySet<Edge<*>>()
        nodes.forEach { n -> edges.addAll(n.edges<Edge<*>>()) }
        return GraphSnapshot(
            nodes.size,
            edges.size,
            nodes
                .map {
                    "${it::class.java.simpleName}|${it.name}|${it.location?.region?.startLine ?: -1}"
                }
                .sorted(),
        )
    }

    private fun buildConfig(withSymbolResolver: Boolean): TranslationConfiguration {
        val files = sampleFiles.map { File("src/test/resources/cxx/$it") }
        val builder =
            TranslationConfiguration.builder()
                .sourceLocations(files)
                .topLevel(File("src/test/resources/cxx"))
                .loadIncludes(true)
                .disableCleanup()
                .failOnError(true)
                .registerLanguage<CPPLanguage>()
                .registerPass<TypeHierarchyResolver>()
        if (withSymbolResolver) {
            builder.registerPass<SymbolResolver>()
        }
        builder
            .registerPass<ImportResolver>()
            .registerPass<DFGPass>()
            .registerPass<EvaluationOrderGraphPass>()
            .registerPass<TypeResolver>()
        return builder.build()
    }

    private fun translate(withSymbolResolver: Boolean): GraphSnapshot =
        TranslationManager.builder()
            .config(buildConfig(withSymbolResolver))
            .build()
            .analyze()
            .get()
            .let { snapshot(it) }

    /**
     * Translates the same C++ files 10 times without the SymbolResolver (only TypeHierarchyResolver
     * + TypeResolver) and asserts every run produces the same graph.
     *
     * The TypeResolver iterates [TypeManager.resolvedTypes] (an IdentitySet) and triggers type
     * inference via typeObservers (also IdentitySets). Without deterministic iteration, different
     * inference nodes are created across runs.
     */
    @Test
    fun testTypeResolverDeterminism() {
        val n = 10
        val snapshots = (1..n).map { translate(withSymbolResolver = false) }

        val first = snapshots.first()
        snapshots.forEachIndexed { i, s ->
            assertEquals(first.nodeCount, s.nodeCount, "node count differs in run ${i + 1}")
            assertEquals(first.edgeCount, s.edgeCount, "edge count differs in run ${i + 1}")
            assertEquals(first.fingerprints, s.fingerprints, "fingerprints differ in run ${i + 1}")
        }
    }

    /**
     * Translates the same C++ files 10 times with the full pass pipeline (including SymbolResolver)
     * and asserts every run produces the same graph.
     *
     * The SymbolResolver iterates typeObservers (IdentitySets) to propagate types and triggers
     * function/record inference. Without deterministic iteration, different inference nodes (e.g.
     * inferred Constructors, Parameters) are created across runs.
     */
    @Test
    fun testSymbolResolverDeterminism() {
        val n = 10
        val snapshots = (1..n).map { translate(withSymbolResolver = true) }

        val first = snapshots.first()
        snapshots.forEachIndexed { i, s ->
            assertEquals(first.nodeCount, s.nodeCount, "node count differs in run ${i + 1}")
            assertEquals(first.edgeCount, s.edgeCount, "edge count differs in run ${i + 1}")
            assertEquals(first.fingerprints, s.fingerprints, "fingerprints differ in run ${i + 1}")
        }
    }
}
