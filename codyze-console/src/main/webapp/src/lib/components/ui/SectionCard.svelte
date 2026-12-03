<script lang="ts">
  interface Props {
    title: string;
    subtitle?: string;
    children?: any;
  }

  let { title, subtitle, children }: Props = $props();
</script>

<div class="rounded-lg border bg-surface p-6">
  <div class="mb-4">
    <h3 class="text-lg font-semibold text-ink">
      {title}
    </h3>
    {#if subtitle}
      <p class="mt-1 text-sm text-ink-soft">
        {subtitle}
      </p>
    {/if}
  </div>

  <div>
    {@render children?.()}
  </div>
</div>
