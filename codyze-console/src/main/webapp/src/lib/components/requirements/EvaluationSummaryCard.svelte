<script lang="ts">
  import type { RequirementJSON } from '$lib/types';
  import ConfidencePill from '$lib/components/ui/ConfidencePill.svelte';

  interface Props {
    requirement: RequirementJSON;
  }

  let { requirement }: Props = $props();

  // Status styling configuration
  const statusConfig = {
    FULFILLED: {
      textColor: 'text-ok',
      icon: '✓'
    },
    NOT_FULFILLED: {
      textColor: 'text-bad',
      icon: '✕'
    },
    REJECTED: {
      textColor: 'text-ink-muted',
      icon: '⚠'
    },
    UNDECIDED: {
      textColor: 'text-warn',
      icon: '?'
    }
  };

  const config = $derived(
    statusConfig[requirement.status as keyof typeof statusConfig] || statusConfig.UNDECIDED
  );
</script>

<div class="rounded-lg border border-line bg-surface p-6">
  <h3 class="mb-4 text-lg font-semibold text-ink">Evaluation Summary</h3>

  <dl class="space-y-3">
    <div class="flex justify-between">
      <dt class="text-sm font-medium text-ink-muted">Status:</dt>
      <dd class="text-sm {config.textColor} font-medium">
        {config.icon}
        {requirement.status}
      </dd>
    </div>

    {#if requirement.queryTree}
      <div class="flex justify-between">
        <dt class="text-sm font-medium text-ink-muted">Evaluation Result:</dt>
        <dd class="font-mono text-sm">
          {#if requirement.queryTree.nodeValues}
            <span class="font-semibold text-concept">
              {requirement.queryTree.nodeValues.length} node(s)
            </span>
          {:else}
            <span
              class="{requirement.queryTree.value === 'true'
                ? 'text-ok'
                : 'text-bad'} font-semibold"
            >
              {requirement.queryTree.value}
            </span>
          {/if}
        </dd>
      </div>

      <div class="flex justify-between">
        <dt class="text-sm font-medium text-ink-muted">Confidence:</dt>
        <dd class="text-sm">
          {requirement.queryTree.confidence}
        </dd>
      </div>

      <div class="flex justify-between">
        <dt class="text-sm font-medium text-ink-muted">Tree Depth:</dt>
        <dd class="text-sm">
          {requirement.queryTree.childrenIds && requirement.queryTree.childrenIds.length > 0
            ? 'Has sub-evaluations'
            : 'Leaf evaluation'}
        </dd>
      </div>
    {/if}
  </dl>
</div>
