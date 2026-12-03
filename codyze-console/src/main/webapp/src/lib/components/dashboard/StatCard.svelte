<script lang="ts">
  interface Props {
    title: string;
    value: string | number;
    subtitle?: string;
    variant?: 'default' | 'success' | 'danger' | 'warning';
  }

  let { title, value, subtitle, variant = 'default' }: Props = $props();

  const variants = {
    default: 'bg-canvas border-line',
    success: 'bg-ok-soft border-line',
    danger: 'bg-bad-soft border-line',
    warning: 'bg-warn-soft border-line'
  };

  const valueColors = {
    default: 'text-ink',
    success: 'text-ok',
    danger: 'text-bad',
    warning: 'text-warn'
  };
</script>

<div class="rounded-md border p-4 {variants[variant]}">
  <h3 class="text-xs font-medium text-ink-muted uppercase">{title}</h3>
  <p class="mt-1 text-lg font-semibold {valueColors[variant]}">
    {value}
    {#if subtitle}
      <span class="ml-1 text-xs font-normal text-ink-muted">
        {subtitle}
      </span>
    {/if}
  </p>
</div>
