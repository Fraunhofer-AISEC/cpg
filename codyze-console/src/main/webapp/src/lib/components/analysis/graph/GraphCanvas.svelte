<script lang="ts">
  import { token } from '$lib/theme/tokens';
  import {
    Background,
    Controls,
    MarkerType,
    MiniMap,
    SvelteFlow,
    type Edge,
    type Node
  } from '@xyflow/svelte';
  import '@xyflow/svelte/dist/style.css';
  import { MAX_HOPS } from '$lib/graph';
  import type { StatementDependenceJSON, StatementJSON, StatementGraphJSON } from '$lib/types';
  import type { GraphPanel } from '$lib/stores/graphPanel.svelte';
  import {
    cardHeight,
    cardWidth,
    edgeColor,
    edgeKey,
    layoutSlice,
    type SliceLayout
  } from './layout';
  import GraphCard, { type GraphCardData } from './GraphCard.svelte';
  import GraphEdgeLine, { type GraphEdgeData } from './GraphEdgeLine.svelte';
  import FitView from './FitView.svelte';

  /**
   * The graph of a slice: a card for each statement and an edge for each dependence, laid out in
   * layers by ELK and shown with Svelte Flow. The selected statement and its edges are emphasized,
   * the others step back. If the inspected node is a part of the selected statement, e.g. an
   * argument of a call, only its own edges are emphasized.
   */
  interface Props {
    panel: GraphPanel;
    /** The inspected node, which may be a part of a statement */
    inspectedId?: string | null;
    /** Called when a statement is clicked, after it was selected */
    onSelectNode?: (node: StatementJSON) => void;
  }

  let { panel, inspectedId = null, onSelectNode }: Props = $props();

  const nodeTypes = { card: GraphCard };
  const edgeTypes = { dependence: GraphEdgeLine };

  // The layout of the slice it was computed for. The graph keeps showing the previous slice until
  // the new one is laid out
  let layout = $state.raw<{ slice: StatementGraphJSON; laid: SliceLayout } | null>(null);

  $effect(() => {
    const slice = panel.shown;
    if (!slice) {
      layout = null;
      return;
    }
    layoutSlice(slice).then((laid) => {
      if (panel.shown === slice) layout = { slice, laid };
    });
  });

  // The variable whose edges are emphasized while its label is hovered
  let hoveredVariable = $state<string | null>(null);

  // Zoomed far out, the cards show only their line number
  let zoom = $state(1);
  // The size of the view, to show a large graph at a readable size, see FitView
  let viewWidth = $state(0);
  let viewHeight = $state(0);
  const far = $derived(zoom < 0.4);

  const selectedId = $derived(panel.selectedId);
  // The evidence of the agent stays visible as a whole: there, what is not connected to the
  // selection is not faded, only what the answer does not cite
  const fadeBySelection = $derived(!panel.evidence);

  // The data edges of the inspected node, if it is a part of the selected statement (e.g. an
  // argument of a call). Control dependences apply to the whole statement, not a single part.
  const focusEdges = $derived.by((): StatementDependenceJSON[] => {
    if (!layout || !inspectedId || !selectedId) return [];
    return layout.slice.edges.filter(
      (e) =>
        e.kind === 'DATA' &&
        ((e.to === selectedId && e.toPart?.id === inspectedId) ||
          (e.from === selectedId && e.fromPart?.id === inspectedId))
    );
  });
  const focused = $derived(new Set(focusEdges.map(edgeKey)));

  const nodes = $derived.by((): Node[] => {
    if (!layout) return [];
    const { slice, laid } = layout;
    const connected = new Set<string>();
    for (const e of focusEdges.length > 0 ? focusEdges : slice.edges) {
      if (e.from === selectedId) connected.add(e.to);
      if (e.to === selectedId) connected.add(e.from);
    }
    const rootFile = slice.nodes.find((n) => n.node.id === slice.root)?.node.fileName;
    // The statements whose overlays are shown as nodes of their own
    const withOverlay = new Set(slice.edges.filter((e) => e.kind === 'OVERLAY').map((e) => e.from));
    const path = panel.evidence?.path;
    return slice.nodes.flatMap((statement) => {
      const position = laid.positions.get(statement.node.id);
      if (!position) return [];
      const data: GraphCardData = {
        statement,
        selected: statement.node.id === selectedId,
        hovered: statement.node.id === panel.hoveredId,
        faded:
          fadeBySelection &&
          selectedId !== null &&
          statement.node.id !== selectedId &&
          !connected.has(statement.node.id),
        otherFile:
          statement.node.fileName && statement.node.fileName !== rootFile
            ? statement.node.fileName
            : null,
        overlaysShown: withOverlay.has(statement.node.id),
        offPath: !!path && !path.has(statement.node.id),
        onExpand: (id) => panel.expand(id)
      };
      return [
        {
          id: statement.node.id,
          type: 'card',
          position,
          width: cardWidth,
          height: cardHeight,
          draggable: false,
          selectable: false,
          data
        }
      ];
    });
  });

  const edges = $derived.by((): Edge[] => {
    if (!layout) return [];
    const { slice, laid } = layout;
    const path = panel.evidence?.path;
    return slice.edges.flatMap((e) => {
      const route = laid.edges.get(edgeKey(e));
      if (!route) return [];
      const overlay = e.kind === 'OVERLAY';
      // A dependence between two statements of the path the agent's answer leads along. It only
      // stands out among all the statements the steps found; alone, every edge is one
      const agent = panel.evidenceAll && !overlay && !!path && path.has(e.from) && path.has(e.to);
      // With the edges of the inspected node, only they belong to the selection
      const active =
        !overlay &&
        selectedId !== null &&
        (focused.size > 0 ? focused.has(edgeKey(e)) : e.from === selectedId || e.to === selectedId);
      const marked = e.kind === 'DATA' && hoveredVariable !== null && e.label === hoveredVariable;
      const data: GraphEdgeData = {
        points: route.points,
        label: route.label,
        text: e.label,
        kind: e.kind,
        active,
        faded:
          (fadeBySelection && selectedId !== null && !active) ||
          (panel.evidenceAll && !!path && !agent && !overlay),
        marked,
        agent,
        onHoverVariable: (name) => (hoveredVariable = name)
      };
      return [
        {
          id: edgeKey(e),
          source: e.from,
          target: e.to,
          type: 'dependence',
          selectable: false,
          focusable: false,
          // The tip has the color of the edge. The link of an overlay has no direction
          markerEnd: overlay
            ? undefined
            : {
                type: MarkerType.ArrowClosed,
                color: edgeColor(e.kind, active, marked, agent),
                width: 14,
                height: 14
              },
          data
        }
      ];
    });
  });

  function nodeColor(node: Node): string {
    const statement = (node.data as GraphCardData).statement;
    if (statement.node.id === selectedId) return token('brand');
    if (statement.kind === 'OVERLAY') return token('concept-line');
    return statement.kind === 'STUB' ? token('line') : token('line-strong');
  }
