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
package de.fraunhofer.aisec.cpg.frontends.golang

import de.fraunhofer.aisec.cpg.evaluation.SizeEvaluator
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.graph.types.PointerType
import de.fraunhofer.aisec.cpg.test.analyze
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TypeTest {
    @Test
    fun testTypeNameConfusion() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val result =
            analyze(listOf(topLevel.resolve("type_loop.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(result)

        val types = result.finalCtx.typeManager.resolvedTypes
        assertEquals(3, types.size)
        assertEquals(
            listOf("fmt.fmt", "fmt.some", "fmt.some"),
            types.map { it.name.toString() }.sorted(),
        )
    }

    @Test
    fun testFixedSizeArrayLength() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val result =
            analyze(listOf(topLevel.resolve("fixed_size_array.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(result)

        val buf = result.variables["buf"]
        assertNotNull(buf)

        val type = buf.type as? PointerType
        assertNotNull(type, "expected buf's type to be a PointerType")
        assertTrue(type.isArray)

        val arrayLength = type.arrayLength
        assertNotNull(arrayLength, "expected a fixed-size array to populate arrayLength")
        assertEquals(32, (arrayLength.evaluate(SizeEvaluator()) as? Number)?.toInt())
    }

    @Test
    fun testArrayLengthNullForNamedConstant() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val result =
            analyze(listOf(topLevel.resolve("fixed_size_array.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(result)

        val named = result.variables["named"]
        assertNotNull(named)

        val type = named.type as? PointerType
        assertNotNull(type, "expected named's type to be a PointerType")
        assertEquals(
            null,
            type.arrayLength,
            "a named-constant length (`[N]byte`) can't be resolved from a Type, so it must be " +
                "left null rather than attaching an expression that will never resolve",
        )
    }

    @Test
    fun testArrayLengthNullForEllipsisLength() {
        val topLevel = Path.of("src", "test", "resources", "golang")
        val result =
            analyze(listOf(topLevel.resolve("fixed_size_array.go").toFile()), topLevel, true) {
                it.registerLanguage<GoLanguage>()
            }
        assertNotNull(result)

        val ellipsis = result.variables["ellipsis"]
        assertNotNull(ellipsis)

        val type = ellipsis.type as? PointerType
        assertNotNull(type, "expected ellipsis's type to be a PointerType")
        assertEquals(
            null,
            type.arrayLength,
            "[...]byte{...}'s length is an *ast.Ellipsis, not a constant expression -- it must " +
                "be left null rather than becoming a ProblemExpression",
        )
    }
}
