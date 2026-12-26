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
package de.fraunhofer.aisec.codyze.console

import de.fraunhofer.aisec.cpg.frontends.cxx.CPPLanguage
import de.fraunhofer.aisec.cpg.graph.*
import de.fraunhofer.aisec.cpg.serialization.enclosingStatement
import de.fraunhofer.aisec.cpg.test.analyze
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Checks which statement the nodes of a function belong to, see [enclosingStatement]. */
class StatementGraphIntegrationTest {
    private val file = File("src/integrationTest/resources/statements/statements.cpp")

    private val translationUnit by lazy {
        analyze(listOf(file), file.parentFile.toPath(), true) { it.registerLanguage<CPPLanguage>() }
            .components
            .flatMap { it.translationUnits }
            .single()
    }

    /** The first line of the code of the statement that [code] in [line] belongs to. */
    private fun statementOf(line: Int, code: String): String {
        val node =
            assertNotNull(
                translationUnit.nodeAt(regionOf(file, code, line)),
                "No node for '$code' in line $line",
            )
        return node.enclosingStatement().code.orEmpty().lineSequence().first().trim()
    }

    @Test
    fun testStatements() {
        // The initializer of a global variable belongs to the variable
        assertEquals("global = f()", statementOf(3, "f()"))
        // The parameters of a function and their default values belong to its header
        assertEquals("int h(int x, int y = g()) {", statementOf(5, "y"))
        assertEquals("int h(int x, int y = g()) {", statementOf(5, "g()"))
        // The variables of a declaration and their initializers belong to the declaration
        assertEquals("int a = x + 1, b = y;", statementOf(6, "x + 1"))
        assertEquals("int a = x + 1, b = y;", statementOf(6, "b"))
        // The header of a loop belongs to the loop, its body consists of statements of their own
        assertEquals("for (int i = 0; i < a; i++) {", statementOf(7, "i < a"))
        assertEquals("b += i;", statementOf(8, "i"))
        // The condition belongs to the if, a body without braces is a statement of its own
        assertEquals("if (a > b)", statementOf(10, "a > b"))
        assertEquals("a = b;", statementOf(11, "b"))
        // A catch clause is a statement of its own, not a part of the try statement
        assertEquals("a = f();", statementOf(13, "f()"))
        assertEquals("catch (int e) {", statementOf(14, "e"))
        assertEquals("a = e;", statementOf(15, "e"))
        assertEquals("return a;", statementOf(17, "a"))
    }
}
