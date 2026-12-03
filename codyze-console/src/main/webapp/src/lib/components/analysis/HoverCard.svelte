<script lang="ts">
  import type { NodeDetailsJSON } from '$lib/types';

  /**
   * A small card with the key facts about the node under the mouse. Clicking the node still opens
   * it in the inspector.
   */
  interface Props {
    details: NodeDetailsJSON;
  }

  let { details }: Props = $props();

  const node = $derived(details.node);
  const showCode = $derived(!!node.code && node.code !== node.name);
</script>

<div
  class="w-72 rounded-md border border-line bg-surface px-2.5 py-2 text-ui text-ink-soft shadow-lg"
>
  <div class="flex min-w-0 items-center gap-1.5">
    <span
      class="shrink-0 rounded bg-sunken px-1 py-px font-mono text-label font-semibold text-ink-soft"
      >{node.type}</span
    >
    <span class="truncate font-mono font-semibold text-ink">{node.name || node.code}</span>
  </div>
  {#if showCode}
    <p class="mt-1 truncate font-mono text-label text-ink-muted">{node.code}</p>
  {/if}
  <dl class="mt-1.5 grid grid-cols-[auto_1fr] gap-x-2 gap-y-0.5 text-label">
    {#if details.node.typeName}
      <dt class="text-ink-muted">Type</dt>
      <dd class="truncate font-mono">{details.node.typeName}</dd>
    {/if}
    <dt class="text-ink-muted">Dataflow</dt>
    <dd>
      <span title="Direct dataflow predecessors">← {details.dataflowFrom.length} in</span>
      <span class="text-ink-faint">·</span>
      <span title="Direct dataflow successors">→ {details.dataflowTo.length} out</span>
    </dd>
  </dl>
  {#if details.overlays.length > 0 || details.warnings.length > 0}
    <div class="mt-1.5 flex flex-wrap gap-x-2 text-label">
      {#if details.overlays.length > 0}
        <span class="text-concept">◆ {details.overlays.length} concepts</span>
      {/if}
      {#if details.warnings.length > 0}
        <span class="text-warn" title={details.warnings.join('\n')}>⚠ Note</span>
      {/if}
    </div>
  {/if}
</div>
