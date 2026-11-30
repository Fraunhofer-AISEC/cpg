<script lang="ts">
  import type { Snippet } from 'svelte';

  interface Props {
    title: string;
    collapsed?: boolean;
    side?: 'left' | 'right';
    width?: string;
    children: Snippet;
  }

  let {
    title,
    collapsed = $bindable(false),
    side = 'right',
    width = 'w-96',
    children
  }: Props = $props();

  const isLeft = $derived(side === 'left');
</script>

{#if collapsed}
  <button
    onclick={() => (collapsed = false)}
    class="group flex h-full w-8 shrink-0 flex-col items-center justify-start gap-2 bg-surface pt-4 text-ink-muted transition-all hover:bg-brand-soft hover:text-brand
      {isLeft ? 'rounded-l-xl border-r border-line' : 'rounded-r-xl border-l border-line'}"
    aria-label="Show {title} panel"
  >
    <svg
      class="h-3 w-3 transition-transform {isLeft
        ? 'group-hover:translate-x-0.5'
        : 'group-hover:-translate-x-0.5'}"
      fill="none"
      stroke="currentColor"
      viewBox="0 0 24 24"
      stroke-width="2.5"
    >
      <path
        stroke-linecap="round"
        stroke-linejoin="round"
        d={isLeft ? 'M9 5l7 7-7 7' : 'M15 19l-7-7 7-7'}
      />
    </svg>
    <span
      class="text-[10px] font-semibold tracking-widest uppercase group-hover:text-brand"
      style="writing-mode: vertical-rl;">{title}</span
    >
  </button>
{:else}
  <div
    class="flex h-full {width} shrink-0 flex-col overflow-hidden bg-surface
    {isLeft ? 'rounded-l-xl border-r border-line' : 'rounded-r-xl border-l border-line'}"
  >
    <button
      onclick={() => (collapsed = true)}
      class="group flex w-full shrink-0 items-center justify-between border-b border-line px-3 py-2 text-left transition-colors hover:bg-canvas"
      aria-label="Collapse {title} panel"
    >
      {#if isLeft}
        <div class="flex items-center gap-2">
          <div class="h-3.5 w-0.5 rounded-full bg-brand"></div>
          <span
            class="text-[11px] font-semibold tracking-widest text-ink-muted uppercase group-hover:text-ink-soft"
            >{title}</span
          >
        </div>
        <svg
          class="h-3.5 w-3.5 text-ink-faint transition-transform group-hover:-translate-x-0.5 group-hover:text-ink-muted"
          fill="none"
          stroke="currentColor"
          viewBox="0 0 24 24"
          stroke-width="2"
        >
          <path stroke-linecap="round" stroke-linejoin="round" d="M15 19l-7-7 7-7" />
        </svg>
      {:else}
        <svg
          class="h-3.5 w-3.5 text-ink-faint transition-transform group-hover:translate-x-0.5 group-hover:text-ink-muted"
          fill="none"
          stroke="currentColor"
          viewBox="0 0 24 24"
          stroke-width="2"
        >
          <path stroke-linecap="round" stroke-linejoin="round" d="M9 5l7 7-7 7" />
        </svg>
        <div class="flex items-center gap-2">
          <span
            class="text-[11px] font-semibold tracking-widest text-ink-muted uppercase group-hover:text-ink-soft"
            >{title}</span
          >
          <div class="h-3.5 w-0.5 rounded-full bg-brand"></div>
        </div>
      {/if}
    </button>
    <div class="flex-1 overflow-auto">
      {@render children()}
    </div>
  </div>
{/if}
