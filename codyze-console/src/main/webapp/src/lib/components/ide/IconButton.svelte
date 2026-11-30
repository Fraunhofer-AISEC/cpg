<script lang="ts">
  import type { Snippet } from 'svelte';
  import type { HTMLButtonAttributes } from 'svelte/elements';

  /** A square button that only shows an icon. The label is read by screen readers and shown on hover. */
  interface Props extends HTMLButtonAttributes {
    label: string;
    pressed?: boolean;
    children: Snippet;
  }

  let { label, pressed, title, class: extra = '', children, ...rest }: Props = $props();
</script>

<button
  type="button"
  aria-label={label}
  aria-pressed={pressed}
  title={title ?? label}
  class="inline-flex h-6 w-6 shrink-0 items-center justify-center rounded text-ink-muted transition-colors hover:bg-sunken hover:text-ink focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-brand disabled:text-ink-faint disabled:hover:bg-transparent {pressed
    ? 'bg-sunken text-ink'
    : ''} {extra}"
  {...rest}
>
  {@render children()}
</button>
