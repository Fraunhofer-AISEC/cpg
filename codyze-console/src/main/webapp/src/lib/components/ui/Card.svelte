<script lang="ts">
  import type { Snippet } from 'svelte';

  interface Props {
    title?: string;
    subtitle?: string;
    padding?: 'sm' | 'md' | 'lg';
    border?: boolean;
    shadow?: boolean;
    hover?: boolean;
    children: Snippet;
  }

  let {
    title,
    subtitle,
    padding = 'md',
    border = true,
    shadow = false,
    hover = false,
    children
  }: Props = $props();

  const paddingClasses = {
    sm: 'p-4',
    md: 'p-6',
    lg: 'p-8'
  };
</script>

<div
  class="
  rounded-lg bg-surface
  {border ? 'border border-line' : ''}
  {shadow ? 'shadow-sm' : ''}
  {hover ? 'transition-shadow hover:shadow-md' : ''}
  {paddingClasses[padding]}
"
>
  {#if title || subtitle}
    <div class="mb-4">
      {#if title}
        <h3 class="text-lg font-medium text-ink">{title}</h3>
      {/if}
      {#if subtitle}
        <p class="mt-1 text-sm text-ink-muted">{subtitle}</p>
      {/if}
    </div>
  {/if}

  {@render children()}
</div>
