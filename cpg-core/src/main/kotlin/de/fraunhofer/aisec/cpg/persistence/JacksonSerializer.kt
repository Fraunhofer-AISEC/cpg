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

import com.fasterxml.jackson.annotation.JsonAutoDetect
import com.fasterxml.jackson.annotation.JsonIdentityInfo
import com.fasterxml.jackson.annotation.JsonIdentityReference
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.ObjectIdGenerators
import com.fasterxml.jackson.annotation.PropertyAccessor
import com.fasterxml.jackson.core.JacksonException
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.StreamReadConstraints
import com.fasterxml.jackson.core.StreamWriteConstraints
import com.fasterxml.jackson.databind.*
import com.fasterxml.jackson.databind.JsonNode as JacksonNode
import com.fasterxml.jackson.databind.cfg.CacheProvider
import com.fasterxml.jackson.databind.deser.BeanDeserializerBuilder
import com.fasterxml.jackson.databind.deser.BeanDeserializerModifier
import com.fasterxml.jackson.databind.deser.DeserializationProblemHandler
import com.fasterxml.jackson.databind.deser.ResolvableDeserializer
import com.fasterxml.jackson.databind.deser.SettableBeanProperty
import com.fasterxml.jackson.databind.deser.std.StdDeserializer
import com.fasterxml.jackson.databind.module.SimpleKeyDeserializers
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.module.SimpleSerializers
import com.fasterxml.jackson.databind.ser.DefaultSerializerProvider
import com.fasterxml.jackson.databind.ser.SerializerFactory
import com.fasterxml.jackson.databind.ser.impl.WritableObjectId
import com.fasterxml.jackson.databind.ser.std.StdSerializer
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import de.fraunhofer.aisec.cpg.ScopeManager
import de.fraunhofer.aisec.cpg.TranslationContext
import de.fraunhofer.aisec.cpg.TranslationManager
import de.fraunhofer.aisec.cpg.TranslationResult
import de.fraunhofer.aisec.cpg.TypeManager
import de.fraunhofer.aisec.cpg.frontends.Language
import de.fraunhofer.aisec.cpg.graph.AstNode
import de.fraunhofer.aisec.cpg.graph.Component
import de.fraunhofer.aisec.cpg.graph.Name
import de.fraunhofer.aisec.cpg.graph.Node
import de.fraunhofer.aisec.cpg.graph.OverlayNode
import de.fraunhofer.aisec.cpg.graph.PointerAccess
import de.fraunhofer.aisec.cpg.graph.allChildrenWithOverlays
import de.fraunhofer.aisec.cpg.graph.declarations.Field as DeclarationField
import de.fraunhofer.aisec.cpg.graph.declarations.TranslationUnit
import de.fraunhofer.aisec.cpg.graph.edges.Edge
import de.fraunhofer.aisec.cpg.graph.edges.collections.EdgeCollection
import de.fraunhofer.aisec.cpg.graph.edges.collections.EdgeSingletonList
import de.fraunhofer.aisec.cpg.graph.edges.edges
import de.fraunhofer.aisec.cpg.graph.edges.flows.CallingContext
import de.fraunhofer.aisec.cpg.graph.edges.flows.CallingContextIn
import de.fraunhofer.aisec.cpg.graph.edges.flows.CallingContextOut
import de.fraunhofer.aisec.cpg.graph.edges.flows.ContextSensitiveDataflow
import de.fraunhofer.aisec.cpg.graph.edges.flows.FieldDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.FullDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.Granularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.IndexedDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.PartialDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.PointerDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.flows.StringIndexedDataflowGranularity
import de.fraunhofer.aisec.cpg.graph.edges.overlay.OverlaySingleEdge
import de.fraunhofer.aisec.cpg.graph.expressions.Call
import de.fraunhofer.aisec.cpg.graph.parseName
import de.fraunhofer.aisec.cpg.graph.scopes.GlobalScope
import de.fraunhofer.aisec.cpg.graph.scopes.NameScope
import de.fraunhofer.aisec.cpg.graph.scopes.Scope
import de.fraunhofer.aisec.cpg.graph.types.Type
import de.fraunhofer.aisec.cpg.helpers.IdentitySet
import de.fraunhofer.aisec.cpg.helpers.SubgraphWalker
import de.fraunhofer.aisec.cpg.persistence.converters.LocationConverter
import de.fraunhofer.aisec.cpg.persistence.converters.NameConverter
import de.fraunhofer.aisec.cpg.sarif.CodeSpan
import de.fraunhofer.aisec.cpg.sarif.IndexedContent
import de.fraunhofer.aisec.cpg.sarif.PhysicalLocation
import java.io.IOException
import java.lang.reflect.Field
import java.lang.reflect.InaccessibleObjectException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.reflect.KClass
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.javaGetter

/**
 * CPG graphs can be nested very deeply (think of long call/EOG chains), so we raise Jackson's
 * default read and write nesting limits well beyond what a "normal" JSON document would need.
 */
private const val MAX_NESTING_DEPTH = 10_000

/**
 * Serializes a [Node] used as a map key (e.g. a key of [TranslationResult.dirtyNodes]) as the same
 * `@id` string emitted for node *references* elsewhere, so [resolveNodeMap] can resolve it back.
 *
 * The id comes from the [SerializerProvider]'s object-id machinery (the one [Node]'s
 * `@JsonIdentityInfo` uses for `@id`), not from [Node.id]: that is a structured object derived from
 * [Node.astParent] and [Node.hashCode], and is not yet stable during deserialization.
 */
class NodeKeySerializer : JsonSerializer<Node>() {
    override fun serialize(value: Node, gen: JsonGenerator, serializers: SerializerProvider) {
        val oid = serializers.findObjectId(value, ObjectIdGenerators.UUIDGenerator())
        val id = oid.id ?: ObjectIdGenerators.UUIDGenerator().generateId(value).also { oid.id = it }
        gen.writeFieldName(id.toString())
    }
}

class NameKeySerializer : JsonSerializer<Name>() {
    override fun serialize(value: Name, gen: JsonGenerator, serializers: SerializerProvider) {
        gen.writeFieldName("${value.delimiter} ${value}")
    }
}

/**
 * Serializes a [Name] *value* as an object holding its full name and delimiter, in the shape
 * [NameConverter] reads back. Needed because [Name.fullName] is private and would be omitted as a
 * plain bean, producing an empty name and breaking [Node.hashCode]/[Node.id].
 */
class NameSerializer : JsonSerializer<Name>() {
    override fun serialize(value: Name, gen: JsonGenerator, serializers: SerializerProvider) {
        gen.writeStartObject()
        gen.writeStringField(NameConverter.FIELD_FULL_NAME, value.toString())
        gen.writeStringField(NameConverter.FIELD_NAME_DELIMITER, value.delimiter)
        gen.writeEndObject()
    }
}

/**
 * Serializes a [java.nio.file.Path] as its string form. Jackson cannot instantiate the [Path]
 * interface, and several [TranslationConfiguration] fields use it.
 */
class PathSerializer : StdSerializer<Path>(Path::class.java) {
    override fun serialize(value: Path, gen: JsonGenerator, provider: SerializerProvider) {
        gen.writeString(value.toString())
    }
}

class PathDeserializer : StdDeserializer<Path>(Path::class.java) {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Path =
        java.nio.file.Paths.get(p.valueAsString)
}

/**
 * Serializes a [Regex] as its pattern string so the [TranslationConfiguration]'s
 * `exclusionPatternsByRegex` round-trips. Regex options (e.g. [RegexOption.IGNORE_CASE]) are not
 * preserved; callers that need them should express the option inline in the pattern instead.
 */
class RegexSerializer : StdSerializer<Regex>(Regex::class.java) {
    override fun serialize(value: Regex, gen: JsonGenerator, provider: SerializerProvider) {
        gen.writeString(value.pattern)
    }
}

class RegexDeserializer : StdDeserializer<Regex>(Regex::class.java) {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Regex =
        Regex(p.valueAsString)
}

/**
 * Maps a serialized object id (Jackson's `@id`) back to the [Node] built for it. Filled in phase 1
 * (one entry per node) and consulted in phase 2 to resolve every reference.
 */
class NodeRegistry {
    private val nodes = LinkedHashMap<String, Node>()

    fun register(id: String, node: Node) {
        nodes[id] = node
    }

    fun lookup(id: String): Node? = nodes[id]

    val all: Collection<Node>
        get() = nodes.values
}

/**
 * Last-resort [KeyDeserializer] for unmodeled map-key types: returns the raw key string. Jackson
 * requires a key deserializer for every non-[String] key type and hard-fails otherwise. The
 * triggering maps are regenerable caches whose keys are serialized via irreversible `toString()`;
 * the resulting entries never match a real lookup and are recomputed on demand.
 */
class TolerantKeyDeserializer : KeyDeserializer() {
    override fun deserializeKey(key: String, ctxt: DeserializationContext): Any = key
}

