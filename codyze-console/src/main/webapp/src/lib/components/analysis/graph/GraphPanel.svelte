<script lang="ts">
  import { Icon, IconButton } from '$lib/components/ide';
  import type { NodeJSON } from '$lib/types';
  import { dependencesOf, getSliceCounts, HOP_OPTIONS, locationOf } from '$lib/graph';
  import type { DependenceGraph, StatementJSON, SliceCountsJSON } from '$lib/types';
  import type { GraphPanel } from '$lib/stores/graphPanel.svelte';
  import { isTyping } from '$lib/utils/keyboard';
  import GraphCanvas from './GraphCanvas.svelte';

  /**
   * The panel next to the code with the program dependence graph of a statement: what affects it
   * (backward) or what it affects (forward). It shows the graph with a header to choose how far to
   * look, and the details of the selected statement under it.
   */
  interface Props {
    panel: GraphPanel;
    /** Why the PDG and CDG are not available, if they are not */
    noPdgReason?: string;
    /** The inspected node, whose edges are emphasized if it is a part of the selected statement */
    inspectedId?: string | null;
    /** Inspects the node of a statement, opening its file if it is in another one */
    onInspect: (node: NodeJSON) => void;
    /** Called when a statement is clicked in the graph, to show it in the code */
    onSelectNode?: (node: StatementJSON) => void;
  }

  let { panel, noPdgReason, inspectedId = null, onInspect, onSelectNode }: Props = $props();

  const slice = $derived(panel.slice);
  const root = $derived(panel.root);
  const selected = $derived(panel.selected);
  const backward = $derived(panel.direction === 'BACKWARD');

  // Paths (e.g. found by the agent) are shown instead of a slice, without its controls
  const paths = $derived(panel.paths);

  const title = $derived.by(() => {
    if (paths?.kind === 'evidence') return '✦ Evidence of the answer';
    if (paths) return paths.description.charAt(0).toUpperCase() + paths.description.slice(1);
    const where =
      root && root.node.startLine > 0 ? `line ${root.node.startLine}` : 'this statement';
    return backward ? `What affects ${where}?` : `What does ${where} affect?`;
  });
  const evidence = $derived(panel.evidence);
  // Whether all statements of the evidence show more than the path of the answer
  const evidenceNarrowed = $derived(
    !!evidence?.path && evidence.path.size < evidence.all.nodes.length
  );
  const subtitle = $derived(
    paths && evidence
      ? evidenceNarrowed
        ? `${evidence.path?.size} of ${evidence.all.nodes.length} statements`
        : `${evidence.all.nodes.length} statements`
      : paths
        ? `${paths.count} ${paths.count === 1 ? 'path' : 'paths'} · ${paths.kind}`
        : `${panel.graph} · ${backward ? 'backward' : 'forward'} · ${root?.node.code ?? ''}${
            panel.scope === 'intraprocedural' && slice?.function
              ? ` · in ${slice.function.name}`
              : ''
          }`
  );

  // The notes about a statement, framed in the color of what they are about, with its icon. Code
  // outside of the analysis is neutral: it is a fact, not a problem
  const tones = {
    warn: { icon: '!', cls: 'text-warn', frame: 'border-warn-line' },
    concept: { icon: '◆', cls: 'text-concept', frame: 'border-concept-line' },
    external: { icon: '↗', cls: 'text-ink-muted', frame: 'border-line-strong' },
    other: { icon: '↪', cls: 'text-ink-muted', frame: 'border-line' }
  };

  function notesOf(node: StatementJSON): { tone: keyof typeof tones; text: string }[] {
    const notes: { tone: keyof typeof tones; text: string }[] = [];
    if (node.kind === 'STUB') {
      notes.push(
        node.external
          ? {
              tone: 'external',
              text: 'The dependence leaves the analysed code here. Everything after this point is invisible to the analysis.'
            }
          : { tone: 'other', text: 'This statement is in another file. Opening it shows it there.' }
      );
      return notes;
    }
    if (node.warning) {
      notes.push({ tone: 'warn', text: 'The analysis could not handle some of this code.' });
    }
    if (node.external) {
      notes.push({
        tone: 'external',
        text: 'A call in this statement goes to code that is not part of the analysis.'
      });
    }
    if (node.kind === 'OVERLAY') {
      notes.push({
        tone: 'concept',
        text: `${node.node.overlayKind ?? 'Overlay'} ${node.node.name || node.node.type} is attached to line ${node.node.startLine}. Inspecting it shows what it belongs to.`
      });
    } else if (node.overlays.length > 0) {
      const names = node.overlays.map((o) => `${o.overlayKind ?? ''} ${o.name || o.type}`.trim());
      const list =
        names.length > 1 ? `${names.slice(0, -1).join(', ')} and ${names.at(-1)}` : names[0];
      notes.push({
        tone: 'concept',
        text: `${list} ${names.length > 1 ? 'are' : 'is'} attached to this statement.`
      });
    }
    return notes;
  }

  const notes = $derived(selected ? notesOf(selected) : []);
  const dependences = $derived(
    slice && selected ? dependencesOf(slice, selected.node.id) : { from: [], to: [] }
  );

  // Selects a statement of the dependences, like clicking its card
  function selectStatement(node: StatementJSON) {
    panel.select(node.node.id);
    onSelectNode?.(node);
  }
  const canOpen = $derived(!!selected && selected.node.startLine >= 1);

  // Escape closes the panel, unless something else (e.g. an input or a popup) used it
  function handleKeydown(event: KeyboardEvent) {
    if (event.key !== 'Escape' || event.defaultPrevented || isTyping(event)) return;
    event.preventDefault();
    panel.close();
  }

  const directions = [
    { direction: 'BACKWARD' as const, key: 'backward' as const, label: '← What affects it' },
    { direction: 'FORWARD' as const, key: 'forward' as const, label: 'What it affects →' }
  ];

  // How many statements the slices of the selected statement have, for its buttons
  let counts = $state.raw<SliceCountsJSON | null>(null);
  $effect(() => {
    const id =
      selected && selected.kind !== 'STUB' && selected.kind !== 'OVERLAY' ? selected.node.id : null;
    const { hops, scope } = panel;
    counts = null;
    if (!id || paths) return;
    let current = true;
    getSliceCounts(id, hops, scope)
      .then((c) => current && (counts = c))
      .catch(() => {});
    return () => {
      current = false;
    };
  });

  // The dependences a slice can follow, see [DependenceGraph]
  const graphOptions: { graph: DependenceGraph; title: string }[] = [
    { graph: 'PDG', title: 'Data and control dependences (program dependence graph)' },
    { graph: 'DFG', title: 'Only data dependences: where values come from or go to' },
    { graph: 'CDG', title: 'Only control dependences: which conditions decide whether code runs' }
  ];
