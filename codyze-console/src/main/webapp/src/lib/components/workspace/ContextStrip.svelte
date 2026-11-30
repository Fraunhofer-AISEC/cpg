<script lang="ts" generics="Tab extends string">
  import type { Snippet } from 'svelte';

  /**
   * The folded column next to the code: its tabs written upwards, to open one of them. A tab that
   * is shown over the graph hides it again.
   */
  interface Props {
    tabs: { id: Tab; label: string }[];
    /** The tab shown over the graph, if any */
    shown: Tab | null;
    onOpen: (tab: Tab) => void;
    onHide: () => void;
    /** Shown below the label of a tab, e.g. a dot for news */
    badge?: Snippet<[Tab]>;
  }

  let { tabs, shown, onOpen, onHide, badge }: Props = $props();
</script>

<div class="flex w-9 shrink-0 flex-col items-center gap-3 border-l border-line bg-canvas pt-3">
  {#each tabs as tab (tab.id)}
    {@const isShown = shown === tab.id}
    <button
      type="button"
      class="flex flex-col items-center gap-1.5 focus-visible:outline-2 focus-visible:outline-brand {isShown
        ? 'text-ink'
        : 'text-ink-muted hover:text-ink'}"
      onclick={() => (isShown ? onHide() : onOpen(tab.id))}
      aria-label={isShown ? `Hide ${tab.label}` : `Show ${tab.label}`}
      aria-pressed={isShown}
    >
      <span
        class="text-label font-semibold tracking-wider uppercase"
        style="writing-mode: vertical-rl;">{tab.label}</span
      >
      {@render badge?.(tab.id)}
    </button>
  {/each}
</div>
