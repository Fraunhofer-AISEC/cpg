<script lang="ts">
  import type { FlattenedNode } from '$lib/flatten';
  import type { NodeJSON } from '$lib/types';
  import { ScrollViewport } from '$lib/scroll-viewport.svelte';

  interface Props {
    nodes: FlattenedNode[];
    highlightedNode: NodeJSON | null;
    nodeClick: (node: NodeJSON) => void;
  }

  let { nodes, highlightedNode = $bindable(), nodeClick }: Props = $props();

  // Rows have a fixed height (h-7), so only the visible ones need to be rendered
  const ROW_HEIGHT = 28;

  let listElement = $state<HTMLDivElement>();
  const viewport = new ScrollViewport();
  $effect(() => {
    if (listElement) return viewport.track(listElement);
  });
  const visible = $derived(viewport.range(ROW_HEIGHT, nodes.length, 20));
  const visibleNodes = $derived(nodes.slice(visible.start, visible.end));
</script>

<div class="h-full overflow-y-auto text-xs" bind:this={listElement}>
  {#if nodes.length === 0}
    <p class="p-4 text-center text-ink-muted italic">No nodes</p>
  {:else}
    <ul class="relative" style:height="{nodes.length * ROW_HEIGHT}px">
      {#each visibleNodes as node, i (node.id)}
        <li class="absolute right-0 left-0" style:top="{(visible.start + i) * ROW_HEIGHT}px">
          <button
            class="flex h-7 w-full min-w-0 cursor-pointer items-center gap-1.5 rounded pr-3 text-left transition-colors
              {highlightedNode?.id === node.id ? 'bg-brand-soft' : 'hover:bg-sunken'}"
            style="padding-left: {node.depth * 10 + 8}px"
            onmouseenter={() => (highlightedNode = node)}
            onmouseleave={() => (highlightedNode = null)}
            onclick={() => nodeClick(node)}
            type="button"
          >
            <span
              class="shrink-0 rounded bg-sunken px-1 py-0.5 font-mono text-[10px] font-semibold text-ink-soft"
            >
              {node.type}
            </span>
            <span class="flex-1 truncate text-ink">{node.name || '—'}</span>
            <span class="shrink-0 font-mono text-[10px] text-ink-muted">L{node.startLine}</span>
          </button>
        </li>
      {/each}
    </ul>
  {/if}
</div>