</script>

<div
  class="group/flow relative h-full min-h-0 w-full {far ? 'graph-far' : ''}"
  bind:clientWidth={viewWidth}
  bind:clientHeight={viewHeight}
>
  {#if layout}
    <SvelteFlow
      {nodes}
      {edges}
      {nodeTypes}
      {edgeTypes}
      minZoom={0.15}
      maxZoom={1.6}
      nodesDraggable={false}
      nodesConnectable={false}
      elementsSelectable={false}
      deleteKey={null}
      proOptions={{ hideAttribution: true }}
      onnodeclick={({ node }) => {
        panel.select(node.id);
        const statement = layout?.slice.nodes.find((n) => n.node.id === node.id);
        if (statement) onSelectNode?.(statement);
      }}
      onnodepointerenter={({ node }) => (panel.hoveredId = node.id)}
      onnodepointerleave={() => (panel.hoveredId = null)}
      onmove={(_, viewport) => (zoom = viewport.zoom)}
    >
      <Background gap={16} size={1} bgColor="var(--cz-canvas)" patternColor="var(--cz-line)" />
      <Controls showLock={false} position="bottom-left" />
      <!-- The minimap only shows while the mouse is over the graph, so that it does not cover the
      cards of a graph that fits into the view -->
      <MiniMap
        pannable
        zoomable
        {nodeColor}
        maskColor="color-mix(in srgb, var(--cz-sunken) 70%, transparent)"
        position="bottom-right"
        class="!h-24 !w-36 opacity-0 transition-opacity group-hover/flow:opacity-100"
      />
      <FitView
        trigger={layout}
        positions={layout.laid.positions}
        width={viewWidth}
        height={viewHeight}
      />
    </SvelteFlow>
  {/if}

  {#if panel.loading && !layout}
    <div class="absolute inset-0 flex items-center justify-center text-xs text-ink-muted">
      Loading the dependence graph…
    </div>
  {:else if panel.error}
    <div
      class="absolute inset-x-4 top-4 rounded border border-bad-line bg-bad-soft p-2 text-xs text-bad"
    >
      {panel.error}
    </div>
  {:else if layout && layout.slice.edges.length === 0}
    <div
      class="pointer-events-none absolute inset-x-0 bottom-12 text-center text-xs text-ink-muted"
    >
      No dependences in this function
    </div>
  {/if}

  {#if panel.slice && panel.hiddenStatements > 0 && panel.hops < MAX_HOPS}
    <!-- More of the slice, one hop further -->
    <button
      type="button"
      class="absolute top-3 right-3 z-10 rounded-full border border-brand-line bg-surface px-2 py-0.5 text-[11px] text-brand shadow-sm hover:bg-brand-soft"
      onclick={() => panel.setHops(panel.hops + 1)}
    >
      + {panel.hiddenStatements}
      {panel.hiddenStatements === 1 ? 'statement' : 'statements'}
      {panel.direction === 'BACKWARD' ? 'upstream' : 'downstream'}
    </button>
  {/if}
</div>
