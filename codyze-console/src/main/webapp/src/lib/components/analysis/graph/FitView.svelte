<script lang="ts">
  import { tick } from 'svelte';
  import { useSvelteFlow } from '@xyflow/svelte';

  /** Fits the graph into the view whenever [trigger] changes, e.g. after a new layout. */
  let { trigger }: { trigger: unknown } = $props();

  const { fitView } = useSvelteFlow();

  $effect(() => {
    void trigger;
    // The minimap and the controls cover the bottom of the view
    const padding = { x: 0.12, top: 0.12, bottom: '120px' } as const;
    tick().then(() => fitView({ padding, maxZoom: 1, duration: 200 }));
  });
</script>
