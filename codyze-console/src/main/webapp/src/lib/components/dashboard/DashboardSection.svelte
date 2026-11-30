<script lang="ts">
  import type { Snippet } from 'svelte';

  interface Props {
    title: string;
    actionText?: string;
    actionHref?: string;
    children: Snippet;
  }

  let { title, actionText, actionHref, children }: Props = $props();
</script>

<div class="mb-8 rounded-lg border border-line bg-surface p-6">
  <div class="flex items-center justify-between">
    <h2 class="text-lg font-medium text-ink">{title}</h2>
    {#if actionText && actionHref}
      <a href={actionHref} class="text-sm font-medium text-brand hover:text-brand-strong">
        {actionText}
      </a>
    {/if}
  </div>
  <div class="mt-4">
    {@render children()}
  </div>
</div>
