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

import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.getAvailableConcepts
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.getAvailableOperations
import de.fraunhofer.aisec.cpg.ai.mcp.mcpserver.tools.utils.linkedConceptClass
import de.fraunhofer.aisec.cpg.graph.concepts.Concept
import de.fraunhofer.aisec.cpg.graph.concepts.Operation
import java.util.Properties
import kotlin.reflect.KClass

private const val ONTOLOGY_PACKAGE = "de.fraunhofer.aisec.cpg.graph.concepts.ontology"

/**
 * Curated code-level domains for System One classification and ranking.
 *
 * The full CPG ontology contains ~250 classes, many of which model cloud infrastructure, hardware,
 * or organizational compliance (e.g. `AwarenessTraining`, `QPU`, `GeoRedundancy`, `VMImage`) that
 * rarely appear in application source code. Restricting the catalog to these 10 source-code domains
 * lets step 1a of `rankClasses` score all domains in a single batched pass instead of 3 passes over
 * ~80 fragmented domains.
 *
 * Includes the `linkedConcept` base classes (`Logging`, `Authenticity`, `Http`, `DatabaseStorage`,
 * `Memory`, `Cipher`, `Secret`, `Configuration`, `File`, `BlockStorage`, `ProtectedAsset`, `Input`)
 * so implied concepts can always be resolved; [OntologyCatalog.leaves] still filters out
 * superclasses when offering options to System One.
 */
private val CODE_DOMAINS: Map<String, Set<String>> =
    mapOf(
        "Logging" to setOf("Logging", "LogWrite", "LogGet", "LogOutput"),
        "Credentials" to
            setOf("Secret", "CreateSecret", "GetSecret", "Certificate", "Token", "KeyVault"),
        "Cryptography" to
            setOf(
                "Cipher",
                "Encrypt",
                "Decryption",
                "CryptographicHash",
                "KeyDerivationFunction",
                "MessageAuthenticationCode",
                "InitializationVector",
                "Padding",
                "AtRestEncryption",
                "DiskEncryption",
                "CreateEncryptedDisk",
                "UnlockEncryptedDisk",
            ),
        "Authentication" to
            setOf(
                "Authenticity",
                "Authenticate",
                "AuthorizeJwt",
                "IssueJwt",
                "ValidateJwt",
                "JwtAuthentication",
                "TokenBasedAuthentication",
                "PasswordBasedAuthentication",
                "CertificateBasedAuthentication",
                "OTPBasedAuthentication",
                "SingleSignOn",
                "NoAuthentication",
            ),
        "Authorization" to
            setOf("CheckAccess", "RBAC", "ABAC", "ProtectedAsset", "Policy", "EqualityCheck"),
        "Networking" to
            setOf(
                "Http",
                "HttpClient",
                "HttpRequest",
                "HttpRequestContext",
                "HttpRequestHandler",
                "HttpEndpoint",
                "HttpEndpointOperation",
                "RegisterHttpEndpoint",
                "HttpServer",
                "TransportEncryption",
                "GenericNetworkService",
                "RateLimiting",
            ),
        "Configuration" to
            setOf(
                "Configuration",
                "LoadConfiguration",
                "ProvideConfiguration",
                "ProvideConfigurationGroup",
                "ProvideConfigurationOption",
                "ReadConfigurationGroup",
                "ReadConfigurationOption",
                "RegisterConfigurationGroup",
                "RegisterConfigurationOption",
                "ConfigurationOption",
                "ConfigurationGroup",
            ),
        "Storage" to
            setOf(
                "File",
                "FileHandle",
                "FileOperation",
                "DatabaseStorage",
                "DatabaseConnect",
                "DatabaseQuery",
                "BlockStorage",
                "BlockStorageOperation",
            ),
        "Memory" to
            setOf(
                "Memory",
                "Allocate",
                "DeAllocate",
                "LoadLibrary",
                "LoadSymbol",
                "DynamicLoading",
            ),
        "InputOutput" to
            setOf(
                "Data",
                "Input",
                "InputValidationOperation",
                "Output",
                "SchemaValidation",
                "Error",
                "Main",
                "LibraryEntryPoint",
            ),
    )

