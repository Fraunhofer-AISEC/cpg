<script lang="ts">
  import { Icon } from '$lib/components/ide';
  import type { NodeJSON, NodePathsJSON, NodeSliceJSON, ToolResult } from '$lib/types';
  import type { ToolCallLabel } from '$lib/toolLabels';

  /**
   * A tool call of the agent as a numbered step of its evidence trail: the tool, a short summary,
   * and, expanded, the nodes it returned as rows like in the inspector. Clicking a row shows the
   * node in the code; the raw result is behind a toggle. Pointing at the step makes its nodes stand
   * out in the code, clicking its number steps through them.
   */
  interface Props {
    toolResult: ToolResult;
    /**
     * The call with its main argument; without it, only the tool is named. How it was called, e.g.
     * the graph of a slice, is part of the summary
     */
    label?: ToolCallLabel;
    step: number;
    /** Whether the answer cites a node the step returned, i.e. relies on the step */
    used?: boolean;
    /** The nodes the tool returned, resolved to their locations */
    nodes: NodeJSON[];
    /** The paths the tool returned, if it searched for paths */
    paths?: NodePathsJSON | null;
    /** The slice the tool computed, if it computed one */
    slice?: NodeSliceJSON | null;
    /** The inspected node, which is highlighted among the rows */
    selectedId?: string | null;
    onSelect: (ref: NodeJSON) => void;
    /** Shows the step in the code and goes to its first node */
    onActivate: () => void;
    onHover: (hovered: boolean) => void;
  }

  let {
    toolResult,
    label,
    step,
    used = false,
    nodes,
    paths,
    slice,
    selectedId,
    onSelect,
    onActivate,
    onHover
  }: Props = $props();

  let expanded = $state(false);
  let showAll = $state(false);
  let showRaw = $state(false);
  const preview = 8;

  const toolName = $derived(toolResult.toolName || 'tool');

  // Koog's file tool, which the model uses to "activate" a skill by reading its SKILL.md
  const READ_FILE_TOOL = '__read_file__';

  // The name of the skill if the step read a skill's SKILL.md (the name is its directory)
  const skillName = $derived.by(() => {
    const path = toolResult.args?.path;
    if (toolName !== READ_FILE_TOOL || typeof path !== 'string') return null;
    return path.match(/([^/\\]+)[/\\]SKILL\.md$/)?.[1] ?? null;
  });
  const toolLabel = $derived(skillName ? 'skill' : toolName);

  // What the step found, e.g. "3 nodes in 2 files", or the start of a text result
  const summary = $derived.by(() => {
    const content = toolResult.content;
    if (toolResult.isError) return 'error';
    if (skillName) return skillName;
    const suggested = (content as { name?: unknown } | null | undefined)?.name;
    if (toolName === 'cpg_suggest_llm_concepts_and_operations' && typeof suggested === 'string')
      return `suggests ${suggested}`;
    if (slice) {
      const count = `${slice.statements.length}${slice.truncated ? '+' : ''}`;
      return `${slice.graph} ${slice.direction.toLowerCase()} · ${count} ${slice.statements.length === 1 ? 'statement' : 'statements'}`;
    }
    if (paths) {
      const count = `${paths.paths.length}${paths.truncated ? '+' : ''}`;
      return `${paths.kind} · ${count} ${paths.paths.length === 1 ? 'path' : 'paths'}`;
    }
    if (nodes.length > 0) {
      const files = new Set(nodes.map((n) => n.fileName).filter(Boolean)).size;
      const what = `${nodes.length} ${nodes.length === 1 ? 'node' : 'nodes'}`;
      return files > 1 ? `${what} in ${files} files` : what;
    }
    if (typeof content === 'string') {
      const text = content.trim();
      if (!text) return 'done';
      return text.length <= 60 ? text : text.slice(0, 57) + '…';
    }
    return 'done';
  });

  const raw = $derived(
    typeof toolResult.content === 'string'
      ? toolResult.content
      : JSON.stringify(toolResult.content, null, 2)
  );

  const shownNodes = $derived(showAll ? nodes : nodes.slice(0, preview));

  // What clicking the number of the step does, and whether the answer relies on it
  const activateTitle = $derived.by(() => {
    const action = slice
      ? `Step ${step}: show its slice in the graph`
      : paths
        ? `Step ${step}: show its ${paths.paths.length === 1 ? 'path' : 'paths'} in the code`
        : nodes.length
          ? `Step ${step}: show its nodes in the code`
          : `Step ${step} returned no nodes of the code`;
    return used ? `${action}. The answer relies on this step` : action;
  });

  function location(ref: NodeJSON): string {
    return ref.startLine >= 1 ? `${ref.fileName ?? ''}:${ref.startLine}` : 'no location';
  }
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="min-w-0" onmouseenter={() => onHover(true)} onmouseleave={() => onHover(false)}>
  <div class="flex min-w-0 items-center gap-1.5">
    <button
      type="button"
      class="flex h-4 min-w-4 shrink-0 items-center justify-center rounded px-0.5 text-label leading-none font-semibold tabular-nums {used
        ? 'bg-brand text-on-brand hover:bg-brand-strong'
        : 'bg-muted text-ink-soft enabled:hover:bg-line-strong enabled:hover:text-ink'}"
      title={activateTitle}
      disabled={nodes.length === 0}
      onclick={onActivate}
    >
      {step}
    </button>
    <button
      type="button"
      class="flex min-w-0 flex-1 items-center gap-1.5 rounded px-1 py-1 text-left text-ui hover:bg-canvas {toolResult.isError
        ? 'text-bad'
        : 'text-ink-soft'}"
      aria-expanded={expanded}
      title={toolName}
      onclick={() => (expanded = !expanded)}
    >
      <span class="shrink-0 font-mono">{toolLabel}</span>
      {#if label?.argument}
        <span class="max-w-[60%] min-w-0 shrink-0 truncate font-mono text-ink"
          >{label.argument}</span
        >
      {/if}
      <span class="min-w-0 truncate text-ink-muted" title={summary}>{summary}</span>
      <Icon
        name="chevron-right"
        size={12}
        class="ml-auto text-ink-faint transition-transform motion-reduce:transition-none {expanded
          ? 'rotate-90'
          : ''}"
      />
    </button>
  </div>

  {#if expanded}
    <div class="mt-0.5 mb-1 ml-2 border-l border-line pl-2">
      {#each shownNodes as ref (ref.id)}
        <button
          type="button"
          class="flex w-full min-w-0 items-baseline gap-2 rounded px-1 py-0.5 text-left hover:bg-canvas {ref.id ===
          selectedId
            ? 'bg-brand-soft'
            : ''}"
          title="{ref.type} {ref.code}. Click to show it in the code."
          onclick={() => onSelect(ref)}
        >
          <span class="min-w-0 flex-1 truncate font-mono text-label text-ink"
            >{ref.name || ref.code}</span
          >
          <span class="shrink-0 font-mono text-label text-ink-muted">{location(ref)}</span>
        </button>
      {/each}
      <div class="flex flex-wrap items-center gap-2 px-1 pt-0.5 text-label">
        {#if nodes.length > preview}
          <button
            type="button"
            class="text-ink-muted hover:text-ink"
            onclick={() => (showAll = !showAll)}
          >
            {showAll ? 'Show less' : `Show all ${nodes.length}`}
          </button>
        {/if}
        <button
          type="button"
          class="text-ink-muted hover:text-ink-soft"
          aria-expanded={showRaw}
          onclick={() => (showRaw = !showRaw)}
        >
          raw
          <Icon
            name="chevron-right"
            size={10}
            class="inline transition-transform motion-reduce:transition-none {showRaw
              ? 'rotate-90'
              : ''}"
          />
        </button>
      </div>
      {#if showRaw}
        <pre
          class="m-0 mt-1 max-h-72 overflow-auto rounded bg-canvas p-2 font-mono text-label leading-relaxed break-words whitespace-pre-wrap text-ink-soft">{raw}</pre>
      {/if}
    </div>
  {/if}
</div>
