<script lang="ts">
  import RequirementsPieChart from './RequirementsPieChart.svelte';
  import RequirementsBarChart from './RequirementsBarChart.svelte';

  interface Props {
    fulfilled: number;
    notFulfilled: number;
    rejected: number;
    undecided: number;
    notYetEvaluated: number;
  }

  let { fulfilled, notFulfilled, rejected, undecided, notYetEvaluated }: Props = $props();

  let chartType = $state<'pie' | 'bar'>('pie');

  const total = $derived(fulfilled + notFulfilled + rejected + undecided + notYetEvaluated);
</script>

<div class="space-y-4">
  <!-- Chart and stats container -->
  {#if total > 0}
    <div class="grid gap-6 lg:grid-cols-3">
      <!-- Chart container -->
      <div class="space-y-4 lg:col-span-2">
        <div class="rounded-lg border border-line bg-surface p-6">
          {#if chartType === 'pie'}
            <RequirementsPieChart
              {fulfilled}
              {notFulfilled}
              {rejected}
              {undecided}
              {notYetEvaluated}
            />
          {:else}
            <RequirementsBarChart
              {fulfilled}
              {notFulfilled}
              {rejected}
              {undecided}
              {notYetEvaluated}
            />
          {/if}
        </div>

        <!-- Chart type selector - moved below chart -->
        <div class="flex justify-center">
          <div class="inline-flex rounded-lg border border-line bg-canvas p-1">
            <button
              type="button"
              class="rounded-md px-3 py-1.5 text-sm font-medium transition-all duration-200 {chartType ===
              'pie'
                ? 'bg-surface text-ink shadow-sm'
                : 'text-ink-soft hover:text-ink'}"
              onclick={() => (chartType = 'pie')}
            >
              Pie Chart
            </button>
            <button
              type="button"
              class="rounded-md px-3 py-1.5 text-sm font-medium transition-all duration-200 {chartType ===
              'bar'
                ? 'bg-surface text-ink shadow-sm'
                : 'text-ink-soft hover:text-ink'}"
              onclick={() => (chartType = 'bar')}
            >
              Bar Chart
            </button>
          </div>
        </div>
      </div>

      <!-- Stats summary -->
      <div class="lg:col-span-1">
        <div class="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-2 lg:gap-4">
          <div class="rounded-lg border border-ok-line bg-ok-soft p-3 text-center lg:p-4">
            <div class="text-2xl font-bold text-ok lg:text-3xl">{fulfilled}</div>
            <div class="text-sm font-medium text-ok">Fulfilled</div>
            <div class="text-xs text-ok">{Math.round((fulfilled / total) * 100) || 0}%</div>
          </div>
          <div class="rounded-lg border border-bad-line bg-bad-soft p-3 text-center lg:p-4">
            <div class="text-2xl font-bold text-bad lg:text-3xl">{notFulfilled}</div>
            <div class="text-sm font-medium text-bad">Not Fulfilled</div>
            <div class="text-xs text-bad">{Math.round((notFulfilled / total) * 100) || 0}%</div>
          </div>
          <div class="rounded-lg border border-line-strong bg-sunken p-3 text-center lg:p-4">
            <div class="text-2xl font-bold text-ink-muted lg:text-3xl">{rejected}</div>
            <div class="text-sm font-medium text-ink-muted">Rejected</div>
            <div class="text-xs text-ink-muted">{Math.round((rejected / total) * 100) || 0}%</div>
          </div>
          <div class="rounded-lg border border-warn-line bg-warn-soft p-3 text-center lg:p-4">
            <div class="text-2xl font-bold text-warn lg:text-3xl">{undecided}</div>
            <div class="text-sm font-medium text-warn">Undecided</div>
            <div class="text-xs text-warn">{Math.round((undecided / total) * 100) || 0}%</div>
          </div>
          <div
            class="col-span-2 rounded-lg border border-line bg-canvas p-3 text-center lg:col-span-2 lg:p-4"
          >
            <div class="text-2xl font-bold text-ink-soft lg:text-3xl">{notYetEvaluated}</div>
            <div class="text-sm font-medium text-ink-soft">Not Yet Evaluated</div>
            <div class="text-xs text-ink-muted">
              {Math.round((notYetEvaluated / total) * 100) || 0}%
            </div>
          </div>
        </div>
      </div>
    </div>
  {:else}
    <div class="rounded-lg border border-line bg-canvas p-8 text-center">
      <div class="text-ink-muted">
        <svg
          class="mx-auto h-12 w-12 text-ink-muted"
          fill="none"
          viewBox="0 0 24 24"
          stroke="currentColor"
        >
          <path
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="2"
            d="M9 19v-6a2 2 0 00-2-2H5a2 2 0 00-2 2v6a2 2 0 002 2h2a2 2 0 002-2zm0 0V9a2 2 0 012-2h2a2 2 0 012 2v10m-6 0a2 2 0 002 2h2a2 2 0 002-2m0 0V5a2 2 0 012-2h2a2 2 0 012 2v14a2 2 0 01-2 2h-2a2 2 0 01-2-2z"
          />
        </svg>
        <h3 class="mt-2 text-sm font-medium text-ink">No requirements data</h3>
        <p class="mt-1 text-sm text-ink-muted">Run an analysis to see requirements distribution.</p>
      </div>
    </div>
  {/if}
</div>