class NodeKeyDeserializers : SimpleKeyDeserializers() {
    override fun findKeyDeserializer(
        type: JavaType,
        config: DeserializationConfig,
        beanDesc: BeanDescription?,
    ): KeyDeserializer {
        val raw = type.rawClass
        return when {
            // Node and Name map keys are handled manually by resolveNodeMap in phase 2,
            // not by Jackson's map key deserialization. We register TolerantKeyDeserializer
            // here so Jackson can build map deserializers without hard-failing.
            Node::class.java.isAssignableFrom(raw) -> TolerantKeyDeserializer()
            Name::class.java.isAssignableFrom(raw) -> TolerantKeyDeserializer()
            Pair::class.java.isAssignableFrom(raw) -> PairKeyDeserializer()
            KClass::class.java.isAssignableFrom(raw) -> KClassKeyDeserializer()
            // Any other (unmodeled) key type: keep deserialization alive instead of hard-failing.
            else -> TolerantKeyDeserializer()
        }
    }
}

class KClassSerializer : StdSerializer<KClass<*>>(KClass::class.java) {
    override fun serialize(value: KClass<*>, gen: JsonGenerator, provider: SerializerProvider) {
        gen.writeString(value.qualifiedName ?: value.simpleName ?: "unknown")
    }
}

class KClassDeserializer : StdDeserializer<KClass<*>>(KClass::class.java) {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): KClass<*> {
        val className = p.valueAsString
        return Class.forName(className).kotlin
    }
}

class KClassKeySerializer : JsonSerializer<KClass<*>>() {
    @Throws(IOException::class)
    override fun serialize(value: KClass<*>, gen: JsonGenerator, serializers: SerializerProvider) {
        gen.writeFieldName(value.qualifiedName)
    }
}

class KClassKeyDeserializer : KeyDeserializer() {
    @Throws(IOException::class)
    override fun deserializeKey(key: String, ctxt: DeserializationContext): Any =
        Class.forName(key).kotlin
}

// KClass<*>
class PairKeySerializer : JsonSerializer<Pair<*, *>>() {
    @Throws(IOException::class)
    override fun serialize(value: Pair<*, *>, gen: JsonGenerator, serializers: SerializerProvider) {
        val first = (value.first as? KClass<*>)?.qualifiedName ?: value.first.toString()
        val second = (value.second as? KClass<*>)?.qualifiedName ?: value.second.toString()
        gen.writeFieldName("$first|$second")
    }
}

class PairKeyDeserializer : KeyDeserializer() {
    @Throws(IOException::class)
    override fun deserializeKey(key: String, ctxt: DeserializationContext): Any {
        // Expected format: "com.package.ClassA|com.package.ClassB"
        val parts = key.split("|")
        if (parts.size != 2) {
            throw IllegalArgumentException("Invalid key format: $key")
        }

        val kclass1 = Class.forName(parts[0]).kotlin
        val kclass2 = Class.forName(parts[1]).kotlin

        return Pair(kclass1, kclass2)
    }
}

/**
 * Read-path mixin for [Node]: neutralizes the polymorphic type info and object-id handling declared
 * for the write path. Each node's concrete type is already known (we read `@class` ourselves), and
 * node references are bare id strings that we link manually, so Jackson must neither demand a
 * `@class` on them nor try to resolve them inline.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NONE)
@JsonIdentityInfo(generator = ObjectIdGenerators.None::class, property = "@id")
private interface NodeReadMixin

/**
 * Phase 1 deserializer wrapper for every [Node] subtype. A full node *definition* (JSON object) is
 * built by the [delegate]; a bare-id *reference* (JSON string) is left as `null` and linked in
 * phase 2. The wrapper distinguishes the two purely by the current token.
 */
class SkeletonNodeDeserializer(private val delegate: JsonDeserializer<*>) :
    JsonDeserializer<Any?>(), ResolvableDeserializer {
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Any? {
        if (p.currentToken?.isScalarValue == true) {
            // A reference to another node; skip it now and link it in phase 2.
            return null
        }
        return delegate.deserialize(p, ctxt)
    }

    /**
     * Updating variant for already-constructed instances (e.g. a [Scope] built via its `astNode`
     * constructor). Without this override Jackson would try to construct a fresh node, which fails
     * for nodes whose constructor requires a node reference.
     */
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext, intoValue: Any?): Any? {
        if (p.currentToken?.isScalarValue == true) {
            return intoValue
        }
        @Suppress("UNCHECKED_CAST")
        return (delegate as JsonDeserializer<Any?>).deserialize(p, ctxt, intoValue)
    }

    override fun resolve(ctxt: DeserializationContext) {
        (delegate as? ResolvableDeserializer)?.resolve(ctxt)
    }

    override fun isCachable(): Boolean = true
}

/**
 * Whether this property holds node references and must be skipped in phase 1 (rebuilt in phase 2).
 * Covers edge containers (name contains `Edge`), scalar node references, and any collection or map
 * of nodes, including nested shapes like `Map<String, MutableList<Declaration>>` — without this
 * filter those would be read back as nulls, since [SkeletonNodeDeserializer] turns bare-id elements
 * into `null`. [isNodeReachable] recurses through element/value types.
 */
private fun SettableBeanProperty.referencesNodes(): Boolean =
    "Edge" in name || isNodeReachable(type)

/**
 * True if [type] is or recursively contains a [Node] reference: a [Node], a collection/array of
 * nodes, or a map whose keys or values (recursively) are nodes.
 */
private fun isNodeReachable(type: JavaType): Boolean {
    if (Node::class.java.isAssignableFrom(type.rawClass)) return true
    if (
        type.isMapLikeType &&
            type.keyType?.let { Node::class.java.isAssignableFrom(it.rawClass) } == true
    ) {
        return true
    }
    val ct = type.contentType ?: return false
    return isNodeReachable(ct)
}

/**
 * Explicitly deactivating the default behavior to only store references that is annotated in the
 * class header for [Node] and [Edge]. This leads to the nodes and edges in the set being explicitly
 * stored for the first time and a flattening of the graph.
 */
data class CPG(
    @param:JsonIdentityReference(alwaysAsId = false) val nodes: Set<Node> = emptySet(),
    @param:JsonIdentityReference(alwaysAsId = false) val edges: Set<Edge<*>> = emptySet(),
)

/**
 * The write-path module: custom serializers for the complex value and map-key types that Jackson
 * cannot handle out of the box (see [readModule] for their matching deserializers, which keeps the
 * two paths in parity).
 */
private fun writeModule(): SimpleModule =
    SimpleModule().apply {
        setSerializers(
            object : SimpleSerializers() {
                    override fun findSerializer(
                        config: SerializationConfig,
                        type: JavaType,
                        beanDesc: BeanDescription?,
                    ): JsonSerializer<*>? =
                        if (KClass::class.java.isAssignableFrom(type.rawClass)) {
                            KClassSerializer()
                        } else {
                            super.findSerializer(config, type, beanDesc)
                        }
                }
                .apply {
                    addSerializer(
                        PhysicalLocation::class.java,
                        LocationConverter.LocationSerializer(),
                    )
                }
        )

        addSerializer(Name::class.java, NameSerializer())
        addSerializer(Path::class.java, PathSerializer())
        addSerializer(Regex::class.java, RegexSerializer())

        addKeySerializer(Name::class.java, NameKeySerializer())
        addKeySerializer(Node::class.java, NodeKeySerializer())
        addKeySerializer(Pair::class.java, PairKeySerializer())
        addKeySerializer(KClass::class.java, KClassKeySerializer())
    }

/**
 * The read-path module for phase 1. Mirrors [writeModule] with matching deserializers, and:
 * - wraps every [Node] subtype's deserializer in [SkeletonNodeDeserializer] so bare-id references
 *   are left unresolved;
 * - drops every node-reference property (edge containers, unwrapped views, collections/maps of
 *   nodes) so they keep their constructor-initialized value and are relinked in phase 2.
 */
private fun readModule(registry: NodeRegistry): SimpleModule =
    SimpleModule().apply {
        setDeserializerModifier(
            object : BeanDeserializerModifier() {
                override fun modifyDeserializer(
                    config: DeserializationConfig,
                    desc: BeanDescription,
                    deserializer: JsonDeserializer<*>,
                ): JsonDeserializer<*> =
                    if (Node::class.java.isAssignableFrom(desc.beanClass)) {
                        SkeletonNodeDeserializer(deserializer)
                    } else {
                        deserializer
                    }

                override fun updateBuilder(
                    config: DeserializationConfig,
                    desc: BeanDescription,
                    builder: BeanDeserializerBuilder,
                ): BeanDeserializerBuilder {
                    // Remove node-reference properties from [Node] subtypes and non-Node
                    // container classes ([ScopeManager], [TypeManager], [TranslationContext]).
                    // They are serialized as bare `@id` strings, which [SkeletonNodeDeserializer]
                    // turns into `null` in phase 1; removing them here keeps the
                    // constructor-initialized values intact until they are relinked.
                    builder.properties
                        .asSequence()
                        .filter { it.referencesNodes() }
                        .map { it.fullName }
                        // Snapshot before mutating: `removeProperty` mutates
                        // `builder.properties`.
                        .toList()
                        .forEach(builder::removeProperty)
                    return builder
                }
            }
        )

        addDeserializer(Name::class.java, NameConverter())
        addDeserializer(KClass::class.java, KClassDeserializer())
        addDeserializer(PhysicalLocation::class.java, LocationConverter.LocationDeserializer())
        addDeserializer(Path::class.java, PathDeserializer())
        addDeserializer(Regex::class.java, RegexDeserializer())

        setKeyDeserializers(NodeKeyDeserializers())
    }

