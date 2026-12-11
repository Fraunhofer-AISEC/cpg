<script lang="ts">
  import { endpoints, postJson } from '$lib/api';
  import { Button, Icon } from '$lib/components/ide';
  import type { GraphSlice } from '$lib/graph';
  import type { ExecuteQueryResponseJSON, QueryValidationStatus } from '$lib/types';

  interface Props {
    /** The Kotlin CPG query code extracted from the agent's answer. */
    queryCode: string;
    /** The outcome of `cpg_validate_query` for exactly this code, `null` if it was not validated. */
    validation?: QueryValidationStatus | null;
    /** Jumps to a node returned by the query in the code editor. */
    onRevealNode?: (nodeId: string) => void;
    /** Opens the query's dataflow/execution paths in the graph panel. */
    onShowGraph?: (graph: GraphSlice, pathCount: number) => void;
  }

  let { queryCode, validation = null, onRevealNode, onShowGraph }: Props = $props();

  type Tone = 'ok' | 'warn' | 'bad' | 'neutral';

  /** What the badge says about the validation, and how it is colored. */
  const BADGES: Record<
    QueryValidationStatus | 'none',
    { label: string; title: string; tone: Tone }
  > = {
    passed: {
      label: 'Validated',
      title: 'Compiles, and its dry-run on the CPG returned a result',
      tone: 'ok'
    },
    empty: {
      label: 'Empty dry-run',
      title: 'Compiles, but its dry-run on the CPG returned nothing',
      tone: 'warn'
    },
    no_value: {
      label: 'Returns no value',
      title: 'Compiles, but its last expression is not a result',
      tone: 'warn'
    },
    compiled: { label: 'Compiles', title: 'Compiles; it was not run on the CPG', tone: 'neutral' },
    compile_error: { label: 'Does not compile', title: 'The query does not compile', tone: 'bad' },
    runtime_error: {
      label: 'Dry-run failed',
      title: 'Compiles, but failed when run on the CPG',
      tone: 'bad'
    },
    timeout: {
      label: 'Dry-run timed out',
      title: 'Compiles, but its dry-run on the CPG did not finish in time',
      tone: 'warn'
    },
    none: {
      label: 'Not validated',
      title: 'The agent did not validate exactly this code',
      tone: 'neutral'
    }
  };

  const TONES: Record<Tone, string> = {
    ok: 'border-ok-line bg-ok-soft text-ok',
    warn: 'border-warn-line bg-warn-soft text-warn',
    bad: 'border-bad-line bg-bad-soft text-bad',
    neutral: 'border-line bg-sunken text-ink-muted'
  };

  const badge = $derived(BADGES[validation ?? 'none']);

  let running = $state(false);
  let response = $state<ExecuteQueryResponseJSON | null>(null);
  let error = $state<string | null>(null);
  let latencyMs = $state<number | null>(null);
  let copied = $state(false);
  let showRaw = $state(false);

  const nodes = $derived(response?.nodes ?? []);
  const graph = $derived(response?.graph ?? null);
  const pathCount = $derived(response?.pathCount ?? 0);

  const verdictStyle = $derived.by(() => {
    switch (response?.verdict) {
      case 'pass':
        return { box: 'border-ok-line bg-ok-soft text-ok', icon: 'check' as const };
      case 'fail':
      case 'error':
        return { box: 'border-bad-line bg-bad-soft text-bad', icon: 'close' as const };
      case 'findings':
        return { box: 'border-brand-line bg-brand-soft text-brand', icon: 'code' as const };
      default:
        return { box: 'border-line bg-sunken text-ink-soft', icon: 'code' as const };
    }
  });

  function shortFile(path: string | null | undefined): string {
    if (!path) return '';
    return path.split('/').pop() ?? path;
  }

  async function runQuery() {
    running = true;
    error = null;
    response = null;
    showRaw = false;
    const start = performance.now();
    try {
      const res = await postJson<ExecuteQueryResponseJSON>(endpoints.queries, {
        scriptCode: queryCode
      });
      response = res;
      latencyMs = Math.round(performance.now() - start);
    } catch (err: unknown) {
      error = err instanceof Error ? err.message : String(err);
    } finally {
      running = false;
    }
  }

  async function copyCode() {
    try {
      await navigator.clipboard.writeText(queryCode);
      copied = true;
      setTimeout(() => (copied = false), 1500);
    } catch {
      // Clipboard unavailable
    }
  }
</script>

