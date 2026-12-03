<script lang="ts">
  import type { Snippet } from 'svelte';

  /**
   * A short label in a row of text, e.g. the code a question refers to. With [onremove] it gets a
   * button to remove it.
   */
  interface Props {
    title?: string;
    removeLabel?: string;
    onremove?: () => void;
    children: Snippet;
  }

  let { title, removeLabel = 'Remove', onremove, children }: Props = $props();
</script>

<span
  class="inline-flex h-5 max-w-full min-w-0 items-center gap-1 rounded-full bg-sunken pl-2 text-label text-ink-soft ring-1 ring-line {onremove
    ? 'pr-0.5'
    : 'pr-2'}"
  {title}
>
  {@render children()}
  {#if onremove}
    <button
      type="button"
      class="flex h-4 w-4 shrink-0 items-center justify-center rounded-full text-ink-muted hover:bg-muted hover:text-ink"
      aria-label={removeLabel}
      title={removeLabel}
      onclick={onremove}
    >
      <svg
        class="h-2.5 w-2.5"
        viewBox="0 0 16 16"
        fill="none"
        stroke="currentColor"
        stroke-width="2"
        stroke-linecap="round"
        aria-hidden="true"><path d="M4 4l8 8M12 4l-8 8" /></svg
      >
    </button>
  {/if}
</span>
