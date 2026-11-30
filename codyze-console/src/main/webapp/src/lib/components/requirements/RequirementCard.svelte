<script lang="ts">
  import type { RequirementJSON } from '$lib/types';

  interface Props {
    requirement: RequirementJSON;
  }

  let { requirement }: Props = $props();

  // Status styling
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

  function navigateToDetail() {
    window.location.href = `/requirements/${requirement.id}`;
  }
</script>

<button
  type="button"
  onclick={navigateToDetail}
  class="w-full rounded-lg border border-line text-left {config.bgColor} cursor-pointer p-4 transition-shadow hover:shadow-md"
>
  <div class="flex items-start justify-between">
    <div class="flex-1">
      <div class="flex items-center gap-2">
        <span
          class="flex h-6 w-6 items-center justify-center rounded-full text-sm font-medium {config.badgeColor}"
        >
          {config.icon}
        </span>
        <h3 class="font-medium {config.textColor}">{requirement.name}</h3>
        {#if requirement.queryTree}
          <span class="rounded-full bg-brand-soft px-2 py-1 text-xs text-brand">
            Has Query Tree
          </span>
        {/if}
      </div>
      <p class="mt-2 text-sm text-ink-soft">{requirement.description}</p>
    </div>
    <div class="ml-4 flex items-center space-x-2">
      <span class="inline-flex rounded-full px-2 py-1 text-xs font-semibold {config.badgeColor}">
        {requirement.status.replace('_', ' ')}
      </span>
      <svg class="h-4 w-4 text-ink-muted" fill="none" viewBox="0 0 24 24" stroke="currentColor">
        <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M9 5l7 7-7 7" />
      </svg>
    </div>
  </div>
</button>
