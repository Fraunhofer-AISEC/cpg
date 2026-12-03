<script lang="ts">
  import type { ComponentJSON } from '$lib/types';

  interface Props {
    component: ComponentJSON;
  }

  let { component }: Props = $props();
</script>

<table class="min-w-full divide-y divide-line">
  <thead class="bg-canvas">
    <tr>
      <th class="px-6 py-3 text-left text-xs font-medium tracking-wider text-ink-muted uppercase">
        Name
      </th>
      <th class="px-6 py-3 text-left text-xs font-medium tracking-wider text-ink-muted uppercase">
        Actions
      </th>
    </tr>
  </thead>
  <tbody class="divide-y divide-line bg-surface">
    {#each component.translationUnits as unit (unit.path)}
      <tr>
        <td class="px-6 py-4 text-sm font-medium whitespace-nowrap text-ink">
          {unit.name}
        </td>
        <td class="px-6 py-4 text-sm whitespace-nowrap text-ink-muted">
          <a
            href={`/components/${component.name}/translation-unit/${unit.id}`}
            class="text-brand hover:underline"
          >
            View Details
          </a>
        </td>
      </tr>
    {/each}
  </tbody>
</table>
