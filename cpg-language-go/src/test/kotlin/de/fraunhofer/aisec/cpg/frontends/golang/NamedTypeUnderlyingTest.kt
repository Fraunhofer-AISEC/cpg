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
import de.fraunhofer.aisec.cpg.graph.types.*
import de.fraunhofer.aisec.cpg.test.*
import java.nio.file.Path
import kotlin.test.*

class NamedTypeUnderlyingTest {
    @Test
    fun testUnderlyingTypeSurvivesInterfaceSatisfaction() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val result =
            analyze(listOf(topLevel.resolve("named_type_underlying.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(result)

        val rec = result.records["main.PADataSequence"]
        assertNotNull(rec)
        println("  kind=${rec.kind}")
        println("  superTypes=${rec.superTypes.map { it.name }}")
        println("  toType().superTypes=${rec.toType().superTypes.map { it.name }}")
        println("  underlyingType=${rec.toType().underlyingType?.name}")

        // PADataSequence satisfies Stringer; the point of the fixture is that this must not come
        // at the cost of its slice-ness, i.e. it must keep its underlying []int available too.
        assertTrue(
            rec.toType().superTypes.any { it.name.localName == "Stringer" },
            "PADataSequence must still satisfy Stringer",
        )
        val underlying = assertIs<PointerType>(rec.toType().underlyingType)
        assertTrue(underlying.isArray, "PADataSequence's underlying type must still be a slice")
        assertLocalName("int", underlying.elementType)

        // Ranging over a value of this named slice type must yield an element of the underlying
        // type (int), not leave it untyped -- otherwise `total += pa` could not be matched and the
        // call graph through `use` would stop here, the same failure mode map subscripting has
        // (see MapSubscriptTest).
        val fn = result.functions["use"]
        assertNotNull(fn)
        val pa = fn.variables.firstOrNull { it.name.localName == "pa" }
        assertNotNull(pa, "expected the range variable 'pa'")
        println("  range var 'pa' type=${pa.type.name}")
        assertLocalName("int", pa.type)
    }
}
