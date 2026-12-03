<script lang="ts">
  import type { RequirementsCategoryJSON } from '$lib/types';

  interface Props {
    requirementCategories: RequirementsCategoryJSON[];
  }

  let { requirementCategories }: Props = $props();

  // Keep track of expanded categories
  let expandedCategories = $state(new Set<string>());

  function toggleCategory(categoryId: string) {
    // Create a new Set to ensure reactivity
    const newSet = new Set(expandedCategories);

    if (newSet.has(categoryId)) {
      newSet.delete(categoryId);
    } else {
      newSet.add(categoryId);
    }

    expandedCategories = newSet;
  }

  // Status color mapping
  function getStatusColor(status: string): string {
    switch (status.toUpperCase()) {
      case 'FULFILLED':
        return 'bg-ok-soft text-ok';
      case 'NOT_FULFILLED':
        return 'bg-bad-soft text-bad-strong';
      case 'REJECTED':
        return 'bg-sunken text-ink-muted';
      case 'UNDECIDED':
      default:
        return 'bg-warn-soft text-warn';
    }
  }
</script>

<div class="mb-6">
  <h3 class="mb-2 text-lg font-semibold">Requirements</h3>

  {#if requirementCategories && requirementCategories.length > 0}
    <div class="space-y-4">
      {#each requirementCategories as category (category.id)}
        <div class="rounded-lg border border-line bg-surface shadow-sm">
          <!-- Category header -->
          <button
            type="button"
            class="flex w-full cursor-pointer items-center justify-between rounded-t-lg bg-canvas px-4 py-3 hover:bg-sunken"
            onclick={() => toggleCategory(category.id)}
          >
            <div>
              <h4 class="font-medium">{category.name}</h4>
              <p class="text-sm text-ink-soft">{category.description}</p>
            </div>
            <div class="ml-3 text-ink-muted">
              <span
                class="inline-flex items-center rounded bg-brand-soft px-2 py-1 text-xs font-medium text-brand-strong"
              >
                {category.requirements.length} requirements
              </span>
              <span class="ml-2">
                {expandedCategories.has(category.id) ? '▼' : '►'}
              </span>
            </div>
          </button>

          <!-- Requirements list (expandable) -->
          {#if expandedCategories.has(category.id)}
            <div class="divide-y divide-line px-4 py-3">
              {#each category.requirements as requirement (requirement.id)}
                <div class="py-3">
                  <div class="flex items-center justify-between">
                    <h5 class="font-medium">{requirement.name}</h5>
                    <span
                      class={`rounded px-2 py-1 text-xs font-medium ${getStatusColor(requirement.status)}`}
                    >
                      {requirement.status}
                    </span>
                  </div>
                  <p class="mt-1 text-sm text-ink-soft">{requirement.description}</p>
                </div>
              {/each}
            </div>
          {/if}
        </div>
      {/each}
    </div>
  {:else}
    <p class="text-ink-muted">No requirements defined for this project.</p>
  {/if}
</div>
