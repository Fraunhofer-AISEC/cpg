<script lang="ts">
  import type { RequirementJSON } from '$lib/types';

  interface Props {
    requirement: RequirementJSON;
  }

  let { requirement }: Props = $props();

  // Status styling configuration
  const statusConfig = {
    FULFILLED: {
      bgColor: 'bg-ok-soft',
      textColor: 'text-ok',
      badgeColor: 'bg-ok-soft text-ok',
      icon: '✓'
    },
    NOT_FULFILLED: {
      bgColor: 'bg-bad-soft',
      textColor: 'text-bad',
      badgeColor: 'bg-bad-soft text-bad-strong',
      icon: '✕'
    },
    REJECTED: {
      bgColor: 'bg-sunken',
      textColor: 'text-ink-muted',
      badgeColor: 'bg-sunken text-ink-muted',
      icon: '⚠'
    },
    UNDECIDED: {
      bgColor: 'bg-warn-soft',
      textColor: 'text-warn',
      badgeColor: 'bg-warn-soft text-warn',
      icon: '?'
    }
  };

  const config = $derived(
    statusConfig[requirement.status as keyof typeof statusConfig] || statusConfig.UNDECIDED
  );
</script>

<div class="rounded-lg border p-6 {config.bgColor} border-line">
  <div class="flex items-start justify-between">
    <div class="flex-1">
      <div class="mb-2 flex items-center space-x-3">
        <h1 class="text-2xl font-bold {config.textColor}">
          {requirement.name}
        </h1>
        <span
          class="inline-flex items-center rounded-full px-2.5 py-0.5 text-xs font-medium {config.badgeColor}"
        >
          {config.icon}
          {requirement.status}
        </span>
      </div>

      <p class="mb-2 text-sm text-ink-soft">
        <strong>ID:</strong>
        {requirement.id}
      </p>

      <p class="mb-4 text-sm text-ink-soft">
        <strong>Category:</strong>
        {requirement.categoryId}
      </p>

      {#if requirement.description}
        <div class="prose prose-sm max-w-none">
          <p class={config.textColor}>
            {requirement.description}
          </p>
        </div>
      {/if}
    </div>
  </div>
</div>
