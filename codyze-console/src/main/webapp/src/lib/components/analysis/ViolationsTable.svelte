<script lang="ts">
  import type { RequirementsCategoryJSON } from '$lib/types';

  interface Props {
    categories: RequirementsCategoryJSON[];
    maxRows?: number;
  }

  let { categories, maxRows = 5 }: Props = $props();

  // Get all not fulfilled requirements, limited by maxRows
  const notFulfilledRequirements = $derived(
    categories
      .flatMap((cat) =>
        cat.requirements
          .filter((r) => r.status === 'NOT_FULFILLED')
          .map((req) => ({ ...req, categoryName: cat.name }))
      )
      .slice(0, maxRows)
  );
</script>

<div class="overflow-hidden rounded-md border border-line">
  <table class="min-w-full divide-y divide-line">
    <thead class="bg-canvas">
      <tr>
        <th
          scope="col"
          class="px-6 py-3 text-left text-xs font-medium tracking-wider text-ink-muted uppercase"
        >
          Requirement
        </th>
        <th
          scope="col"
          class="px-6 py-3 text-left text-xs font-medium tracking-wider text-ink-muted uppercase"
        >
          Category
        </th>
        <th
          scope="col"
          class="px-6 py-3 text-left text-xs font-medium tracking-wider text-ink-muted uppercase"
        >
          Status
        </th>
      </tr>
    </thead>
    <tbody class="divide-y divide-line bg-surface">
      {#each notFulfilledRequirements as req}
        <tr>
          <td class="px-6 py-4 text-sm whitespace-nowrap text-ink">{req.name}</td>
          <td class="px-6 py-4 text-sm whitespace-nowrap text-ink-muted">{req.categoryName}</td>
          <td class="px-6 py-4 whitespace-nowrap">
            <span
              class="inline-flex rounded-full bg-bad-soft px-2 py-1 text-xs leading-5 font-semibold text-bad-strong"
            >
              {req.status}
            </span>
          </td>
        </tr>
      {/each}
      {#if notFulfilledRequirements.length === 0}
        <tr>
          <td colspan="3" class="px-6 py-4 text-center text-sm text-ink-muted">
            No violations found
          </td>
        </tr>
      {/if}
    </tbody>
  </table>
</div>
