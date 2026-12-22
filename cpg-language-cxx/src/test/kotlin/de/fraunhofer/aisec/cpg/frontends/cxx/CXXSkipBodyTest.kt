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

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.declarations.Method
import de.fraunhofer.aisec.cpg.test.analyze
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tests skipping function bodies via [CXXFrontendConfiguration]. */
class CXXSkipBodyTest {
    private val cTopLevel = Path.of("src", "test", "resources", "c", "skip_body")
    private val cxxTopLevel = Path.of("src", "test", "resources", "cxx", "skip_body")

    @Test
    fun testSkipCFunctionBody() {
        val result =
            analyze(listOf(File("$cTopLevel/skip.c")), cTopLevel, true) {
                it.registerLanguage<CLanguage>()
                it.configureFrontend(
                    CXXLanguageFrontend::class,
                    CXXFrontendConfiguration { function -> function.name.localName == "pruned" },
                )
            }

        val pruned = result.functions["pruned"]
        assertNotNull(pruned)
        assertTrue(pruned.isDefinition)
        assertNull(pruned.body)
        assertEquals(listOf("a", "b"), pruned.parameters.map { it.name.localName })
        assertTrue(result.variables.none { it.name.localName == "sum" })

        val kept = result.functions["kept"]
        assertNotNull(kept)
        assertNotNull(kept.body)

        val call = kept.calls["pruned"]
        assertNotNull(call)
        assertEquals(listOf(pruned), call.invokes)
    }

    @Test
    fun testParseAllBodiesByDefault() {
        val result =
            analyze(listOf(File("$cTopLevel/skip.c")), cTopLevel, true) {
                it.registerLanguage<CLanguage>()
            }

        assertNotNull(result.functions["pruned"]?.body)
        assertNotNull(result.functions["kept"]?.body)
    }

    @Test
    fun testSkipOutOfClassMethodBody() {
        val result =
            analyze(listOf(File("$cxxTopLevel/method.cpp")), cxxTopLevel, true) {
                it.registerLanguage<CPPLanguage>()
                it.configureFrontend(
                    CXXLanguageFrontend::class,
                    CXXFrontendConfiguration { function -> function.name.localName == "add" },
                )
            }

        val add = result.methods { it.name.localName == "add" && it.isDefinition }.singleOrNull()
        assertNotNull(add)
        assertNull(add.body)
        assertEquals(listOf("a", "b"), add.parameters.map { it.name.localName })
        assertTrue(result.variables.none { it.name.localName == "sum" })

        val twice =
            result.methods { it.name.localName == "twice" && it.isDefinition }.singleOrNull()
        assertNotNull(twice)
        assertNotNull(twice.body)

        val call = twice.calls["add"]
        assertNotNull(call)
        assertTrue(call.invokes.isNotEmpty())
        assertTrue(call.invokes.all { it is Method && it.name.localName == "add" })
    }
}
