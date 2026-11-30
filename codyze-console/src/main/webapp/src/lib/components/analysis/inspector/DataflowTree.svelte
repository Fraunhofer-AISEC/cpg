<script lang="ts">
  import { Icon } from '$lib/components/ide';
  import type { NodeJSON, RelatedNodeJSON } from '$lib/types';
  import { getNodeDetails } from '$lib/nodeDetails';
  import NodeRefItem from './NodeRefItem.svelte';
  import DataflowTree from './DataflowTree.svelte';

  interface Props {
    refs: RelatedNodeJSON[];
    /** Backward ("where does it come from") or forward ("where does it go to") */
    direction: 'from' | 'to';
    onSelect: (ref: NodeJSON) => void;
    /**
     * Called before selecting a node, with the chain of nodes from the root of the tree to it, so
     * the hops can be followed as a path
     */
    onFollow?: (chain: NodeJSON[], direction: 'from' | 'to') => void;
    /** The nodes on the path to this level, starting with the root, e.g. to detect cycles */
    ancestors?: NodeJSON[];
  }

  let { refs, direction, onSelect, onFollow, ancestors = [] }: Props = $props();

  function select(ref: NodeJSON) {
    if (ancestors.length > 0) onFollow?.([...ancestors, ref], direction);
    onSelect(ref);
  }

  // The children of expanded items, by node ID
  let expanded = $state<Record<string, RelatedNodeJSON[] | 'loading'>>({});

  async function toggle(ref: NodeJSON) {
    if (expanded[ref.id]) {
      delete expanded[ref.id];
      return;
    }
    expanded[ref.id] = 'loading';
    const details = await getNodeDetails(ref.id).catch(() => null);
    expanded[ref.id] = (direction === 'from' ? details?.dataflowFrom : details?.dataflowTo) ?? [];
  }
</script>

{#if refs.length === 0}
  <p class="py-1 pl-6 text-label text-ink-muted italic">
    {direction === 'from' ? 'No incoming dataflow' : 'No outgoing dataflow'}
  </p>
{:else}
  <ul>
    {#each refs as { node: ref, label } (ref.id + (label ?? ''))}
      {@const isCycle = ancestors.some((a) => a.id === ref.id)}
      {@const children = expanded[ref.id]}
      <li>
        <NodeRefItem {ref} {label} onSelect={select}>
          {#snippet leading()}
            {#if isCycle}
              <span
                class="mt-1 w-5 shrink-0 text-center text-ui text-ink-muted"
                title="Already on this path (cycle)">↻</span
              >
            {:else}
              <button
                type="button"
                class="mt-1 flex h-5 w-5 shrink-0 items-center justify-center rounded text-ink-muted hover:bg-muted"
                onclick={() => toggle(ref)}
                aria-label={children ? 'Collapse' : 'Expand'}
              >
                <Icon
                  name="chevron-down"
                  size={12}
                  class="transition-transform {children ? '' : '-rotate-90'}"
                />
              </button>
            {/if}
          {/snippet}
        </NodeRefItem>
        {#if children === 'loading'}
          <p class="py-1 pl-8 text-label text-ink-muted">Loading…</p>
        {:else if children}
          <div class="ml-2.5 border-l border-line pl-1">
            <DataflowTree
              refs={children}
              {direction}
              {onSelect}
              {onFollow}
              ancestors={[...ancestors, ref]}
            />
          </div>
        {/if}
      </li>
    {/each}
  </ul>
{/if}
