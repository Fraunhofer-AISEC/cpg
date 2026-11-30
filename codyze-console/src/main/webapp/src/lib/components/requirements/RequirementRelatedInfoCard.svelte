<script lang="ts">
  import type { RequirementJSON } from '$lib/types';
  import Button from '../ui/Button.svelte';
  import { getShortCallerInfo } from '$lib/utils/display';

  interface Props {
    requirement: RequirementJSON;
  }

  let { requirement }: Props = $props();

  function navigateToRequirements() {
    window.location.href = '/requirements';
  }
</script>

<div class="rounded-lg border border-line bg-surface p-6">
  <h3 class="mb-4 text-lg font-semibold text-ink">Related Information</h3>

  <div class="space-y-4">
    <div>
      <h4 class="mb-2 text-sm font-medium text-ink-soft">Category</h4>
      <p class="text-sm text-ink-soft">
        This requirement belongs to the <code class="rounded bg-sunken px-1 py-0.5 text-xs"
          >{requirement.categoryId}</code
        > category.
      </p>
    </div>

    {#if requirement.queryTree?.nodeId}
      <div>
        <h4 class="mb-2 text-sm font-medium text-ink-soft">Associated Node</h4>
        <p class="font-mono text-sm text-ink-soft">
          {requirement.queryTree.nodeId}
        </p>
      </div>
    {/if}

    {#if requirement.queryTree?.callerInfo}
      <div>
        <h4 class="mb-2 text-sm font-medium text-ink-soft">Query Source</h4>
        <div class="space-y-1 text-sm text-ink-soft">
          <p class="font-mono">
            <span class="font-medium">Method:</span>
            {getShortCallerInfo(
              requirement.queryTree.callerInfo.className,
              requirement.queryTree.callerInfo.methodName
            )}
          </p>
          <p class="font-mono">
            <span class="font-medium">Location:</span>
            {requirement.queryTree.callerInfo.fileName}:{requirement.queryTree.callerInfo
              .lineNumber}
          </p>
        </div>
      </div>
    {/if}

    <div>
      <h4 class="mb-2 text-sm font-medium text-ink-soft">Actions</h4>
      <Button variant="outline" size="sm" onclick={navigateToRequirements}>
        View All Requirements
      </Button>
    </div>
  </div>
</div>
