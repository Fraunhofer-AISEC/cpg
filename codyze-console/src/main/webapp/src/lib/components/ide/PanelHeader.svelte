<script lang="ts">
  import type { Snippet } from 'svelte';

  /** The header of a panel of the workspace: its title, and controls at the right. */
  let { title, children }: { title: string; children?: Snippet } = $props();
</script>

<div class="flex h-9 shrink-0 items-center gap-2 border-b border-line pr-2 pl-3">
  <h2 class="shrink-0 text-label font-semibold tracking-wider text-ink-muted uppercase">{title}</h2>
  {#if children}
    <div class="flex min-w-0 flex-1 items-center justify-end gap-2">{@render children()}</div>
  {/if}
</div>
