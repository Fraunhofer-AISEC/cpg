<script lang="ts">
  import { requirementStateColors, token } from '$lib/theme/tokens';
  import { onMount } from 'svelte';
  import { Chart, registerables } from 'chart.js';

  interface Props {
    fulfilled: number;
    notFulfilled: number;
    rejected: number;
    undecided: number;
    notYetEvaluated: number;
  }

  let { fulfilled, notFulfilled, rejected, undecided, notYetEvaluated }: Props = $props();

  let canvas: HTMLCanvasElement;
  let chart: Chart | null = null;

  // Register Chart.js components
  Chart.register(...registerables);

  // Recreate chart when data changes to ensure colors are correct
  $effect(() => {
    const total = fulfilled + notFulfilled + rejected + undecided + notYetEvaluated;

    // Destroy existing chart
    if (chart) {
      chart.destroy();
      chart = null;
    }

    if (total === 0 || !canvas) return;

    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    chart = new Chart(ctx, {
      type: 'bar',
      data: {
        labels: ['Fulfilled', 'Not Fulfilled', 'Rejected', 'Undecided', 'Not Yet Evaluated'],
        datasets: [
          {
            label: 'Requirements',
            data: [fulfilled, notFulfilled, rejected, undecided, notYetEvaluated],
            backgroundColor: requirementStateColors(),
            borderColor: requirementStateColors(),
            borderWidth: 0,
            borderRadius: 6,
            borderSkipped: false
          }
        ]
      },
      options: {
        responsive: true,
        maintainAspectRatio: false,
        scales: {
          y: {
            beginAtZero: true,
            ticks: {
              stepSize: 1,
              font: {
                family: 'Inter, ui-sans-serif, system-ui, sans-serif',
                size: 12
              },
              color: token('ink-muted')
            },
            grid: {
              color: token('line-soft')
            }
          },
          x: {
            ticks: {
              font: {
                family: 'Inter, ui-sans-serif, system-ui, sans-serif',
                size: 12
              },
              color: token('ink-muted')
            },
            grid: {
              display: false
            }
          }
        },
        plugins: {
          legend: {
            display: false
          },
          tooltip: {
            backgroundColor: token('surface'),
            titleColor: token('ink'),
            bodyColor: token('ink-soft'),
            borderColor: token('line'),
            borderWidth: 1,
            cornerRadius: 8,
            titleFont: {
              family: 'Inter, ui-sans-serif, system-ui, sans-serif',
              size: 14,
              weight: 600
            },
            bodyFont: {
              family: 'Inter, ui-sans-serif, system-ui, sans-serif',
              size: 13
            },
            callbacks: {
              label: function (context: any) {
                const value = context.parsed.y;
                const percentage = ((value / total) * 100).toFixed(1);
                return `Count: ${value} (${percentage}%)`;
              }
            }
          }
        }
      }
    });
  });

  onMount(() => {
    return () => {
      if (chart) {
        chart.destroy();
      }
    };
  });
</script>

<div class="relative h-80 w-full">
  <canvas bind:this={canvas} class="h-full w-full"></canvas>
</div>
