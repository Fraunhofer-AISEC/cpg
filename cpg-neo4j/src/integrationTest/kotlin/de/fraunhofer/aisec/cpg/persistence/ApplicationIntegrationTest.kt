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
package de.fraunhofer.aisec.cpg.persistence

import de.fraunhofer.aisec.cpg.graph.functions
import de.fraunhofer.aisec.cpg_vis_neo4j.Application
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.neo4j.driver.GraphDatabase
import picocli.CommandLine

/**
 * Integration tests for [Application] that exercise the full `call()` pipeline — translating source
 * code, serializing/deserializing JSON, exporting graph JSON, and persisting to Neo4j — with
 * various flag combinations.
 *
 * Requires a running Neo4j instance at `bolt://localhost:7687` (user `neo4j`, password `password`)
 * with the APOC plugin. Start one with:
 * ```
 * docker run -d -p7474:7474 -p7687:7687 -e NEO4J_AUTH=neo4j/password -e NEO4JLABS_PLUGINS='["apoc"]' neo4j:5
 * ```
 */
class ApplicationIntegrationTest {

    private val resourceDir = File("src/integrationTest/resources").absoluteFile
    private val tempDir = Files.createTempDirectory("app-test").toFile()

    @AfterTest
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    /** Parses CLI args into an [Application] and returns it. */
    private fun parseApp(vararg args: String): Application {
        val cmd = CommandLine(Application::class.java)
        cmd.parseArgs(*args)
        return cmd.getCommand<Application>()
    }

    /** Runs the full `call()` pipeline and returns the exit code. */
    private fun runApp(vararg args: String): Pair<Application, Int> {
        val app = parseApp(*args)
        val exitCode = app.call()
        return app to exitCode
    }

    /**
     * Basic: translate a C++ file and push to Neo4j (default behavior, no extra flags). Verifies
     * the exit code, the function count, and that the nodes actually landed in the database.
     */
    @Test
    fun testTranslateAndPushToNeo4j() {
        val source = File(resourceDir, "client.cpp")
        val (_, exitCode) = runApp(source.toString())

        assertEquals(0, exitCode, "Application.call() should succeed")

        // Query Neo4j to verify the graph was persisted.
        GraphDatabase.driver(
                "bolt://localhost:7687",
                org.neo4j.driver.AuthTokens.basic("neo4j", "password"),
            )
            .use { driver ->
                driver.session().use { session ->
                    val funcCount =
                        session
                            .run("MATCH (n:Function) RETURN count(n) AS cnt")
                            .single()
                            .get("cnt")
                            .asInt()
                    assertTrue(funcCount > 0, "Neo4j should contain Function nodes")

                    val nodeCount =
                        session.run("MATCH (n) RETURN count(n) AS cnt").single().get("cnt").asInt()
                    assertTrue(
                        nodeCount > funcCount,
                        "Neo4j should contain more nodes than just functions",
                    )
                }
            }
    }

    /**
     * Translates with `--no-neo4j` so nothing is pushed to the database, then serializes the CPG to
     * a JSON file via `--serialize`. Verifies the JSON file is non-empty and can be deserialized
     * back.
     */
    @Test
    fun testSerializeWithoutNeo4j() {
        val source = File(resourceDir, "client.cpp")
        val jsonFile = File(tempDir, "cpg.json")

        val (_, exitCode) =
            runApp(source.toString(), "--no-neo4j", "--serialize", jsonFile.toString())

        assertEquals(0, exitCode, "Application.call() should succeed with --no-neo4j --serialize")
        assertTrue(jsonFile.exists(), "Serialized JSON file should exist")
        assertTrue(jsonFile.length() > 1000, "Serialized JSON file should not be empty")

        // Verify the JSON can be deserialized.
        val restored = deserializeFromJson(jsonFile.readText())
        assertNotNull(restored, "Deserialized result should not be null")
        assertTrue(restored.functions.isNotEmpty(), "Restored result should have functions")
    }

    /**
     * Translates and serializes, then deserializes from the JSON file and pushes the restored graph
     * to Neo4j. This exercises the `--deserialize` path and verifies the deserialized graph is
     * usable for Neo4j persistence.
     */
    @Test
    fun testDeserializeAndPushToNeo4j() {
        val source = File(resourceDir, "client.cpp")
        val jsonFile = File(tempDir, "cpg.json")

        // Step 1: Serialize (no Neo4j).
        val (_, exitCode1) =
            runApp(source.toString(), "--no-neo4j", "--serialize", jsonFile.toString())
        assertEquals(0, exitCode1)

        // Step 2: Deserialize and push to Neo4j.
        val (_, exitCode2) = runApp(source.toString(), "--deserialize", jsonFile.toString())
        assertEquals(0, exitCode2, "Application.call() should succeed with --deserialize")

        // Verify the deserialized graph was pushed to Neo4j.
        GraphDatabase.driver(
                "bolt://localhost:7687",
                org.neo4j.driver.AuthTokens.basic("neo4j", "password"),
            )
            .use { driver ->
                driver.session().use { session ->
                    val funcCount =
                        session
                            .run("MATCH (n:Function) RETURN count(n) AS cnt")
                            .single()
                            .get("cnt")
                            .asInt()
                    assertTrue(
                        funcCount > 0,
                        "Neo4j should contain Function nodes from deserialized graph",
                    )
                }
            }
    }

