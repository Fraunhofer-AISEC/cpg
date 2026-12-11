---
name: generate-query
description: Generate and compile-validate a runnable Kotlin CPG query using annotated concepts/operations and the CPG query DSL.
---

# Generate a Validated CPG Query

Your task is to translate the user's security, compliance, or code-analysis question into a runnable
Kotlin CPG query script against `result: TranslationResult`.

## Workflow

1. **Inspect all annotated concepts & operations first**:
   - Always call `cpg_query_context` first. It lists every concept and operation currently in the
     CPG (from catalog passes, `tagging.codyze.kts`, System One, or prior agent runs) together with
     the exact Kotlin `import` lines and selector snippets.
2. **Consult the Query DSL & Node Types**:
   - Call `cpg_query_api` before writing the query to use exact function names and parameters.
   - Call `cpg_node_types` or `cpg_search_nodes` when you need exact AST node types or members.
3. **Compile-validate and dry-run the query**:
   - Call `cpg_validate_query` (with `dryRun = true`, the default) on your complete Kotlin script.
   - If compilation fails or the dry-run returns an unexpected empty result, fix the imports or
     selectors and re-validate (up to 3 times).
4. **Respond clearly**:
   - Present the final validated Kotlin query inside a single fenced ```kotlin code block so the
     console's **Run Query** card can execute it directly with one click.
   - Briefly explain what the query checks and what the dry-run found.
