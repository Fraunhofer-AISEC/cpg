<script lang="ts">
  interface Props {
    onclick: () => void;
    loading: boolean;
    loadedCount: number;
    totalCount: number;
    itemName: string;
  }

  let { onclick, loading, loadedCount, totalCount, itemName }: Props = $props();
</script>

<button
  {onclick}
  disabled={loading}
  class="inline-flex items-center rounded-md border border-line-strong bg-surface px-3 py-2 text-sm font-medium text-ink-soft shadow-sm hover:bg-canvas focus:ring-2 focus:ring-brand focus:ring-offset-2 focus:outline-none disabled:cursor-not-allowed disabled:opacity-50"
>
  {#if loading}
    <div class="mr-2 h-4 w-4 animate-spin rounded-full border-b-2 border-ink-soft"></div>
    Loading...
  {:else}
    Load more {itemName} ({loadedCount} of {totalCount} loaded)
  {/if}
</button>