</script>

<svelte:window onkeydown={handleKeydown} />

<aside class="flex h-full min-h-0 w-full flex-col bg-canvas" aria-label="Dependence graph">
  <!-- Header: the question with the buttons of the panel, below it how far to look. The controls
  wrap in a narrow panel, the buttons of the panel always stay visible -->
  <header class="shrink-0 border-b border-line bg-surface">
    <div class="flex h-9 items-center gap-2 pr-2 pl-2">
      {#if panel.history.length > 0}
        <IconButton label="Back to the previous slice" onclick={() => panel.back()}>
          <Icon name="arrow-left" />
        </IconButton>
      {/if}
      <div class="flex min-w-0 flex-1 items-baseline gap-2 pl-1">
        <span class="truncate text-ui font-semibold text-ink" {title}>{title}</span>
        <span class="shrink-[2] truncate font-mono text-label text-ink-muted" title={subtitle}
          >{subtitle}</span
        >
      </div>
      {#if evidence && evidenceNarrowed}
        <!-- The path the answer leads along, or everything the steps of the agent found -->
        <div class="flex shrink-0 rounded border border-line text-label" role="group">
          {#each [{ all: false, label: '✦ Evidence', title: 'Only the statements the answer cites and the path between them' }, { all: true, label: 'All', title: 'All statements the steps of the agent found, with the path of the answer drawn stronger' }] as option (option.label)}
            <button
              type="button"
              class="px-1.5 py-0.5 {panel.evidenceAll === option.all
                ? option.all
                  ? 'bg-sunken text-ink'
                  : 'bg-muted text-ink'
                : 'text-ink-muted hover:text-ink'}"
              aria-pressed={panel.evidenceAll === option.all}
              title={option.title}
              onclick={() => panel.setEvidenceAll(option.all)}
            >
              {option.label}
            </button>
          {/each}
        </div>
      {/if}
      {#if !paths}
        <IconButton
          label="Pin the graph"
          pressed={panel.pinned}
          onclick={() => (panel.pinned = !panel.pinned)}
          title={panel.pinned
            ? 'Pinned: the graph stays when another node is inspected'
            : 'Pin the graph, so that it stays when another node is inspected'}
        >
          <svg
            class="h-3.5 w-3.5"
            viewBox="0 0 24 24"
            fill={panel.pinned ? 'currentColor' : 'none'}
            stroke="currentColor"
            stroke-width="1.8"
            stroke-linecap="round"
            stroke-linejoin="round"
            aria-hidden="true"
          >
            <path d="M9 4h6l-1 6 4 3H6l4-3zM12 13v7" />
          </svg>
        </IconButton>
      {/if}
      <IconButton label="Close the graph" title="Close (Esc)" onclick={() => panel.close()}>
        <Icon name="close" size={12} />
      </IconButton>
    </div>
    {#if !paths}
      <div class="flex flex-wrap items-center gap-x-2 gap-y-1 px-3 pb-2">
        <div class="flex gap-0.5 rounded bg-sunken p-0.5" role="group" aria-label="Graph">
          {#each graphOptions as option (option.graph)}
            {@const unavailable = noPdgReason && option.graph !== 'DFG'}
            <button
              type="button"
              class="h-6 rounded px-1.5 text-label disabled:text-ink-faint {panel.graph ===
              option.graph
                ? 'bg-surface text-ink shadow-sm'
                : 'text-ink-muted hover:text-ink'}"
              aria-pressed={panel.graph === option.graph}
              disabled={!!unavailable}
              title={unavailable ? noPdgReason : option.title}
              onclick={() => panel.setGraph(option.graph)}
            >
              {option.graph}
            </button>
          {/each}
        </div>
        <label
          class="flex h-6 cursor-pointer items-center gap-1 text-label text-ink-soft select-none"
          title="Follow the dependences into other functions, or stay in the function of the statement"
        >
          <input
            type="checkbox"
            class="h-3 w-3 accent-brand"
            checked={panel.scope === 'interprocedural'}
            onchange={(e) =>
              panel.setScope(e.currentTarget.checked ? 'interprocedural' : 'intraprocedural')}
          />
          Across functions
        </label>
        <button
          type="button"
          class="h-6 rounded px-1.5 text-label {panel.showOverlays
            ? 'bg-muted text-ink'
            : 'text-ink-muted hover:bg-sunken hover:text-ink'}"
          aria-pressed={panel.showOverlays}
          title={panel.showOverlays
            ? 'Concepts and operations are shown as nodes of their own. Click to show them only as badges of their statements'
            : 'Concepts and operations are shown as badges of their statements. Click to show them as nodes of their own'}
          onclick={() => (panel.showOverlays = !panel.showOverlays)}
        >
          ◆ Concepts
        </button>
        <div class="flex items-center gap-1.5">
          <span class="text-label text-ink-muted">Hops</span>
          <div class="flex gap-0.5 rounded bg-sunken p-0.5" role="group" aria-label="Hops">
            {#each HOP_OPTIONS as hops (hops)}
              <button
                type="button"
                class="h-6 w-6 rounded text-ui {panel.hops === hops
                  ? 'bg-surface text-ink shadow-sm'
                  : 'text-ink-muted hover:text-ink'}"
                aria-pressed={panel.hops === hops}
                onclick={() => panel.setHops(hops)}
              >
                {hops}
              </button>
            {/each}
          </div>
        </div>
      </div>
    {/if}
  </header>

  <div class="relative min-h-0 flex-1">
    <GraphCanvas {panel} {inspectedId} {onSelectNode} />
  </div>

  <!-- The selected statement -->
  <footer
    class="max-h-[45%] shrink-0 space-y-2 overflow-y-auto border-t border-line bg-surface px-3 py-2.5"
  >
    <div class="flex flex-wrap items-center gap-x-3.5 gap-y-1 text-label text-ink-muted">
      {#if paths || panel.graph !== 'CDG'}
        <span class="flex items-center gap-1.5">
          <span class="h-0.5 w-5.5 bg-ink-soft"></span>data dependence
        </span>
      {/if}
      {#if paths ? slice?.edges.some((e) => e.kind === 'CONTROL') : panel.graph !== 'DFG'}
        <span class="flex items-center gap-1.5">
          <span class="w-5.5 border-t-2 border-dashed border-line-strong"></span>control dependence
        </span>
      {/if}
      <span class="flex items-center gap-1.5">
        <span class="h-2.5 w-3.5 rounded-sm border border-dashed border-line-strong"></span>
        leaves the function
      </span>
    </div>
    {#if selected}
      <div class="flex items-center gap-2">
        <span
          class="rounded bg-sunken px-1.5 py-px font-mono text-label font-semibold text-ink-soft"
          >{selected.node.type}</span
        >
        <span class="min-w-0 truncate font-mono text-ui text-ink-muted">{locationOf(selected)}</span
        >
      </div>
      <div class="font-mono text-ui break-words text-ink">{selected.node.code}</div>
      <!-- The dependences of the statement, by direction and by what they are on. Each statement
      can be selected -->
      {#if dependences.from.length > 0 || dependences.to.length > 0}
        <dl class="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-ui">
          {#each [{ title: 'From', groups: dependences.from }, { title: 'To', groups: dependences.to }] as row (row.title)}
            {#if row.groups.length > 0}
              <dt class="text-ink-muted">{row.title}</dt>
              <dd class="flex min-w-0 flex-wrap gap-x-3 gap-y-0.5">
                {#each row.groups as group (group.kind + (group.label ?? ''))}
                  <span class="whitespace-nowrap">
                    {#if group.kind === 'DATA'}
                      <span class="font-mono text-ink">{group.label ?? 'value'}</span>
                    {:else}
                      <span class="text-ink-muted italic"
                        >{group.label ? `if ${group.label}` : 'control'}</span
                      >
                    {/if}
                    {#each group.statements as s, i (s.node.node.id)}{#if i > 0},{/if}
                      <button
                        type="button"
                        class="text-brand hover:underline"
                        onclick={() => selectStatement(s.node)}>{s.place}</button
                      >{/each}
                  </span>
                {/each}
              </dd>
            {/if}
          {/each}
        </dl>
      {:else}
        <div class="text-ui text-ink-muted">No dependences in this slice</div>
      {/if}
      {#each notes as note (note.text)}
        <div
          class="flex gap-1.5 rounded-md border px-2 py-1 text-ui text-ink-soft {tones[note.tone]
            .frame}"
        >
          <span class="w-3 shrink-0 text-center {tones[note.tone].cls}"
            >{tones[note.tone].icon}</span
          >
          <span>{note.text}</span>
        </div>
      {/each}
      <div class="flex flex-wrap gap-1.5 pt-0.5">
        <!-- Clicking a card inspects it, a statement of another file is opened there -->
        {#if selected.kind === 'STUB' && canOpen}
          <button
            type="button"
            class="h-7 rounded border border-line-strong bg-surface px-2.5 text-ui text-ink-soft hover:bg-canvas"
            onclick={() => onInspect(selected.node)}
          >
            Open {selected.node.fileName ?? 'file'}
          </button>
        {/if}
        {#if selected.kind !== 'STUB' && !paths}
          <!-- A slice from the selected statement in either direction, with how many statements it
          has. The slice that is shown is not offered again -->
          {#each directions as option (option.direction)}
            {@const count = counts?.[option.key]}
            <button
              type="button"
              class="h-7 rounded border border-brand-line bg-brand-soft px-2.5 text-ui text-brand hover:bg-brand-line/60 disabled:border-line disabled:bg-surface disabled:text-ink-muted"
              disabled={count === 0 ||
                (selected.node.id === slice?.root && panel.direction === option.direction)}
              onclick={() => panel.reroot(selected.node.id, option.direction)}
            >
              {option.label}{count != null ? ` · ${count}` : ''}
            </button>
          {/each}
        {/if}
      </div>
    {:else}
      <div class="text-ui text-ink-muted">Select a statement to see its details.</div>
    {/if}
  </footer>
</aside>
