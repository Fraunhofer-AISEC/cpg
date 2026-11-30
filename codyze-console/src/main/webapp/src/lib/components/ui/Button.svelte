<script lang="ts">
  import type { Snippet } from 'svelte';

  interface Props {
    variant?: 'primary' | 'secondary' | 'outline' | 'ghost';
    size?: 'sm' | 'md' | 'lg';
    disabled?: boolean;
    loading?: boolean;
    type?: 'button' | 'submit' | 'reset';
    href?: string;
    onclick?: (event: MouseEvent) => void;
    children: Snippet;
    [key: string]: any;
  }

  let {
    variant = 'primary',
    size = 'md',
    disabled = false,
    loading = false,
    type = 'button',
    href,
    onclick,
    children,
    ...restProps
  }: Props = $props();

  const baseClasses =
    'inline-flex items-center justify-center font-medium rounded-md focus:outline-none focus:ring-2 focus:ring-offset-2 transition-colors';

  const variantClasses = {
    primary: 'bg-brand text-white hover:bg-brand-strong focus:ring-brand disabled:bg-brand-line',
    secondary: 'bg-ink-soft text-white hover:bg-ink focus:ring-ink-muted disabled:bg-line-strong',
    outline:
      'border border-line-strong bg-surface text-ink-soft hover:bg-canvas focus:ring-brand disabled:bg-canvas disabled:text-ink-muted',
    ghost:
      'text-ink-muted hover:text-ink-soft hover:bg-sunken focus:ring-ink-muted disabled:text-ink-faint'
  };

  const sizeClasses = {
    sm: 'px-3 py-1.5 text-sm',
    md: 'px-4 py-2 text-sm',
    lg: 'px-6 py-3 text-base'
  };

  const combinedClasses = $derived(
    `${baseClasses} ${variantClasses[variant]} ${sizeClasses[size]}`
  );
  const isDisabled = $derived(disabled || loading);
</script>

{#if href && !isDisabled}
  <a {href} class={combinedClasses} {...restProps}>
    {#if loading}
      <svg class="mr-2 -ml-1 h-4 w-4 animate-spin" fill="none" viewBox="0 0 24 24">
        <circle class="opacity-25" cx="12" cy="12" r="10" stroke="currentColor" stroke-width="4"
        ></circle>
        <path
          class="opacity-75"
          fill="currentColor"
          d="M4 12a8 8 0 018-8V0C5.373 0 0 5.373 0 12h4zm2 5.291A7.962 7.962 0 014 12H0c0 3.042 1.135 5.824 3 7.938l3-2.647z"
        ></path>
      </svg>
    {/if}
    {@render children()}
  </a>
{:else}
  <button
    {type}
    disabled={isDisabled}
    class={`${combinedClasses} ${isDisabled ? 'cursor-not-allowed opacity-70' : ''}`}
    {onclick}
    {...restProps}
  >
    {#if loading}
      <svg class="mr-2 -ml-1 h-4 w-4 animate-spin" fill="none" viewBox="0 0 24 24">
        <circle class="opacity-25" cx="12" cy="12" r="10" stroke="currentColor" stroke-width="4"
        ></circle>
        <path
          class="opacity-75"
          fill="currentColor"
          d="M4 12a8 8 0 018-8V0C5.373 0 0 5.373 0 12h4zm2 5.291A7.962 7.962 0 014 12H0c0 3.042 1.135 5.824 3 7.938l3-2.647z"
        ></path>
      </svg>
    {/if}
    {@render children()}
  </button>
{/if}