/**
 * A shared [JsonFactory] that raises Jackson's default read and write nesting limits (see
 * [MAX_NESTING_DEPTH]), so that deeply nested CPG graphs can be (de)serialized.
 */
private fun cpgJsonFactory(): JsonFactory =
    JsonFactory.builder()
        .streamWriteConstraints(
            StreamWriteConstraints.builder().maxNestingDepth(MAX_NESTING_DEPTH).build()
        )
        .streamReadConstraints(
            StreamReadConstraints.builder().maxNestingDepth(MAX_NESTING_DEPTH).build()
        )
        .build()

/**
 * A [DefaultSerializerProvider] that uses an [IdentityHashMap] for `@JsonIdentityInfo` object-id
 * tracking. [Node.equals] compares name, code, comment, location and isImplicit — not `id` — so
 * distinct nodes with equal fields (e.g. the same header included by multiple TUs) would be
 * collapsed by Jackson's default [HashMap], silently dropping all but the first from the `nodes`
 * array. Identity equality gives each node object its own `@id`.
 */
private class IdentitySerializerProvider : DefaultSerializerProvider {
    constructor() : super()

    constructor(src: DefaultSerializerProvider) : super(src)

    constructor(
        src: SerializerProvider,
        config: SerializationConfig,
        jsf: SerializerFactory,
    ) : super(src, config, jsf)

    constructor(
        src: DefaultSerializerProvider,
        cacheProvider: CacheProvider,
    ) : super(src, cacheProvider)

    override fun copy(): DefaultSerializerProvider = IdentitySerializerProvider(this)

    override fun createInstance(
        config: SerializationConfig,
        jsf: SerializerFactory,
    ): DefaultSerializerProvider = IdentitySerializerProvider(this, config, jsf)

    override fun withCaches(cacheProvider: CacheProvider): DefaultSerializerProvider =
        IdentitySerializerProvider(this, cacheProvider)

    override fun _createObjectIdMap(): MutableMap<Any?, WritableObjectId> = IdentityHashMap()
}

fun serializeToJson(translationResult: TranslationResult): String {
    // Kotlin module + getter-based visibility so the `@get:`-targeted Jackson annotations on
    // [Node] take effect.
    val objectMapper =
        ObjectMapper(cpgJsonFactory())
            .findAndRegisterModules()
            .registerKotlinModule()
            .registerModule(writeModule())
            .setSerializerProvider(IdentitySerializerProvider())

    // Seed with the AST plus `additionalNodes` (free-floating nodes not reached by
    // [allChildrenWithOverlays]). [IdentitySet] is needed because [Node.equals] ignores `id`, so a
    // regular [Set] would collapse distinct nodes with equal fields.
    val allNodes = IdentitySet<Node>()
    allNodes.addAll(translationResult.allChildrenWithOverlays<Node>())
    allNodes.addAll(translationResult.additionalNodes)
    // Seed with TypeManager.resolvedTypes so types not referenced by any node property are not
    // orphaned on round-trip.
    allNodes.addAll(translationResult.finalCtx.typeManager.resolvedTypes)
    val allEdges = mutableSetOf<Edge<*>>()
    var toExplore = allNodes.toList()

    while (toExplore.isNotEmpty()) {
        // Only explore the current frontier, not the whole set of already-known nodes. Exploring
        // `allNodes` on every iteration would re-walk every node again and again, turning the graph
        // collection into O(n^2). Each node is discovered once, so exploring just the frontier
        // visits every node (and therefore every edge) exactly once.
        val (exploredNodes, exploredEdges) =
            toExplore
                .map { it.explore() }
                .let { pairOfLists ->
                    pairOfLists.flatMap { it.first }.filter { it !in allNodes } to
                        pairOfLists.flatMap { it.second }
                }
        allEdges.addAll(exploredEdges)
        allNodes.addAll(exploredNodes)
        toExplore = exploredNodes.toList()
    }

    return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(CPG(allNodes, allEdges))
}

fun Node.explore(): Pair<Set<Node>, Set<Edge<*>>> {
    val nodes = IdentitySet<Node>()

    // Walk member properties FIRST (getter-based) so lazy-backed edge collections are
    // initialized before we read their backing fields with edges<Edge<*>>() below.
    val kClass = this::class as KClass<Node>
    kClass.memberProperties.forEach { prop ->
        // We must check both the Java field and the Java getter because Kotlin's
        // KProperty.annotations does not expose Jackson annotations placed via @get:...
        val javaField = prop.javaField
        val javaGetter = prop.javaGetter

        // Skip @JsonIgnore properties — they are not serialized, and following them can pull in
        // nodes across TranslationResult boundaries via shared caches. (@DoNotPersist is
        // Neo4j-only and has no effect here.)
        if (
            javaField?.isAnnotationPresent(JsonIgnore::class.java) == true ||
                javaGetter?.isAnnotationPresent(JsonIgnore::class.java) == true
        ) {
            return@forEach
        }

        // Skip @JsonIdentityReference(alwaysAsId = true): serialized as bare @id, so the target
        // is discovered through other paths; following it would traverse back-references that can
        // cross TranslationResult boundaries.
        val alwaysAsId =
            (javaField?.getAnnotation(JsonIdentityReference::class.java)
                    ?: javaGetter?.getAnnotation(JsonIdentityReference::class.java))
                ?.alwaysAsId == true
        if (alwaysAsId) {
            return@forEach
        }
        // Skip 'scope' on Type nodes: some types (e.g. UnknownType) are cached globally, so their
        // scope may point into another TranslationResult's tree, pulling in that graph's entire
        // symbol table. Scope nodes are still discovered through non-Type paths.
        if (this is de.fraunhofer.aisec.cpg.graph.types.Type && prop.name == "scope") {
            return@forEach
        }
        val value =
            try {
                prop.isAccessible = true
                prop.get(this)
            } catch (e: IllegalAccessException) {
                log.debug("Cannot access property {} on {}", prop.name, this::class.simpleName, e)
                null
            } catch (e: InaccessibleObjectException) {
                // isAccessible can be denied on sealed/JDK modules; skip the property.
                log.debug("Cannot access property {} on {}", prop.name, this::class.simpleName, e)
                null
            }
        val toUnwrapp = mutableListOf(value)
        while (toUnwrapp.isNotEmpty()) {
            val current = toUnwrapp.removeFirst()
            when (current) {
                is Node -> nodes.add(current)
                is Iterable<*> -> current.forEach { toUnwrapp.add(it) }
                is Map<*, *> -> {
                    current.keys.forEach { toUnwrapp.add(it) }
                    current.values.forEach { toUnwrapp.add(it) }
                }
            }
        }
    }

    // Now collect edges via field access, including from collections just initialized above.
    val edges = this.edges<Edge<*>>().toSet()
    nodes.addAll(edges.flatMap { setOf(it.start, it.end) })

    return Pair(nodes, edges)
}

/** The serialized Jackson object id (the `@id` property) of this JSON node. */
private val JacksonNode.id: String
    get() = get("@id").asText()

/**
 * Deserializes a [CPG] graph produced by [serializeToJson]. The graph is flattened — each node
 * appears once in the `nodes` array, every reference is a bare object id — and Jackson's
 * `@JsonIdentityInfo` cannot resolve these forward references, so the graph is linked manually:
 * 1. Build one instance per `nodes` entry (scalar properties only; references left null/empty, see
 *    [readModule]), registered under its `@id`.
 * 2. Rebuild connectivity from the flat `edges` array, resolving endpoints to registered instances.
 */