private val DOMAIN_BY_SIMPLE_NAME: Map<String, String> =
    CODE_DOMAINS.entries.flatMap { (domain, names) -> names.map { it to domain } }.toMap()

/** A concept or operation class of the ontology that System One can choose. */
class OntologyClass(
    val kClass: KClass<*>,
    val isOperation: Boolean,
    /** The description of the class from the ontology, if it has one. */
    val description: String?,
    val domain: String,
    /** For operations: the concept class it belongs to (its `linkedConcept`). */
    val linkedConcept: KClass<*>?,
) {
    val simpleName: String = kClass.simpleName ?: kClass.java.simpleName
    val fqn: String = kClass.java.name

    /** The text of this class as an option of a System One question. */
    val optionText: String
        get() = description?.take(160) ?: simpleName
}

/**
 * The concept and operation classes of the ontology package (`...graph.concepts.ontology`) that
 * System One chooses from, with their descriptions and domains.
 *
 * Only the most specific classes (leaves) are offered as options: with a general class like
 * `LogOperation` among them, System One tends to pick it instead of `LogWrite`.
 */
object OntologyCatalog {
    private val descriptions: Properties by lazy {
        Properties().apply {
            OntologyCatalog::class
                .java
                .getResourceAsStream("ontology-descriptions.properties")
                ?.use { load(it) }
        }
    }

    /**
     * All non-abstract concept and operation classes of the curated code-level domains in
     * [CODE_DOMAINS].
     */
    val classes: List<OntologyClass> by lazy {
        val concepts =
            getAvailableConcepts()
                .filter {
                    it.packageName == ONTOLOGY_PACKAGE && it.simpleName in DOMAIN_BY_SIMPLE_NAME
                }
                .map { it.kotlin }
        val operations =
            getAvailableOperations()
                .filter {
                    it.packageName == ONTOLOGY_PACKAGE && it.simpleName in DOMAIN_BY_SIMPLE_NAME
                }
                .map { it.kotlin }
        concepts.map { cls ->
            OntologyClass(
                cls,
                false,
                descriptionOf(cls),
                DOMAIN_BY_SIMPLE_NAME.getValue(cls.java.simpleName),
                null,
            )
        } +
            operations.mapNotNull { cls ->
                val linked = cls.linkedConceptClass() ?: return@mapNotNull null
                OntologyClass(
                    cls,
                    true,
                    descriptionOf(cls),
                    DOMAIN_BY_SIMPLE_NAME.getValue(cls.java.simpleName),
                    linked,
                )
            }
    }

    /** The classes that no other class of the catalog extends. */
    val leaves: List<OntologyClass> by lazy {
        val supers = classes.flatMap { superclassesOf(it.kClass.java) }.toSet()
        classes.filter { it.kClass.java !in supers }
    }

    /** The leaf concept classes (excluding operations). */
    val conceptLeaves: List<OntologyClass> by lazy { leaves.filter { !it.isOperation } }

    /** The leaf operation classes. */
    val operationLeaves: List<OntologyClass> by lazy { leaves.filter { it.isOperation } }

    /**
     * All leaf operations that belong to [concept] (whose `linkedConcept` is [concept] or a
     * superclass of [concept], e.g. `ApplicationLogging` -> `LogWrite`, `LogGet`, `LogOutput`).
     */
    fun operationsFor(concept: OntologyClass): List<OntologyClass> {
        if (concept.isOperation) return emptyList()
        return operationLeaves.filter { op ->
            val linked = op.linkedConcept ?: return@filter false
            linked.java.isAssignableFrom(concept.kClass.java)
        }
    }

    fun byFqn(fqn: String): OntologyClass? = classes.firstOrNull { it.fqn == fqn }

    private fun descriptionOf(cls: KClass<*>): String? =
        descriptions.getProperty(cls.java.name)?.takeIf { it.isNotBlank() }

    private fun superclassesOf(cls: Class<*>): List<Class<*>> =
        generateSequence(cls.superclass) { it.superclass }
            .takeWhile {
                Concept::class.java.isAssignableFrom(it) ||
                    Operation::class.java.isAssignableFrom(it)
            }
            .toList()
}