<div class="my-2 overflow-hidden rounded-lg border border-brand-line bg-surface shadow-xs">
  <div
    class="flex items-center justify-between gap-2 border-b border-line bg-brand-soft px-2.5 py-1.5"
  >
    <div class="flex items-center gap-1.5">
      <Icon name="code" size={13} class="text-brand" />
      <span class="text-ui font-semibold text-ink">CPG Query</span>
      <span
        class="inline-flex items-center gap-0.5 rounded-full border px-1.5 py-0.25 text-label font-medium {TONES[
          badge.tone
        ]}"
        title={badge.title}
      >
        {#if validation === 'passed'}
          <Icon name="check" size={10} />
        {/if}
        {badge.label}
      </span>
      {#if latencyMs !== null && !running}
        <span class="font-mono text-label text-ink-muted">· {latencyMs} ms</span>
      {/if}
    </div>
    <div class="flex items-center gap-1">
      <Button variant="ghost" onclick={copyCode}>
        <Icon name="copy" size={12} />
        <span>{copied ? 'Copied' : 'Copy'}</span>
      </Button>
      <Button
        variant="primary"
        disabled={running || validation === 'compile_error'}
        onclick={runQuery}
      >
        <span>{running ? 'Running…' : 'Run Query'}</span>
        {#if !running}
          <Icon name="arrow-right" size={12} />
        {/if}
      </Button>
    </div>
  </div>

  {#if error}
    <div class="border-t border-bad-line bg-bad-soft px-2.5 py-2 text-label text-bad">
      {error}
    </div>
  {/if}

  {#if response}
    <div class="border-t border-line bg-canvas px-2.5 py-2">
      <!-- Structured verdict banner + Show in Graph + Raw toggle -->
      <div
        class="flex flex-wrap items-center justify-between gap-2 rounded-md border px-2.5 py-1.5 {verdictStyle.box}"
      >
        <div class="flex min-w-0 items-center gap-1.5 text-ui font-semibold">
          <Icon name={verdictStyle.icon} size={13} />
          <span class="truncate">{response.summary || 'Query executed'}</span>
        </div>
        <div class="flex shrink-0 items-center gap-1">
          {#if graph && graph.nodes.length > 0 && onShowGraph}
            <Button variant="outline" onclick={() => onShowGraph?.(graph, pathCount)}>
              <Icon name="swap" size={12} />
              <span>Show in Graph{pathCount > 0 ? ` (${pathCount})` : ''}</span>
            </Button>
          {/if}
          <Button variant="ghost" onclick={() => (showRaw = !showRaw)}>
            <span>{showRaw ? 'Hide raw' : 'Raw'}</span>
          </Button>
        </div>
      </div>

      <!-- Clickable affected CPG nodes -->
      {#if nodes.length > 0}
        <ul
          class="mt-2 flex max-h-56 flex-col divide-y divide-line overflow-y-auto rounded-md border border-line bg-surface"
        >
          {#each nodes as node (node.nodeId)}
            <li class="flex items-center justify-between gap-2 px-2.5 py-1.5 hover:bg-sunken">
              <div class="min-w-0 flex-1">
                <div class="flex flex-wrap items-center gap-1.5">
                  {#if node.passed === true}
                    <span class="h-1.5 w-1.5 shrink-0 rounded-full bg-ok" title="Evaluated true"
                    ></span>
                  {:else if node.passed === false}
                    <span class="h-1.5 w-1.5 shrink-0 rounded-full bg-bad" title="Evaluated false"
                    ></span>
                  {/if}
                  <span
                    class="rounded border border-line bg-canvas px-1.5 py-0.25 font-mono text-label text-ink-muted"
                  >
                    {node.type}
                  </span>
                  <span class="truncate font-mono text-label font-medium text-ink">
                    {node.code || node.name}
                  </span>
                </div>
                {#if node.detail && node.detail !== node.code}
                  <p class="mt-0.5 truncate text-label text-ink-muted">{node.detail}</p>
                {/if}
              </div>
              {#if node.fileName}
                <button
                  type="button"
                  class="shrink-0 rounded font-mono text-label text-brand hover:underline focus-visible:outline-2 focus-visible:outline-brand"
                  title="Jump to code"
                  onclick={() => onRevealNode?.(node.nodeId)}
                >
                  {shortFile(node.fileName)}{node.startLine ? `:${node.startLine}` : ''}
                </button>
              {/if}
            </li>
          {/each}
        </ul>
      {/if}

      {#if showRaw || (nodes.length === 0 && !graph)}
        <pre
          class="mt-2 max-h-48 overflow-auto rounded border border-line bg-surface p-2 font-mono text-label whitespace-pre-wrap text-ink">{response.result}</pre>
      {/if}
    </div>
  {/if}
</div>