fun deserializeFromJson(json: String): TranslationResult {
    val registry = NodeRegistry()

    // The read path uses field-based visibility and deliberately does *not* register the Kotlin
    // module: kotlin-reflect cannot introspect the Java collection subclasses (e.g. `IdentitySet`)
    // that back many node properties and would otherwise fail with "Cannot infer visibility for
    // inherited fun clone()".
    val objectMapper =
        ObjectMapper(cpgJsonFactory())
            // Bind strictly to backing fields: avoids name collisions between Kotlin members (e.g.
            // `Field.isDefinition` and `Field.definition` both map to `"definition"`) and sidesteps
            // non-null Kotlin setters by assigning fields directly.
            .setVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.NONE)
            .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY)
            // The write path emits computed, getter-only properties (e.g. `currentScope`) that
            // have no backing field; they are derived and regenerable, so skip them instead of
            // failing.
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .addMixIn(Node::class.java, NodeReadMixin::class.java)
            .registerModule(readModule(registry))
            // Null out values Jackson cannot instantiate instead of aborting: node references typed
            // by a graph interface (e.g. `Reference.resolutionHelper: HasType?`, serialized as a
            // bare
            // id and re-linked in phase 2), and the non-node "object web" (scopes, translation
            // context) whose classes lack a no-arg constructor.
            .addHandler(
                object : DeserializationProblemHandler() {
                    override fun handleMissingInstantiator(
                        ctxt: DeserializationContext,
                        instClass: Class<*>,
                        valueInsta: com.fasterxml.jackson.databind.deser.ValueInstantiator?,
                        p: JsonParser,
                        msg: String,
                    ): Any? {
                        // Consume the (scalar or object) value we are skipping and null it out.
                        if (p.currentToken?.isStructStart == true) {
                            p.skipChildren()
                        }
                        return null
                    }
                }
            )

    val tree = objectMapper.readTree(json)

    // Phase 1: build a skeleton instance per node and register it under its `@id`. Scopes are
    // deferred to phase 1b — their constructor requires an `astNode` that is still a forward
    // reference here.
    val nodesJson =
        tree.get("nodes") ?: error("Serialized graph has no `nodes` array to deserialize.")
    for (nodeJson in nodesJson) {
        val id = nodeJson.id
        val node =
            try {
                val type = Class.forName(nodeJson.get("@class").asText())
                when {
                    // Reject anything that isn't actually a Node to avoid instantiating arbitrary
                    // classes from untrusted JSON.
                    !Node::class.java.isAssignableFrom(type) -> null
                    // Scopes are built in phase 1b, once their `astNode` exists.
                    Scope::class.java.isAssignableFrom(type) -> null
                    else -> buildNode(type, nodeJson, objectMapper)
                }
            } catch (e: Exception) {
                log.warn("Skipping node {} during deserialization: {}", id, e.message)
                null
            }
        if (node != null) registry.register(id, node)
    }

    // Phase 1b: build [Scope]s now that their `astNode` exists. Scope-tree and `node -> scope`
    // links are wired in phase 2.
    for (nodeJson in nodesJson) {
        val id = nodeJson.id
        if (registry.lookup(id) != null) continue
        val scope =
            try {
                val type = Class.forName(nodeJson.get("@class").asText())
                if (Scope::class.java.isAssignableFrom(type)) {
                    buildScope(type, nodeJson, registry, objectMapper)
                } else {
                    null
                }
            } catch (e: Exception) {
                log.warn("Skipping scope {} during deserialization: {}", id, e.message)
                null
            }
        if (scope != null) registry.register(id, scope)
    }

    val skippedNodes = nodesJson.count { registry.lookup(it.id) == null }
    if (skippedNodes > 0) {
        log.info(
            "Restored {} of {} nodes; {} were skipped (unbuildable types). " +
                "Edges touching a skipped node are dropped.",
            registry.all.size,
            nodesJson.size(),
            skippedNodes,
        )
    }

    // Restore interned [CodeSpan.content] before phase 2 touches [Node.code] (e.g. via
    // [Node.equals]). [CodeSpan] is serialized as `{start, end}` only; `content` is recovered
    // from each [TranslationUnit]'s `literalCode`.
    restoreCodeSpans(registry.all)

    // Phase 2: rebuild connectivity (edges, scopes, node references) and restore edge scalar
    // properties. Trigger lazy edge-container getters first so their backing fields exist.
    for (node in registry.all) {
        node.overlayEdges
    }
    val edgesById = readEdgesById(tree)
    for (nodeJson in nodesJson) {
        val node = registry.lookup(nodeJson.id) ?: continue
        relinkEdges(node, nodeJson, edgesById, registry, objectMapper)
        relinkScopes(node, nodeJson, registry)
        relinkNodeReferences(node, nodeJson, registry, objectMapper)
    }

    // Phase 3: re-assert persisted names. Relinking edges fires observers (e.g. type propagation)
    // that recompute derived names, so the authoritative serialized name (which feeds [Node.id])
    // is restored last.
    for (nodeJson in nodesJson) {
        val node = registry.lookup(nodeJson.id) ?: continue
        val nameJson = nodeJson.get("name") ?: continue
        node.name = objectMapper.treeToValue(nameJson, Name::class.java)
    }

    // Phase 4: relink the [TranslationResult]'s non-Node sub-objects ([TranslationContext] and its
    // managers). Their Node-typed properties resolved to `null` in phase 1, and
    // [relinkNodeReferences] only walks [Node] instances, so they are relinked here. The scope
    // manager's private lookup maps are not serialized and are rebuilt from the scope tree;
    // frontends are reinstantiated from their persisted type names.
    val result =
        registry.all.filterIsInstance<TranslationResult>().firstOrNull()
            ?: error("Deserialized graph contained no TranslationResult to return.")
    val resultJson = nodesJson.firstOrNull { registry.lookup(it.id) === result }
    if (resultJson != null) {
        // finalCtx is populated by phase 1's readerForUpdating; relinkTranslationContext handles
        // any incomplete population. (It defaults to non-null, so a null-check is always false.)
        relinkTranslationContext(result, resultJson, registry, objectMapper)
    }

    // Phase 5: build a fresh [TranslationManager] from the restored config. The manager is runtime
    // state (not serialized), but its config is, so callers can continue translation on a
    // deserialized result.
    val restoredConfig = result.finalCtx?.config
    if (restoredConfig != null) {
        result.translationManager = TranslationManager.builder().config(restoredConfig).build()
    }

    return result
}

/**
 * Restores [CodeSpan.content] for all interned nodes. [CodeSpan] is serialized as `{start, end}`
 * only — `content` is `@JsonIgnore`d to avoid duplicating the file once per node — so it is
 * recovered in two steps: populate [PhysicalLocation.ArtifactLocation.indexedContent] from each
 * [TranslationUnit]'s `literalCode` (interned by URI, so one assignment covers a whole file), then
 * copy it onto each node's `codeSpan`.
 */
private fun restoreCodeSpans(nodes: Collection<Node>) {
    val codeSpanField = Node::class.java.getDeclaredField("codeSpan").apply { isAccessible = true }
    val literalCodeField =
        Node::class.java.getDeclaredField("literalCode").apply { isAccessible = true }

    // Step 1: populate indexedContent from each TU's literalCode, falling back to reading the
    // file from disk via its location URI.
    for (tu in nodes.filterIsInstance<TranslationUnit>()) {
        val code = (literalCodeField.get(tu) as? String) ?: tu.readCodeFromDisk() ?: continue
        val artLocation = tu.location?.artifactLocation ?: continue
        if (artLocation.indexedContent == null) {
            artLocation.indexedContent = IndexedContent(code)
        }
    }

    // Step 2: restore each CodeSpan's content, or null out the span if the source text could not
    // be recovered, so Node.code falls back to literalCode instead of throwing on empty content.
    for (node in nodes) {
        val span = codeSpanField.get(node) as? CodeSpan ?: continue
        val indexed = node.location?.artifactLocation?.indexedContent
        if (indexed != null) {
            span.content = indexed.text
        } else {
            codeSpanField.set(node, null)
        }
    }
}

/** Reads the source file text from disk via the node's [PhysicalLocation] URI. */
private fun TranslationUnit.readCodeFromDisk(): String? {
    val uri = location?.artifactLocation?.uri ?: return null
    return try {
        val path = Path.of(uri)
        val file = path.toFile()
        if (file.isFile) file.readText() else null
    } catch (_: Exception) {
        null
    }
}

/** Every serialized edge (from the flat `edges` array), indexed by its `@id`. */
private fun readEdgesById(tree: JacksonNode): Map<String, JacksonNode> =
    tree.get("edges")?.associateBy { it.id }.orEmpty()

/**
 * Generalized phase-1 builder for non-[Scope] nodes. Tries full deserialization via
 * [ObjectMapper.treeToValue] when a no-arg constructor exists; otherwise instantiates via the
 * parameter-minimal constructor with type-appropriate defaults (mirroring [buildScope]), then
 * populates scalar properties via `readerForUpdating`. Node-reference properties are filtered out
 * by [readModule] and relinked in phase 2.
 */
private fun buildNode(type: Class<*>, nodeJson: JacksonNode, objectMapper: ObjectMapper): Node? {
    // Case 1: try full deserialization first (works when the type has a no-arg constructor and
    // all serialized properties can be round-tripped).
    val hasNoArg = type.declaredConstructors.any { it.parameterCount == 0 }
    if (hasNoArg) {
        try {
            return objectMapper.treeToValue(nodeJson, type) as? Node
        } catch (e: Exception) {
            // Fall through to the fallback below.
            log.debug(
                "Full deserialization of {} failed, trying constructor fallback: {}",
                type.simpleName,
                e.message,
            )
        }
    }

    // Cases 2 & 3: instantiate via the simplest constructor, then populate scalar properties.
    return buildNodeViaSimplestConstructor(type, nodeJson, objectMapper)
}

/**
 * Instantiates [type] via its parameter-minimal constructor with type-appropriate defaults, then
 * copies scalar properties from [nodeJson] via [ObjectMapper.readerForUpdating]. Node-reference
 * properties are filtered out by [readModule] and relinked in phase 2.
 */