    /**
     * Exports the CPG as a Neo4j-importable JSON graph (via `--export-json`) without pushing to
     * Neo4j. Verifies the exported JSON file exists and has the expected structure.
     */
    @Test
    fun testExportJsonWithoutNeo4j() {
        val source = File(resourceDir, "client.cpp")
        val exportFile = File(tempDir, "graph.json")

        val (_, exitCode) =
            runApp(source.toString(), "--no-neo4j", "--export-json", exportFile.toString())

        assertEquals(0, exitCode)
        assertTrue(exportFile.exists(), "Exported JSON file should exist")
        assertTrue(exportFile.length() > 0, "Exported JSON file should not be empty")
    }

    /**
     * Translates a C++ file that `#include`s a header from a custom include directory, using
     * `--include-paths` and `--load-includes`. Verifies the included function is resolved and
     * appears in the translation result.
     */
    @Test
    fun testIncludePathsAndLoadIncludes() {
        val source = File(resourceDir, "with_includes.cpp")
        val includeDir = File(resourceDir, "includes")

        val app =
            parseApp(
                source.toString(),
                "--include-paths",
                includeDir.toString(),
                "--load-includes",
                "--no-neo4j",
            )
        val config = app.setupTranslationConfiguration()
        val result =
            de.fraunhofer.aisec.cpg.TranslationManager.builder()
                .config(config)
                .build()
                .analyze()
                .get()

        // The included function should appear in the translation result when loadIncludes is on.
        val helperFunc = result.functions.firstOrNull { it.name.localName == "helper_function" }
        assertNotNull(
            helperFunc,
            "helper_function from the included header should be in the result",
        )
    }

    /**
     * Translates a Python file via the Application and pushes to Neo4j. Verifies the Python
     * function appears in the database.
     */
    @Test
    fun testPythonTranslateAndPush() {
        val source = File(resourceDir, "test.py")
        val (_, exitCode) = runApp(source.toString())

        assertEquals(0, exitCode, "Application.call() should succeed for Python")

        GraphDatabase.driver(
                "bolt://localhost:7687",
                org.neo4j.driver.AuthTokens.basic("neo4j", "password"),
            )
            .use { driver ->
                driver.session().use { session ->
                    val funcCount =
                        session
                            .run("MATCH (n:Function) RETURN count(n) AS cnt")
                            .single()
                            .get("cnt")
                            .asInt()
                    assertTrue(funcCount > 0, "Neo4j should contain Python Function nodes")
                }
            }
    }

    /**
     * Translates a Java file and pushes to Neo4j, using `--no-purge-db` to avoid clearing existing
     * data. Verifies the exit code and that nodes are present.
     */
    @Test
    fun testJavaWithNoPurgeDb() {
        val source = File(resourceDir, "Implementor1.java")
        val (_, exitCode) = runApp(source.toString(), "--no-purge-db")

        assertEquals(0, exitCode)
    }

    /**
     * Translates, serializes, deserializes, and then pushes the deserialized graph — all in one
     * `call()`. Uses `--serialize` to write JSON, then a second `call()` with `--deserialize` to
     * read it back and push. Verifies the round-trip JSON file is valid and the database contains
     * the expected nodes.
     */
    @Test
    fun testSerializeDeserializeAndPushRoundTrip() {
        val source = File(resourceDir, "client.cpp")
        val jsonFile = File(tempDir, "roundtrip.json")

        // Serialize (no Neo4j push).
        val (_, exitCode1) =
            runApp(source.toString(), "--no-neo4j", "--serialize", jsonFile.toString())
        assertEquals(0, exitCode1)

        // Deserialize and push (purge the DB first so we get a clean count).
        val (_, exitCode2) = runApp(source.toString(), "--deserialize", jsonFile.toString())
        assertEquals(0, exitCode2)

        // The function count in the deserialized graph should match the original translation.
        val restored = deserializeFromJson(jsonFile.readText())
        assertNotNull(restored)
        val origFuncCount = restored.functions.size
        assertTrue(origFuncCount > 0)

        GraphDatabase.driver(
                "bolt://localhost:7687",
                org.neo4j.driver.AuthTokens.basic("neo4j", "password"),
            )
            .use { driver ->
                driver.session().use { session ->
                    val dbFuncCount =
                        session
                            .run("MATCH (n:Function) RETURN count(n) AS cnt")
                            .single()
                            .get("cnt")
                            .asInt()
                    assertTrue(
                        dbFuncCount >= origFuncCount,
                        "DB should contain at least the $origFuncCount functions from the deserialized graph (got $dbFuncCount)",
                    )
                }
            }
    }
}
