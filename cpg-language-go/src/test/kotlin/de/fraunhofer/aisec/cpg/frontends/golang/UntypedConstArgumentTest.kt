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
package de.fraunhofer.aisec.cpg.frontends.golang

import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.passes.SymbolResolver
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A Go constant declared without an explicit type is untyped and converts implicitly to any type it
 * is representable in, so passing a package-level `const bpTagData = 0x40` (default type `int`) to
 * a `uint8` parameter is legal, even though `int` is wider than `uint8`. Without recognizing this,
 * the call looked like a narrowing conversion and resolved to an inferred stub instead of the real
 * function.
 */
class UntypedConstArgumentTest {

    private fun analyzeFixture() =
        analyze(
            listOf(
                Path.of("src", "test", "resources", "golang").resolve("untyped_const.go").toFile()
            ),
            Path.of("src", "test", "resources", "golang"),
            true,
        ) {
            it.registerLanguage<GoLanguage>()
            it.configurePass<SymbolResolver>(
                SymbolResolver.Configuration(includeAllOverrides = true)
            )
        }

    @Test
    fun testUntypedConstConvertsToNarrowerParameter() {
        val result = analyzeFixture()
        assertNotNull(result)

        val call =
            result.functions["callWithUntypedConst"]?.calls?.singleOrNull {
                it.name.localName == "writeCountedTag"
            }
        assertNotNull(call, "callWithUntypedConst should contain the writeCountedTag(...) call")

        println("  invokes = ${call.invokes.map { "${it.name} inferred=${it.isInferred}" }}")
        assertTrue(
            call.invokes.any { !it.isInferred && it.body != null },
            "the call must reach the real writeCountedTag, resolved to: " +
                "${call.invokes.map { "${it.name} inferred=${it.isInferred}" }}",
        )
    }
}