private fun buildNodeViaSimplestConstructor(
    type: Class<*>,
    nodeJson: JacksonNode,
    objectMapper: ObjectMapper,
): Node? {
    // Try the constructor first — it initializes `val` fields and invariants that some nodes
    // rely on (e.g. edge containers are non-null).
    val constructor = type.declaredConstructors.minByOrNull { it.parameterCount }
    if (constructor != null) {
        constructor.isAccessible = true
        val args =
            constructor.parameters.map { p ->
                when {
                    p.type == Boolean::class.javaPrimitiveType ||
                        p.type == java.lang.Boolean::class.java -> false
                    p.type == Int::class.javaPrimitiveType ||
                        p.type == java.lang.Integer::class.java -> 0
                    p.type == Long::class.javaPrimitiveType ||
                        p.type == java.lang.Long::class.java -> 0L
                    // Non-nullable Kotlin params that are Language-typed: pass UnknownLanguage.
                    Language::class.java.isAssignableFrom(p.type) ->
                        de.fraunhofer.aisec.cpg.frontends.UnknownLanguage
                    // Name params: pass an empty Name.
                    de.fraunhofer.aisec.cpg.graph.Name::class.java.isAssignableFrom(p.type) ||
                        p.type == de.fraunhofer.aisec.cpg.graph.Name::class.java ->
                        de.fraunhofer.aisec.cpg.graph.Name("")
                    // CharSequence / String: pass empty string.
                    CharSequence::class.java.isAssignableFrom(p.type) ||
                        p.type == String::class.java -> ""
                    // Enum params: pass the first constant.
                    p.type.isEnum -> p.type.enumConstants?.firstOrNull()
                    // Collection / Map params: pass an empty instance.
                    MutableSet::class.java.isAssignableFrom(p.type) ||
                        Set::class.java.isAssignableFrom(p.type) -> setOf<Any?>()
                    MutableCollection::class.java.isAssignableFrom(p.type) ||
                        Collection::class.java.isAssignableFrom(p.type) -> listOf<Any?>()
                    MutableMap::class.java.isAssignableFrom(p.type) ||
                        Map::class.java.isAssignableFrom(p.type) -> mapOf<Any?, Any?>()
                    // Type params: instantiate a bare ObjectType (has a no-arg constructor).
                    de.fraunhofer.aisec.cpg.graph.types.Type::class
                        .java
                        .isAssignableFrom(p.type) -> {
                        try {
                            de.fraunhofer.aisec.cpg.graph.types.ObjectType()
                        } catch (_: Exception) {
                            null
                        }
                    }
                    // PhysicalLocation params: instantiate with null URI and default Region.
                    de.fraunhofer.aisec.cpg.sarif.PhysicalLocation::class
                        .java
                        .isAssignableFrom(p.type) -> {
                        try {
                            de.fraunhofer.aisec.cpg.sarif.PhysicalLocation(
                                null,
                                de.fraunhofer.aisec.cpg.sarif.Region(),
                            )
                        } catch (_: Exception) {
                            null
                        }
                    }
                    // Node params (nullable or non-nullable): pass null; relinked in phase 2.
                    de.fraunhofer.aisec.cpg.graph.Node::class.java.isAssignableFrom(p.type) -> null
                    else -> null
                }
            }
        try {
            val instance = constructor.newInstance(*args.toTypedArray<Any?>()) as? Node
            if (instance != null) {
                populateNode(instance, nodeJson, objectMapper, type)
                return instance
            }
        } catch (e: Exception) {
            val cause = (e as? InvocationTargetException)?.cause ?: e
            log.debug(
                "Constructor for {} ({} params) failed, trying Unsafe: {}",
                type.simpleName,
                constructor.parameterCount,
                cause.message,
            )
        }
    }

    // Fallback: allocate without calling any constructor. Fields start at null/0/false; edge
    // containers are null and must be initialized before relinking.
    return allocateInstance(type, nodeJson, objectMapper)
}

/**
 * Allocates [type] via [sun.misc.Unsafe.allocateInstance], initializes the mutable `val` fields
 * (collections/maps) that relinking needs non-null, and populates scalar properties from [nodeJson]
 * via [ObjectMapper.readerForUpdating].
 */
private fun allocateInstance(
    type: Class<*>,
    nodeJson: JacksonNode,
    objectMapper: ObjectMapper,
): Node? {
    val unsafe = unsafeInstance ?: return null
    val instance = unsafe.allocateInstance(type) as? Node ?: return null

    // Initialize collection/map fields that would otherwise be null and cause NPEs in
    // equals()/hashCode()/observers. EdgeCollection fields are skipped — they need constructor
    // args we cannot provide — and stay null; outgoing edges from other nodes still work because
    // their add() tolerates a null mirror on the target.
    for (field in allFieldsByName(type).values) {
        if (Modifier.isStatic(field.modifiers)) continue
        field.isAccessible = true
        if (field.get(instance) != null) continue
        val ft = field.type
        // Skip EdgeCollection subtypes — they need complex constructor args.
        if (
            de.fraunhofer.aisec.cpg.graph.edges.collections.EdgeCollection::class
                .java
                .isAssignableFrom(ft)
        )
            continue
        val empty: Any? =
            when {
                MutableSet::class.java.isAssignableFrom(ft) ->
                    java.util.concurrent.ConcurrentHashMap.newKeySet<Any?>()
                MutableCollection::class.java.isAssignableFrom(ft) -> mutableListOf<Any?>()
                MutableMap::class.java.isAssignableFrom(ft) -> mutableMapOf<Any?, Any?>()
                List::class.java.isAssignableFrom(ft) -> listOf<Any?>()
                Set::class.java.isAssignableFrom(ft) -> setOf<Any?>()
                Map::class.java.isAssignableFrom(ft) -> mapOf<Any?, Any?>()
                else -> null
            }
        if (empty != null) {
            try {
                field.set(instance, empty)
            } catch (_: Exception) {}
        }
    }

    // For OverlayNode subclasses, initialize the underlyingNodeEdge / underlyingNode$delegate
    // fields the constructor would have set; without them hashCode()/equals() NPE on the
    // underlyingNode delegate (Unsafe skips all field initializers).
    if (OverlayNode::class.java.isAssignableFrom(type)) {
        initOverlayNodeDelegates(instance, type)
    }

    populateNode(instance, nodeJson, objectMapper, type)
    return instance
}

/**
 * Initializes the [OverlayNode.underlyingNodeEdge] and underlyingNode\$delegate fields on an
 * [Unsafe]-allocated instance, which would otherwise NPE in [OverlayNode.hashCode]/equals because
 * [sun.misc.Unsafe.allocateInstance] skips field initializers.
 */
private fun initOverlayNodeDelegates(instance: Node, type: Class<*>) {
    try {
        // Create the OverlaySingleEdge the field initializer would have created, passing
        // Node::overlayEdges as mirror and omitting the optional onChange callback.
        val edge =
            OverlaySingleEdge(
                thisRef = instance,
                of = null,
                mirrorProperty = Node::overlayEdges,
                outgoing = false,
            )
        // Set the underlyingNodeEdge field.
        val edgeField = findField(OverlayNode::class.java, "underlyingNodeEdge")
        edgeField?.let {
            it.isAccessible = true
            it.set(instance, edge)
        }
        // Create and set the underlyingNode$delegate by instantiating the inner UnwrapDelegate.
        val delegateField = findField(OverlayNode::class.java, "underlyingNode\$delegate")
        delegateField?.let {
            it.isAccessible = true
            val delegate = edge.UnwrapDelegate<Node>()
            it.set(instance, delegate)
        }
    } catch (e: ReflectiveOperationException) {
        log.debug("Failed to init overlay node delegates for {}", type.simpleName, e)
    } catch (e: RuntimeException) {
        // Unsafe-allocated nodes have run no constructor; setters can throw IAE/CCE/NPE,
        // none of which are ReflectiveOperationException. Keep this best-effort.
        log.debug("Failed to init overlay node delegates for {}", type.simpleName, e)
    }
}

/**
 * Populates scalar properties from [nodeJson] into [instance]. Best-effort: catches all exceptions
 * (including [RuntimeException]s from Unsafe-allocated nodes' setters) so one half-populated node
 * does not abort the whole deserialization.
 */
private fun populateNode(
    instance: Node,
    nodeJson: JacksonNode,
    objectMapper: ObjectMapper,
    type: Class<*>,
) {
    try {
        objectMapper
            .readerForUpdating(instance)
            .readValue<Node>(objectMapper.treeAsTokens(nodeJson))
    } catch (e: JacksonException) {
        log.debug("Failed to populate scalar properties for {}", type.simpleName, e)
    } catch (e: RuntimeException) {
        // Unsafe-allocated nodes' setters can throw
        // NPE/IllegalArgumentException/ClassCastException.
        log.debug("Failed to populate scalar properties for {}", type.simpleName, e)
    }
}

/** Cached [sun.misc.Unsafe] accessor. */
private val unsafeInstance: sun.misc.Unsafe? =
    try {
        val field = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        field.get(null) as? sun.misc.Unsafe
    } catch (_: Exception) {
        null
    }

/**
 * Builds a [Scope] from its serialized JSON. A [Scope]'s constructor requires its `astNode`, so it
 * is built in phase 1b (once `astNode` exists) rather than phase 1. We resolve `astNode` through
 * the registry, construct the scope ([GlobalScope] has a no-arg constructor), then populate scalar
 * properties; scope-tree and `node -> scope` links are node references, filtered out here and
 * restored by [relinkScopes].
 */
private fun buildScope(
    type: Class<*>,
    scopeJson: JacksonNode,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
): Scope? {
    val astNode =
        scopeJson.get("astNode")?.takeIf { it.isTextual }?.let { registry.lookup(it.asText()) }
    // The simplest constructor is either no-arg (GlobalScope) or the single `astNode` one.
    val constructor = type.declaredConstructors.minByOrNull { it.parameterCount } ?: return null
    constructor.isAccessible = true
    val scope =
        when (constructor.parameterCount) {
            0 -> constructor.newInstance()
            1 -> constructor.newInstance(astNode ?: return null)
            else -> return null
        }
            as? Scope ?: return null
    // Populate scalar properties; node/edge/scope references are filtered out by [readModule].
    try {
        objectMapper.readerForUpdating(scope).readValue<Scope>(objectMapper.treeAsTokens(scopeJson))
    } catch (e: JacksonException) {
        log.debug("Failed to populate scalar properties for scope {}", scope.name, e)
    } catch (e: RuntimeException) {
        log.debug("Failed to populate scalar properties for scope {}", scope.name, e)
    }
    return scope
}

