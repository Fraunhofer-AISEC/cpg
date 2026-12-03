<script lang="ts">
  import type { Snippet } from 'svelte';
  import type { HTMLButtonAttributes } from 'svelte/elements';

  /**
   * A button of the workspace. `ghost` is for actions in a row of text, `outline` for actions that
   * stand on their own, `primary` for the one main action of an area. `pressed` turns it into a
   * toggle.
   */
  interface Props extends HTMLButtonAttributes {
    variant?: 'ghost' | 'outline' | 'primary';
    size?: 'sm' | 'md';
    pressed?: boolean;
    children: Snippet;
  }

  let {
    variant = 'ghost',
    size = 'sm',
    pressed,
    type = 'button',
    class: extra = '',
    children,
    ...rest
  }: Props = $props();

  const variants = {
    ghost: 'text-brand hover:bg-brand-soft disabled:text-ink-faint disabled:hover:bg-transparent',
    outline:
      'border border-line-strong bg-surface text-ink-soft hover:border-ink-faint hover:text-ink disabled:text-ink-faint disabled:hover:border-line-strong',
    primary: 'bg-brand text-on-brand hover:bg-brand-strong disabled:bg-brand-line'
  };
</script>

<button
  {type}
  aria-pressed={pressed}
  class="inline-flex shrink-0 items-center gap-1 rounded whitespace-nowrap transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-brand {size ===
  'sm'
    ? 'h-6 px-2 text-ui'
    : 'h-7 px-2.5 text-ui'} {pressed
    ? 'border border-brand-line bg-brand-soft text-brand'
    : variants[variant]} {extra}"
  {...rest}
>
  {@render children()}
</button>
