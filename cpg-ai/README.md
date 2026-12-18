# cpg-ai

AI components for the [Code Property Graph](../README.md). `cpg-ai` lets an LLM explore a CPG, tag
code with *concepts* and *operations*, and query data flows - either from an MCP client of your
choice or from the built-in, Koog-based agent.

| Component | Where | What it does |
|---|---|---|
| **MCP server** | `ai.mcp` | Exposes the CPG as MCP tools (analyze, list, inspect, tag, query data flow) and one prompt. |
| **Chat agent** | `ai.ChatService` | An LLM tool-calling loop (built on [Koog](https://github.com/JetBrains/koog)) that talks to the MCP server, with history compression, session memory, and skills. |
| **LLM providers** | `ai.clients` | Resolves `application.conf` into a Koog executor: any OpenAI-compatible endpoint (vLLM, Ollama, mlx, OpenAI, ...) or Gemini. |
| **Skills** | `ai.skills` | [Agent Skills](https://agentskills.io) discovery; skill files are read through a file tool jailed to `.agents/skills/`. |

You can use the MCP server on its own (most common), the chat agent on top of it, or embed both in
your own application (that is how `codyze-console` uses it).

## Quick start

The module is enabled by `enableAIModule=true` in `gradle.properties` (see
`gradle.properties.example`). Which languages can be analyzed depends on which `cpg-language-*`
modules are enabled in the same file when you build.

```bash
./gradlew :cpg-ai:installDist
```

This produces `cpg-ai/build/install/cpg-mcp/bin/cpg-mcp` (the start script sets `-Xss515m -Xmx8g`).

| Transport | Command | Endpoint |
|---|---|---|
| stdio (default) | `cpg-mcp` | stdin/stdout |
| Streamable HTTP | `cpg-mcp --http 8080` | `http://localhost:8080/mcp` |
| SSE | `cpg-mcp --sse 8080` | `http://localhost:8080` (usable with the MCP inspector) |

`--http` and `--sse` are mutually exclusive. `--host <ip>` sets the bind address, which is
`127.0.0.1` (this machine only) unless you say otherwise.

> **Security:** the server has **no authentication**, and any client that can reach it can make it
> read any file the process can read (`cpg_analyze` takes a `path`, `cpg_get_node` returns code) and
> change the analysis. That is why it only listens on loopback by default. Bind another address,
> e.g. `--host 0.0.0.0` for use from a container or another machine, only on a network you trust or
> behind something that authenticates; a warning is logged when you do.

### Connecting an MCP client

For clients that launch a stdio server (e.g. Claude Desktop), add to the client's `mcpServers`:

```json
{
  "mcpServers": {
    "cpg": { "command": "/path/to/cpg-ai/build/install/cpg-mcp/bin/cpg-mcp" }
  }
}
```

For OpenWebUI, see [OpenWebUI.md](src/main/kotlin/de/fraunhofer/aisec/cpg/ai/mcp/OpenWebUI.md).

## A typical session

1. **Analyze.** `cpg_analyze` with either `path` (file or project directory; the project layout is
   detected automatically) or `content` + `extension` (a snippet). This replaces any previously
   analyzed graph.
2. **Explore.** `cpg_list_functions`, `cpg_list_records`, `cpg_list_calls` and
   `cpg_list_concepts_and_operations` return compact entries (one-line signatures for functions,
   records and calls; `detail: true` for more), 20 per page by default - use
   `limit`/`offset` for more (as do `cpg_list_calls_to`, `cpg_dfg_backward` and
   `cpg_list_llm_concepts_operations`). `cpg_get_functions_by_name` is cheaper than listing when you already
   know the names. `cpg_get_node` returns the full details (including code) of one node id.
3. **Tag.** Attach concepts ("what something *is*") and operations ("what something *does*") to
   nodes, see [Concepts and operations](#concepts-and-operations).
4. **Query.** `cpg_dataflow` (is there a flow from concept A to concept B?), `cpg_dfg_backward`
   (where does this value come from?), `cpg_get_last_write` (which writes may have produced this
   value?).

Prefer finer control over what is computed? `cpg_translate` builds only the AST, `cpg_list_passes`
shows the available passes with their dependencies, and `cpg_run_pass` runs one pass (plus whatever
it depends on) for a single node.

## Tool reference

All node ids come from earlier tool results; the model must never invent them. "Writes" means the
tool changes shared server state (see [Concurrency](#concurrency)).

| Tool | Purpose | Writes |
|---|---|---|
| `cpg_analyze` | Parse code and run the default passes (plus CDG/PDG). Arguments: `path` or `content`+`extension`. | graph (replaces it) |
| `cpg_translate` | Parse code into the AST only, no passes. Same arguments. | graph (replaces it) |
| `cpg_list_passes` | List available passes, their dependencies and expected node type. | - |
| `cpg_run_pass` | Run a pass (`passName` = FQN) on a node (`nodeId`), including unmet dependencies. | graph |
| `cpg_overview` | Compact, fixed-size overview: counts, files with most functions, most called and external functions, entry point candidates. Call it first. | - |
| `cpg_list_functions` | Functions as `nodeId` + one-line `signature` with location (`parse(char*) @ parser.c:40`); `detail: true` adds name, parameters and callees (no code). Filter by `pattern`, `file`, `calls`; paginated. | - |
| `cpg_list_records` | Classes/structs as `nodeId` + `signature` (`struct Connection @ net.h:12`); `detail: true` adds method and field names. Filter by `pattern`, `file`; paginated. | - |
| `cpg_list_calls` | Calls as `nodeId` + `signature` (`memcpy(buf, src, len) @ net.c:142`); `detail: true` adds argument names and resolved targets (no code). Filter by `pattern` (called function's name), `file`; paginated. | - |
| `cpg_list_calls_to` | Calls to the function/method with the given `name`. Paginated. | - |
| `cpg_list_call_args` | Arguments of the call with the given `id`. | - |
| `cpg_list_call_arg_by_name_or_index` | One argument of a call, by `argumentName` or `index`. | - |
| `cpg_get_node` | Complete information (including code) for one node `id`. | - |
| `cpg_get_functions_by_name` | Batch lookup of functions by local name; `includeCode=false` omits bodies. | - |
| `cpg_list_concepts_and_operations` | Concepts/operations already applied in the graph. Paginated. | - |
| `cpg_list_available_concepts` / `cpg_list_available_operations` | The built-in concept/operation catalog (FQNs). | - |
| `cpg_apply_concepts` | Apply built-in concepts/operations (by FQN) to nodes. | graph |
| `cpg_list_llm_concepts_operations` | The persisted, LLM-defined concept schemas (`concepts.yaml`). Paginated. | - |
| `cpg_add_or_update_llm_concept` | Declare/replace an LLM-defined concept schema (matched by name). | `concepts.yaml` |
| `cpg_suggest_llm_concepts_and_operations` | Validate a concept proposal's node ids without applying it. | - |
| `cpg_add_llm_concept_and_operations` | Apply LLM-defined concepts and their operations to nodes; also records their schemas. | graph, `concepts.yaml` |
| `cpg_dataflow` | Forward, intra-procedural, may-flow query between two applied concepts (`from`, `to`). | - |
| `cpg_dfg_backward` | The nodes on all backward DFG paths from a node, as one JSON array. Paginated. | - |
| `cpg_get_last_write` | One-hop reaching writes of a node. | - |

Prompt: `suggest_concepts` (optional argument `description` to focus the analysis) guides a model
through exploring the CPG and proposing overlays for security-relevant nodes. Fetch it with
`ChatService.getPrompt` or your client's prompt picker and use its messages as the opening turn.

## Concepts and operations

There are two ways to tag nodes:

- **Built-in catalog** - concepts/operations that exist as classes in `cpg-concepts`. List them with
  `cpg_list_available_*`, apply them with `cpg_apply_concepts` by fully qualified class name.
- **LLM-defined (generic)** - the model invents the vocabulary. It first declares a schema with
  `cpg_add_or_update_llm_concept` (concept, operations, and typed properties with descriptions), then
  applies instances with `cpg_add_llm_concept_and_operations`. Schemas are persisted to a YAML file
  (`concepts.yaml` in the working directory by default; embedders choose the path) so later calls and
  later runs reuse them.

A schema property can declare a `fixedValue`, which overrides whatever the model supplies when
applied. A property of type `NodeReference` holds a real node id, which is resolved to the node
itself (and fails the application if the node does not exist). Every applied concept/operation also
participates in the data-flow graph.

## The chat agent

`ChatService` runs an LLM tool-calling loop against the MCP server. It is a library class, not a
CLI - embed it in a host application.

### Configuration

`ChatService.createIfConfigExist()` reads `application.conf` (standard
[Typesafe Config](https://github.com/lightbend/config) lookup, e.g. on the classpath or via
`-Dconfig.file=...`); copy `src/main/resources/application.conf.example` to start:

```hocon
llm.clients {
  vLLM   { baseUrl = "http://localhost:8000", contextLength = 262144 }   # contextLength optional
  openai { baseUrl = "https://api.openai.com", apiKeyEnv = "CODYZE_OPENAI_API_KEY" }
  gemini { baseUrl = "https://generativelanguage.googleapis.com/v1beta", apiKeyEnv = "CODYZE_GEMINI_API_KEY" }
}
mcp.serverUrl = "http://localhost:8081/mcp"
```

- A client named `gemini` uses the Gemini provider; every other name is treated as OpenAI-compatible.
- API keys are never stored in the file: `apiKeyEnv` names the environment variable to read.
- The model's context window is `contextLength` if set, else `max_model_len` reported by the server's
  `/v1/models` (vLLM), else a conservative 128k default. It drives history compression and
  oversized-result truncation - per request, for the model that request uses - so set it
  explicitly for servers that do not report it.
- Optional `llm.generation { temperature, maxTokens, reasoningEffort, frequencyPenalty,
  presencePenalty, topP, stop }` sets the generation parameters of every call (see the example
  config). `temperature` and `maxTokens` apply to every client; the rest only to OpenAI-compatible
  ones. An invalid `reasoningEffort` fails at startup, naming the accepted values. Embedders can
  also pass them as `ChatService` constructor arguments.
- Optional per OpenAI-compatible client: `requestTimeoutMillis` (request and socket timeout of LLM
  calls; not used for `gemini`) and `insecureTls = true` (accept any certificate for any host from
  that server, e.g. one signed by an internal CA - no chain validation, no hostname check; intended
  only for trusted internal networks, and a warning is logged).
- Optional per client: `streaming` (default `true`). With `streaming = false`, chat requests to that
  client ask for complete responses instead of streamed ones; tool calls, tool results, the agent
  loop, the final answer and the task status work the same, but each answer's text arrives in one
  event. 

### Using it

```kotlin
val chat = ChatService.createIfConfigExist() ?: error("no llm.clients configured")
chat.connect()                       // connects to mcp.serverUrl, discovers tools and skills

chat.chat(
    ChatRequestJSON(
        messages = listOf(ChatMessageJSON("user", "Which functions touch the network?")),
        client = "vLLM",
        model = "my-model",
        sessionId = "batch-1",       // keep tool-call history across calls; null = stateless
    )
).collect { event -> println(event) }   // JSON events, see below

chat.evictSession("batch-1")         // free the session's history when you are done
chat.close()
```

`close()` closes the `HttpClient` and `LlmProviderConfig` the service was created with, including
the executors the config built: one per client and model, shared by all chats. A host that shares
one `LlmProviderConfig` between several services closes it through the last of them.

`chat()` returns a `Flow<String>` of JSON events, each with a `type`:

| `type` | Meaning |
|---|---|
| `text` | Assistant text. |
| `reasoning` | Model reasoning content, if the model produces it. |
| `tool_result` | A tool was called: `toolName`, `args`, `content`. |
| `task_status` | Structured completion signal: `done`, `resolvedItems`. |
| `usage` | Token usage summed over the whole call. |
| `final_history` | The conversation after in-call compression, for callers that resend history (only needed when `sessionId` is null). |
| `keepalive` | Sent first, covers a slow model cold start. Ignore it. |

Other useful methods: `getSkills()`, `getPrompt(name, arguments)`, `callTool(name, arguments)`,
`listAvailableProviders()`.

### What happens inside a call

- **Loop:** the model calls tools until it answers in plain text; at most `maxAgentIterations`
  (default 100) round trips. A text-only reply gets one nudge to continue before it counts as done,
  then the model is asked for a structured `task_status`. Tool calls that a weaker model writes as
  fenced JSON or `<tool_call>` text instead of using function calling are recognized as well.
- **History compression:** once the prompt exceeds 100 messages, or about a third of the context
  window, older turns are compressed into extracted facts (`defaultHistoryCompressionConcepts`; pass
  your own for a different task vocabulary) while the last 30 messages stay verbatim.
- **Failed tool calls:** the system prompt lets the model correct an argument that the error names
  (missing field, malformed id) and call again, at most twice and never with identical arguments;
  for any other failure, or if the retries fail, it moves on. The iteration limit above is the hard
  stop if it ignores this.
- **Oversized results:** as a last resort, a single tool result larger than half the context window is
  truncated, with a warning in the log. Pagination on the list tools usually keeps results well below
  that.
- **Parallel tools:** when the model requests several tool calls in one turn, only tools that
  announce `readOnlyHint` (see [Extending and embedding](#extending-and-embedding)) run concurrently; everything else runs
  sequentially, in the order given. A tool without the hint is therefore sequential.

## Skills

A skill is a directory `.agents/skills/<name>/SKILL.md` (relative to the working directory) with
YAML frontmatter (`name`, `description`) followed by Markdown instructions; `name` must be
lower-case words joined by hyphens. `connect()` discovers them and adds a catalog to the system
prompt. The model "activates" a skill by reading its `SKILL.md` with `__read_file__`
(`__list_directory__` is also available).

Those two file tools are the **only** file access the model gets, and they are jailed to
`.agents/skills/`: any other path - including `../` escapes and symlinks that point outside it - is
rejected. The agent can otherwise only reason through the CPG.

## Extending and embedding

Run the server inside your own process:

```kotlin
val server = configureServer()                          // all default tools and the prompt
val http = runHttpMcpServerUsingKtorPlugin(port = 8081, host = DEFAULT_MCP_HOST, server = server, wait = false)
registerSession("my-project", translationResult)        // a graph the tools operate on
```

`configureServer { ... }` takes a lambda (a `Server.() -> Server`, so end it with `this`) that
registers the tools *instead of* the default set, so you can pick a subset or add your own. A custom
tool gets its JSON schema generated from a Kotlin payload class (non-nullable property = required,
`@Description` = parameter description):

```kotlin
fun Server.myTool() =
    addTool<MyPayload>(name = "my_tool", description = "...", readOnly = true) {
        session: CpgSession, payload ->
        CallToolResult(content = listOf(TextContent("...")))
    }
```

Register every tool through `addTool<T>` or `addToolWithoutCpg<T>` (for a handler that does not work
on the graph: it gets only the payload and runs without `CpgLock`), never through the MCP SDK's own
`addTool`; use `NoArguments` as the payload of a tool that takes none. Only these helpers decode
arguments the standard way: a call whose arguments do not fit the payload is answered with every
problem at once (missing fields, wrong JSON types, nulls) and the expected shape, without running
the handler, so the model can fix them in one retry. A host can check its whole tool set in a test,
with `toolRegistrationProblems()` from cpg-ai's test fixtures (the `test-fixtures` jar):

```kotlin
assertEquals(emptyList(), server.toolRegistrationProblems())
```

It reports tools registered past the helpers and tools that do not answer wrongly typed arguments
with that problem list.

Rules for tools: the handler is not `suspend`, and the description of the payload's parameters is
appended to the tool description automatically, so do not repeat it. `readOnly` is required in both
`addTool` and `addToolWithoutCpg`, so every tool has to decide. Pass `false` if the handler changes
the graph or does a read-modify-write on a file shared with other tools (see
[Concurrency](#concurrency)); such a tool runs exclusively and, within one chat turn, sequentially
in the order the model called it. Both announce it to clients as the MCP annotation
`readOnlyHint`, and the chat runs only tools that announce `true` concurrently.

A `addTool` handler gets the `CpgSession` the call is for (see [Concurrency](#concurrency)): its
`translationResult`, the `translationContext` that `cpg_run_pass` runs further passes with, and
`nodeToPass`, the bookkeeping of which pass ran on which node. A host only needs to register its
graph with `registerSession(name, result)`; registering again under the same name replaces the
session, bookkeeping included, as `cpg_analyze`/`cpg_translate` do.

Tools find nodes by id through `session.findNodeById(id)`, which uses the session's index of the
graph's AST nodes (`nodeIndex`), built on first use (a plain search walks the whole AST per lookup:
about a second on a 190,000-node graph). The index is dropped when `cpg_run_pass` may have changed
the AST; a host that adds or removes AST nodes itself, e.g. by running passes directly on the served
graph, must call `session.nodeIndex.invalidate()` afterwards. Attaching overlays does not change the AST and
needs nothing.

## Concurrency

The server keeps **one `CpgSession` per analyzed project** in `analysisSessions`, keyed by the
project name: `cpg_analyze` and `cpg_translate` return it, and `registerSession` takes it. Every CPG
tool takes a `projectName`, which may be omitted while only one project is analyzed. All sessions
live in one process; keep that in mind before sharing a server between independent users or runs.

A graph is not thread-safe, so tool calls go through its session's `CpgLock`, a read/write lock:

- Tools registered through `addTool` run under the **read** lock by default, so any number of
  queries run in parallel.
- Tools registered with `readOnly = false` run under the **write** lock, alone: `cpg_apply_concepts`,
  `cpg_run_pass` and `cpg_add_llm_concept_and_operations`. `cpg_analyze` and `cpg_translate` take it
  for the whole analysis, since they replace the graph. These are the tools marked *graph* in the
  *Writes* column above. While one runs, every other call on that project waits. A re-analysis
  replaces the project's session while holding the old one's write lock; a call that waited for it
  then runs on the new session.
- Tools registered with `addToolWithoutCpg` run without `CpgLock` and never wait for graph readers:
  `cpg_list_passes`, `cpg_list_available_concepts`, `cpg_list_available_operations` and
  `cpg_list_llm_concepts_operations` do not touch the graph, and `cpg_add_or_update_llm_concept`
  only writes `concepts.yaml` (atomically, behind its own small lock). `cpg_analyze` and
  `cpg_translate` are registered this way too, but take the write lock themselves.

Both sides are reentrant, and a write holder may read. A tool that already holds the read lock cannot
take the write lock (it would deadlock), so `CpgLock.write` throws instead - register such a tool with
`readOnly = false`. Code that touches a session's graph outside an MCP call can use
`session.lock.read { }` / `session.lock.write { }` itself.

## Development

```bash
./gradlew :cpg-ai:test               # unit tests
./gradlew :cpg-ai:integrationTest    # end-to-end MCP tests (need the language frontends)
./gradlew spotlessApply              # format before committing
```