/**
 * Restores the scope "object web" for a single [node]: its own `scope`, and — if the node is itself
 * a [Scope] — its `astNode` and its place in the scope tree (`parent`/`children`). `globalScope`
 * derives from the parent chain and therefore needs no explicit wiring. Every reference is resolved
 * through the [registry]; ids that were never restored simply stay unset.
 */
private fun relinkScopes(node: Node, nodeJson: JacksonNode, registry: NodeRegistry) {
    nodeJson
        .get("scope")
        ?.takeIf { it.isTextual }
        ?.let { node.scope = registry.lookup(it.asText()) as? Scope }
    if (node !is Scope) return
    nodeJson
        .get("astNode")
        ?.takeIf { it.isTextual }
        ?.let { node.astNode = registry.lookup(it.asText()) as? AstNode }
    nodeJson
        .get("parent")
        ?.takeIf { it.isTextual }
        ?.let { node.parent = registry.lookup(it.asText()) as? Scope }
    nodeJson
        .get("children")
        ?.takeIf { it.isArray }
        ?.let { children ->
            node.children =
                children.mapNotNull { registry.lookup(it.asText()) as? Scope }.toMutableList()
        }
}

/**
 * Field names whose node references are restored by [relinkEdges] (edge containers) or
 * [relinkScopes] (the scope object web), and are therefore skipped by [relinkNodeReferences] to
 * avoid double-linking / clobbering them.
 */
private val NODE_REFERENCE_SKIP_NAMES = setOf("scope", "astNode", "parent", "children")

/**
 * Restores the plain (non-edge) node references of [node] from [nodeJson] — scalar references (e.g.
 * `refersTo`, `recordDeclaration`), node collections (e.g. `candidates`), and node-valued maps
 * (e.g. [Scope.symbols] / [Scope.typedefs]). Edge containers and the scope web are handled by
 * [relinkEdges] / [relinkScopes].
 *
 * Assignment is direct on the backing field rather than through Kotlin setters, so side-effecting
 * setters (e.g. [Reference.refersTo]'s, which mirrors into `usageEdges`) do not double-add: the
 * mirror edge containers are restored independently by [relinkEdges].
 */
private fun relinkNodeReferences(
    node: Node,
    nodeJson: JacksonNode,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
) {
    val fields = allFieldsByName(node.javaClass)
    for ((name, field) in fields) {
        if (name in NODE_REFERENCE_SKIP_NAMES || "Edge" in name) continue
        val jsonValue = nodeJson.get(name) ?: nodeJson.get(name.removePrefix("_")) ?: continue
        if (jsonValue.isNull) continue
        val fieldType = objectMapper.constructType(field.genericType)
        if (!isNodeReachable(fieldType)) {
            // Interface-typed fields (e.g. `Reference.resolutionHelper: HasType?`) hold Node
            // instances at runtime but [isNodeReachable] returns false for them. Resolve those
            // through the registry. Restricting to interface-typed fields avoids a registry lookup
            // for every textual field and prevents a string value that happens to match a node id
            // from being written into a non-node field.
            if (!jsonValue.isTextual) continue
            if (!field.type.isInterface) continue
            val resolved = registry.lookup(jsonValue.asText()) ?: continue
            if (!field.type.isAssignableFrom(resolved::class.java)) continue
            try {
                field.isAccessible = true
                if (!Modifier.isFinal(field.modifiers)) {
                    field.set(node, resolved)
                }
            } catch (_: Exception) {
                // Best-effort: skip any property we cannot assign.
            }
            continue
        }
        try {
            field.isAccessible = true
            val value = resolveNodeValue(fieldType, jsonValue, registry, objectMapper)
            if (value == null) continue
            if (Modifier.isFinal(field.modifiers)) {
                // `val` collection/map properties cannot be reassigned — populate in place.
                mergeInto(field.get(node), value)
            } else {
                field.set(node, value)
            }
        } catch (_: Exception) {
            // Best-effort: skip any property we cannot convert or assign.
        }
    }
}

/**
 * Populates an existing (final) mutable [target] collection/map with the elements of [resolved],
 * which was freshly built from JSON. Used for `val`-collection properties that cannot be
 * reassigned.
 */
private fun mergeInto(target: Any?, resolved: Any) {
    when (target) {
        is MutableCollection<*> -> {
            @Suppress("UNCHECKED_CAST")
            (target as MutableCollection<Any?>).addAll(resolved as Collection<Any?>)
        }
        is MutableMap<*, *> -> {
            @Suppress("UNCHECKED_CAST")
            (target as MutableMap<Any?, Any?>).putAll(resolved as Map<Any?, Any?>)
        }
    }
}

/**
 * Resolves a node-referencing [json] value of the given [type] to a live object, or `null` if it
 * cannot be resolved. Handles a scalar [Node] id, a collection of node ids, and a map whose values
 * are nodes (or collections of nodes). Map keys that are [Node]s or [Name]s are reconstructed via
 * the [registry] / [parseName], matching the write-path key serializers; any other key type is kept
 * as its raw string (it will not match a real lookup and is simply a no-op cache entry).
 */
private fun resolveNodeValue(
    type: JavaType,
    json: JacksonNode,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
): Any? {
    val raw = type.rawClass
    return when {
        Node::class.java.isAssignableFrom(raw) ->
            if (json.isTextual) registry.lookup(json.asText()) else null
        Collection::class.java.isAssignableFrom(raw) && json.isArray -> {
            val nodes = json.mapNotNull { if (it.isTextual) registry.lookup(it.asText()) else null }
            if (Set::class.java.isAssignableFrom(raw)) LinkedHashSet(nodes) else ArrayList(nodes)
        }
        Map::class.java.isAssignableFrom(raw) && json.isObject ->
            resolveNodeMap(type, json, registry, objectMapper)
        else -> null
    }
}

/**
 * Resolves a node-valued (or node-collection-valued) [Map] from its serialized [json]. Keys are
 * reconstructed to match the write-path key serializers: a [Node] key is resolved through the
 * [registry], a [Name] key is parsed from its `"<delimiter> <fullName>"` serialization, and any
 * other key type is kept as its raw string. Values are resolved via [resolveNodeValue].
 */
