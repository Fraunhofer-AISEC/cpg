<script lang="ts">
  import type { Snippet } from 'svelte';

  /**
   * The tabs that switch the view of a panel. The panels belong to the caller: give each one
   * role="tabpanel", id="panel-<id>" and aria-labelledby="tab-<id>". The arrow keys, Home and End
   * move between the tabs.
   */
  interface Props {
    label: string;
    tabs: { id: string; label: string }[];
    value: string;
    onchange: (id: string) => void;
    /** Shown after the label of a tab, e.g. a dot for news */
    badge?: Snippet<[string]>;
    /** Controls at the right end of the bar */
    actions?: Snippet;
  }

  let { label, tabs, value, onchange, badge, actions }: Props = $props();

  function onkeydown(e: KeyboardEvent, index: number) {
    const last = tabs.length - 1;
    const target =
      e.key === 'ArrowRight'
        ? index === last
          ? 0
          : index + 1
        : e.key === 'ArrowLeft'
          ? index === 0
            ? last
            : index - 1
          : e.key === 'Home'
            ? 0
            : e.key === 'End'
              ? last
              : -1;
    if (target < 0) return;
    e.preventDefault();
    onchange(tabs[target].id);
    document.getElementById(`tab-${tabs[target].id}`)?.focus();
  }
</script>

<div class="flex h-9 shrink-0 items-stretch border-b border-line px-1">
  <div class="flex items-stretch" role="tablist" aria-label={label}>
    {#each tabs as tab, i (tab.id)}
      {@const active = value === tab.id}
      <button
        type="button"
        role="tab"
        id="tab-{tab.id}"
        aria-selected={active}
        aria-controls="panel-{tab.id}"
        tabindex={active ? 0 : -1}
        class="relative flex items-center gap-1.5 px-3 text-label font-semibold tracking-wider uppercase focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand {active
          ? 'text-ink'
          : 'text-ink-muted hover:text-ink'}"
        onclick={() => onchange(tab.id)}
        onkeydown={(e) => onkeydown(e, i)}
      >
        {tab.label}
        {@render badge?.(tab.id)}
        {#if active}
          <span class="absolute right-2 -bottom-px left-2 h-0.5 bg-brand"></span>
        {/if}
      </button>
    {/each}
  </div>
  {#if actions}
    <div class="ml-auto flex items-center">{@render actions()}</div>
  {/if}
</div>