private fun resolveNodeMap(
    type: JavaType,
    json: JacksonNode,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
): MutableMap<Any?, Any?> {
    val keyType = type.keyType
    val valueType = type.contentType
    val keyIsNode = keyType?.let { Node::class.java.isAssignableFrom(it.rawClass) } == true
    val keyIsName = keyType?.let { Name::class.java.isAssignableFrom(it.rawClass) } == true
    val result = LinkedHashMap<Any?, Any?>()
    json.fields().forEach { (key, valueNode) ->
        if (valueNode.isNull) return@forEach
        val keyObj =
            when {
                keyIsNode -> registry.lookup(key)
                keyIsName -> parseName(key.substringAfter(' '), key.substringBefore(' '))
                else -> key
            }
        val valueObj =
            valueType?.let {
                // If the value (recursively) holds nodes, resolve those through the registry;
                // otherwise (e.g. a `List<KClass<out Pass<*>>>` of dirty pass classes) let Jackson
                // deserialize it normally with the registered deserializers.
                if (isNodeReachable(it)) {
                    resolveNodeValue(it, valueNode, registry, objectMapper)
                } else {
                    try {
                        // Use convertValue with the full JavaType (not the raw class) so that
                        // generic element types are preserved, e.g. a `List<KClass<out Pass<*>>>`
                        // deserializes each element via the registered KClassDeserializer rather
                        // than as a raw String.
                        objectMapper.convertValue(valueNode, it)
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        result[keyObj] = valueObj
    }
    return result
}

/**
 * Tries to trigger the lazy initialization of a nullable edge-container backing field (e.g.
 * `_memoryAddressEdges`) by invoking the corresponding Kotlin property getter method (e.g.
 * `getMemoryAddressEdges`). Many edge containers are lazily allocated via a custom getter on the
 * public property; calling the getter initializes the backing field so [relinkEdges] can populate
 * it.
 */
private fun triggerLazyEdgeGetter(node: Node, fieldName: String): EdgeCollection<Node, *>? {
    if (!fieldName.startsWith("_")) return null
    // Convert `_memoryAddressEdges` → `getMemoryAddressEdges`
    val propName = fieldName.removePrefix("_")
    val getterName = "get" + propName.replaceFirstChar { it.uppercase() }
    return try {
        val method = node.javaClass.getMethod(getterName)
        method.invoke(node) as? EdgeCollection<Node, *>
    } catch (_: Exception) {
        null
    }
}

/**
 * Instantiates a nullable [EdgeCollection] field (e.g. [Call.templateArgumentEdges]) that was left
 * `null` by the deserializer. Most edge containers have a single-arg constructor `(thisRef: Node)`;
 * we try that first, then fall back to the parameter-minimal constructor.
 */
private fun initNullableEdgeContainer(field: Field, node: Node): EdgeCollection<Node, *>? {
    val fieldType = field.type
    // Try the single-arg (Node) constructor first — most containers have one.
    val ctor = fieldType.declaredConstructors.minByOrNull { it.parameterCount } ?: return null
    ctor.isAccessible = true
    val args =
        ctor.parameters.map { p ->
            when {
                Node::class.java.isAssignableFrom(p.type) -> node
                Boolean::class.javaPrimitiveType == p.type -> true
                else -> null
            }
        }
    return try {
        @Suppress("UNCHECKED_CAST")
        ctor.newInstance(*args.toTypedArray<Any?>()) as? EdgeCollection<Node, *>
    } catch (e: Exception) {
        log.debug(
            "Could not instantiate nullable edge container {}: {}",
            fieldType.simpleName,
            e.message,
        )
        null
    }
}

/**
 * Describes one edge to (re-)create while relinking: the id of its target ("end") node and, when
 * available, the serialized edge object [edgeJson] holding the edge's own properties. For unwrapped
 * views of private containers (see [edgeDescriptorsFor]) only the target id is known, so [edgeJson]
 * is `null` and the edge is recreated with default properties.
 */
private class EdgeDescriptor(val endId: String, val edgeJson: JacksonNode?)

/**
 * Rebuilds outgoing edges of [node] from [nodeJson]. For each edge-container field, resolves
 * targets (see [edgeDescriptorsFor]), re-adds them to recreate correctly-typed edges, and copies
 * edge properties via [applyEdgeProperties]. Incoming mirrors are populated automatically.
 */
private fun relinkEdges(
    node: Node,
    nodeJson: JacksonNode,
    edgesById: Map<String, JacksonNode>,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
) {
    // Guards against creating the same serialized edge twice, should it ever be reachable via two
    // fields on the same node (e.g. a private backing field and a public alias).
    val processedEdgeIds = mutableSetOf<String>()

    for (field in SubgraphWalker.getAllEdgeFields(node.javaClass)) {
        field.isAccessible = true
        var container = field.get(node) as? EdgeCollection<Node, *>
        if (container == null) {
            // Nullable container (e.g. _memoryAddressEdges) — try lazy getter, then direct init.
            container = triggerLazyEdgeGetter(node, field.name)
            if (container == null) {
                // Not lazy (e.g. Call.templateArgumentEdges) — instantiate directly.
                if (edgeDescriptorsFor(field.name, nodeJson, edgesById).isEmpty()) continue
                container = initNullableEdgeContainer(field, node) ?: continue
                try {
                    field.set(node, container)
                } catch (_: Exception) {}
            }
        }
        if (!container.outgoing) continue

        for (descriptor in edgeDescriptorsFor(field.name, nodeJson, edgesById)) {
            val edgeId = descriptor.edgeJson?.id
            if (edgeId != null && !processedEdgeIds.add(edgeId)) continue
            val target = registry.lookup(descriptor.endId) ?: continue
            when (container) {
                is EdgeSingletonList<*, *, *> -> {
                    // An outgoing singleton edge is pre-populated at construction with a
                    // placeholder
                    // (typically a `ProblemExpression`), so we cannot `add` to it; `resetTo`
                    // replaces that placeholder with the real target.
                    @Suppress("UNCHECKED_CAST")
                    (container as EdgeSingletonList<Node, Node?, Edge<Node>>).resetTo(target)
                    descriptor.edgeJson?.let {
                        applyEdgeProperties(container.firstOrNull(), it, objectMapper, registry)
                    }
                }
                else ->
                    if (descriptor.edgeJson != null) {
                        // Recreate the edge and set its own properties in the creation `builder`.
                        // Distinct serialized edges keep their own identity here, so parallel edges
                        // between the same pair of nodes are preserved rather than collapsed.
                        //
                        // The target node's mirror collection may be null if the target was
                        // allocated via Unsafe (no constructor called). EdgeList.add inserts the
                        // edge into THIS container before invoking handleOnAdd, so a NPE from the
                        // mirror does not lose the outgoing edge.
                        try {
                            @Suppress("UNCHECKED_CAST") val edgeJson = descriptor.edgeJson
                            val isContextSensitive = edgeJson.has("callingContexts")
                            if (isContextSensitive) {
                                // CSDFG edges: override init to construct
                                // ContextSensitiveDataflow with parsed calling contexts.
                                val callingContexts =
                                    parseCallingContexts(edgeJson.get("callingContexts"), registry)
                                (container as EdgeCollection<Node, Edge<Node>>).add(
                                    target,
                                    init = { start, end ->
                                        ContextSensitiveDataflow(
                                            start,
                                            end,
                                            callingContexts = callingContexts,
                                        )
                                    },
                                ) {
                                    applyEdgeProperties(this, edgeJson, objectMapper, registry)
                                }
                            } else {
                                (container as EdgeCollection<Node, Edge<Node>>).add(target) {
                                    applyEdgeProperties(this, edgeJson, objectMapper, registry)
                                }
                            }
                        } catch (e: NullPointerException) {
                            log.debug("{} edge to {} failed", field.name, target.name)
                        }
                    } else if (container.none { it.end === target }) {
                        // Unwrapped view without an edge object: the target may already be linked
                        // via an edge's mirror container, so add it only once.
                        //
                        // Same NPE risk as above: the mirror's collection can be null for
                        // Unsafe-allocated nodes, and handleOnAdd throws after the outgoing
                        // edge is already inserted.
                        try {
                            container.add(target)
                        } catch (e: NullPointerException) {
                            log.debug("{} edge to {} failed (mirror null)", field.name, target.name)
                        }
                    }
            }
        }
    }
}

/**
 * Structural edge keys skipped by [applyEdgeProperties]. Complex node-referencing properties
 * (`granularity`, `callingContexts`) are handled by [parseGranularity] / [parseCallingContexts].
 */
private val EDGE_STRUCTURAL_KEYS =
    setOf("@id", "start", "end", "labels", "assumptions", "overlaying")

/**
 * Copies scalar properties from [edgeJson] onto [edge] (e.g. EOG `branch`, edge `index`).
 * `granularity` and `callingContexts` are handled separately because they contain node references
 * resolved via [registry]. Best-effort: unconvertible properties are skipped.
 */
private fun applyEdgeProperties(
    edge: Edge<*>?,
    edgeJson: JacksonNode,
    objectMapper: ObjectMapper,
    registry: NodeRegistry,
) {
    if (edge == null) return
    val fieldsByName = allFieldsByName(edge.javaClass)
    edgeJson.fields().forEach { (key, valueNode) ->
        if (key in EDGE_STRUCTURAL_KEYS || valueNode.isNull) return@forEach
        val field = fieldsByName[key] ?: return@forEach

        // granularity: sealed interface with node references — handled separately.
        if (key == "granularity" && field.type == Granularity::class.java) {
            val granularity = parseGranularity(valueNode, registry)
            if (granularity != null) {
                field.isAccessible = true
                field.set(edge, granularity)
            } else {
                log.warn("Could not restore granularity on {} edge, defaulting to Full", edge)
            }
            return@forEach
        }

        // callingContexts is set at construction in [relinkEdges]; skip here.
        if (key == "callingContexts") return@forEach

        if (Modifier.isFinal(field.modifiers)) return@forEach
        try {
            field.isAccessible = true
            field.set(edge, objectMapper.treeToValue(valueNode, field.type))
        } catch (_: Exception) {
            // Best-effort: skip any property we cannot convert or assign.
        }
    }
}

/** All declared fields of [type] and its supertypes, indexed by name (subclass wins on clashes). */
private fun allFieldsByName(type: Class<*>): Map<String, Field> {
    val fields = HashMap<String, Field>()
    var current: Class<*>? = type
    while (current != null && current != Any::class.java) {
        current.declaredFields.forEach { fields.putIfAbsent(it.name, it) }
        current = current.superclass
    }
    return fields
}

/**
 * Parses a serialized [Granularity] using the `@type` discriminator. Node references (e.g.
 * [FieldDataflowGranularity.partialTarget]) are resolved via [registry]. Returns `null` on failure.
 */
private fun parseGranularity(granJson: JacksonNode, registry: NodeRegistry): Granularity? {
    if (!granJson.isObject) return null
    val type = granJson.get("@type")?.asText() ?: return FullDataflowGranularity
    return when (type) {
        "FullDataflowGranularity" -> FullDataflowGranularity
        "PointerDataflowGranularity" -> {
            val target = granJson.get("pointerTarget")?.asText() ?: return null
            PointerDataflowGranularity(PointerAccess.valueOf(target))
        }
        "FieldDataflowGranularity" -> {
            val id = granJson.get("partialTarget")?.asText() ?: return null
            val field = registry.lookup(id)
            if (field is DeclarationField) {
                FieldDataflowGranularity(field)
            } else {
                log.warn("Could not resolve FieldDataflowGranularity target {}", id)
                null
            }
        }
        "IndexedDataflowGranularity" -> {
            val num = granJson.get("partialTarget")
            if (num?.isNumber == true) IndexedDataflowGranularity(num.numberValue()) else null
        }
        "StringIndexedDataflowGranularity" -> {
            val str = granJson.get("partialTarget")?.asText() ?: return null
            StringIndexedDataflowGranularity(str)
        }
        "PartialDataflowGranularity" -> {
            // Generic base type — partialTarget can be a node reference or a scalar.
            val target = granJson.get("partialTarget") ?: return null
            if (target.isTextual) {
                val node = registry.lookup(target.asText())
                if (node != null) {
                    PartialDataflowGranularity(node)
                } else {
                    PartialDataflowGranularity(target.asText())
                }
            } else if (target.isNumber) {
                PartialDataflowGranularity(target.numberValue())
            } else {
                null
            }
        }
        else -> {
            log.warn("Unknown granularity type '{}', defaulting to Full", type)
            FullDataflowGranularity
        }
    }
}

/**
 * Parses `callingContexts` JSON into [List<CallingContext>]. `@type` distinguishes In/Out; [Call]
 * node ids are resolved via [registry].
 */
private fun parseCallingContexts(
    ctxArray: JacksonNode,
    registry: NodeRegistry,
): List<CallingContext> {
    if (!ctxArray.isArray) return emptyList()
    return ctxArray.mapNotNull { ctxJson ->
        val type = ctxJson.get("@type")?.asText() ?: return@mapNotNull null
        val calls =
            ctxJson
                .get("calls")
                ?.mapNotNull { callId ->
                    val node = registry.lookup(callId.asText())
                    if (node == null) {
                        log.warn("Could not resolve Call {} in callingContext", callId.asText())
                    }
                    node as? Call
                }
                ?.toMutableList() ?: mutableListOf()
        when (type) {
            "CallingContextIn" -> CallingContextIn(calls)
            "CallingContextOut" -> CallingContextOut(calls)
            else -> {
                log.warn("Unknown callingContext type '{}'", type)
                null
            }
        }
    }
}

/**
 * Resolves edges to recreate for the container [fieldName]. Public containers are serialized as
 * arrays of edge ids (case 1); private containers are serialized via their unwrapped view, holding
 * target node ids directly without an edge object (case 2).
 */
private fun edgeDescriptorsFor(
    fieldName: String,
    nodeJson: JacksonNode,
    edgesById: Map<String, JacksonNode>,
): List<EdgeDescriptor> {
    // Case 1: the edge container itself (its serialized name may drop a leading underscore).
    val edgeIds = nodeJson.get(fieldName) ?: nodeJson.get(fieldName.removePrefix("_"))
    if (edgeIds != null && edgeIds.isArray) {
        return edgeIds.mapNotNull { idNode ->
            val edgeJson = edgesById[idNode.asText()] ?: return@mapNotNull null
            val endId = edgeJson.get("end")?.asText() ?: return@mapNotNull null
            EdgeDescriptor(endId, edgeJson)
        }
    }

    // Case 2: private container — derive its unwrapped view name.
    // Strip leading underscore: `_memoryAddressEdges` → `memoryAddresses`.
    val stripped = fieldName.removePrefix("_")
    val unwrappedName =
        when {
            stripped.endsWith("Edges") -> stripped.removeSuffix("Edges") + "s"
            stripped.endsWith("Edge") -> stripped.removeSuffix("Edge")
            else -> return emptyList()
        }
    val unwrapped = nodeJson.get(unwrappedName) ?: return emptyList()
    return when {
        unwrapped.isArray -> unwrapped.map { EdgeDescriptor(it.asText(), null) }
        unwrapped.isTextual -> listOf(EdgeDescriptor(unwrapped.asText(), null))
        else -> emptyList()
    }
}

/**
 * Finds a declared field named [name] in [type] or any of its superclasses (excluding [Any]).
 * Returns `null` if no such field exists.
 */
private fun findField(type: Class<*>, name: String): Field? {
    var current: Class<*>? = type
    while (current != null && current != Any::class.java) {
        current.declaredFields
            .find { it.name == name }
            ?.let {
                return it
            }
        current = current.superclass
    }
    return null
}

/** Sets a (possibly private or final) field of [obj] to [value] via reflection. */
private fun setField(obj: Any, fieldName: String, value: Any?) {
    val field = findField(obj.javaClass, fieldName) ?: return
    try {
        field.isAccessible = true
        field.set(obj, value)
    } catch (_: Exception) {
        // Best-effort
    }
}

/**
 * Relinks the [TranslationResult]'s non-Node sub-objects ([TranslationContext], [TypeManager],
 * [ScopeManager]) whose Node-typed properties resolved to `null` in phase 1. Resolves those
 * references, rebuilds [ScopeManager]'s private lookup maps from the scope tree, sets the
 * [ScopeManager.ctx] back-reference, and reinstantiates frontends from their persisted [Language]
 * nodes.
 */
private fun relinkTranslationContext(
    result: TranslationResult,
    resultJson: JacksonNode,
    registry: NodeRegistry,
    objectMapper: ObjectMapper,
) {
    val ctx = result.finalCtx
    val ctxJson = resultJson.get("finalCtx") ?: return

    // If finalCtx was not populated during phase 1 (e.g. TranslationResult was created via
    // Unsafe.allocateInstance), deserialize it now from the nested JSON.
    val ctxNonNull =
        if (ctx != null) {
            ctx
        } else {
            try {
                objectMapper.treeToValue(ctxJson, TranslationContext::class.java)?.also {
                    result.finalCtx = it
                }
            } catch (e: Exception) {
                log.debug("Could not deserialize finalCtx: {}", e.message)
                null
            }
        }
    if (ctxNonNull == null) return

    // --- TranslationContext fields ---

    // availableLanguages: List<Language<*>> (val with immutable backing list)
    val langIds = ctxJson.get("availableLanguages")?.takeIf { it.isArray }
    if (langIds != null) {
        val languages = langIds.mapNotNull { registry.lookup(it.asText()) as? Language<*> }
        setField(ctxNonNull, "availableLanguages", languages)
    }

    // currentComponent: Component? (var)
    val compId = ctxJson.get("currentComponent")?.takeIf { it.isTextual }?.asText()
    if (compId != null) {
        setField(ctxNonNull, "currentComponent", registry.lookup(compId) as? Component)
    }

    // --- ScopeManager fields ---
    val scopeManager = ctxNonNull.scopeManager
    val smJson = ctxJson.get("scopeManager")
    if (smJson != null) {
        // globalScope: GlobalScope (final field, set via reflection).
        val gsId = smJson.get("globalScope")?.takeIf { it.isTextual }?.asText()
        if (gsId != null) {
            val globalScope = registry.lookup(gsId) as? GlobalScope
            if (globalScope != null) setField(scopeManager, "globalScope", globalScope)
        }

        // currentScope: Scope (var, set via reflection).
        val csId = smJson.get("currentScope")?.takeIf { it.isTextual }?.asText()
        if (csId != null) {
            val currentScope = registry.lookup(csId) as? Scope
            if (currentScope != null) setField(scopeManager, "currentScope", currentScope)
        }
    }

    // Ensure the scope manager's ctx back-reference points to the restored context.
    setField(scopeManager, "ctx", ctxNonNull)

    // Rebuild the scope manager's private, unserialized lookup maps from the scope tree.
    rebuildScopeManagerMaps(scopeManager, registry)

    // --- TypeManager fields ---
    val typeManager = ctxNonNull.typeManager
    val tmJson = ctxJson.get("typeManager")
    if (tmJson != null) {
        // resolvedTypes: IdentitySet<Type> (val, mutable)
        val rtIds = tmJson.get("resolvedTypes")?.takeIf { it.isArray }
        if (rtIds != null) {
            val types = rtIds.mapNotNull { registry.lookup(it.asText()) as? Type }
            typeManager.resolvedTypes.clear()
            typeManager.resolvedTypes.addAll(types)
        }
    }

    // --- Frontends: reinstantiate from saved type names ---
    // Each entry is a bare @id string pointing to a Language node already in the registry.
    val frontendLangIds = ctxJson.get("executedFrontendLanguages")?.takeIf { it.isArray }
    if (frontendLangIds != null) {
        for (langIdNode in frontendLangIds) {
            val language = registry.lookup(langIdNode.asText()) as? Language<*>
            if (language != null) {
                ctxNonNull.executedFrontends.add(language.newFrontend(ctxNonNull))
            }
        }
    }
}

/**
 * Rebuilds [ScopeManager]'s private [scopeMap] (astNode -> scope, `null` -> global scope) and
 * [nameScopeMap] (FQN -> [NameScope]) by walking every restored [Scope]. Not serialized because
 * they are derivable from the scope tree.
 */
private fun rebuildScopeManagerMaps(scopeManager: ScopeManager, registry: NodeRegistry) {
    val scopeMap =
        (findField(scopeManager.javaClass, "scopeMap")?.let {
            it.isAccessible = true
            it.get(scopeManager) as? MutableMap<Any?, Scope>
        } ?: return)
    val nameScopeMap =
        (findField(scopeManager.javaClass, "nameScopeMap")?.let {
            it.isAccessible = true
            it.get(scopeManager) as? MutableMap<Name, NameScope>
        } ?: return)

    scopeMap.clear()
    nameScopeMap.clear()

    val globalScope = scopeManager.globalScope
    scopeMap[null] = globalScope

    for (scope in registry.all.filterIsInstance<Scope>()) {
        // GlobalScope is registered only under the null key; under its astNode it would
        // overwrite that TranslationUnit's FileScope.
        if (scope is GlobalScope) continue
        // Register the scope in scopeMap under its astNode (if it has one).
        scope.astNode?.let { scopeMap[it] = scope }

        // Register NameScopes in nameScopeMap by their astNode's name.
        if (scope is NameScope) {
            scope.astNode?.name?.let { nameScopeMap[it] = scope }
        }
    }
}
