<script lang="ts">
  import { tick, untrack } from 'svelte';
  import { useSvelteFlow } from '@xyflow/svelte';
  import { cardHeight, cardWidth } from './layout';

  /**
   * Fits the graph into the view whenever [trigger] changes, e.g. after a new layout. A graph that
   * would only fit at a size where its cards cannot be read is shown from its top at a readable
   * size instead, e.g. from the start of the evidence of the agent; the rest is reached by moving
   * the graph, or fitted with the controls.
   */
  interface Props {
    trigger: unknown;
    /** The positions of the cards, to know the size of the graph */
    positions?: Map<string, { x: number; y: number }>;
    /** The size of the view in px */
    width?: number;
    height?: number;
  }

  let { trigger, positions, width = 0, height = 0 }: Props = $props();

  const { fitView, setViewport } = useSvelteFlow();

  // The margin of the graph
  const margin = 24;
  // The minimap and the controls cover the bottom of the view
  const padding = { x: 0.12, top: 0.12, bottom: '120px' } as const;
  // The smallest zoom at which the code of the cards can still be read comfortably (above the 0.4
  // far-zoom cutoff where card text hides). Graphs that fit at or above this zoom are fitted to
  // the panel size; only genuinely large graphs are shown at this zoom from the top.
  const minReadableZoom = 0.55;

  $effect(() => {
    void trigger;
    untrack(() => tick().then(show));
  });

  function show() {
    const points = [...(positions?.values() ?? [])];
    if (points.length === 0 || !width || !height) {
      fitView({ padding, maxZoom: 1, duration: 200 });
      return;
    }
    const minX = Math.min(...points.map((p) => p.x));
    const maxX = Math.max(...points.map((p) => p.x)) + cardWidth;
    const minY = Math.min(...points.map((p) => p.y));
    const maxY = Math.max(...points.map((p) => p.y)) + cardHeight;
    const graphWidth = maxX - minX;
    const graphHeight = maxY - minY;
    const fit = Math.min((width - 2 * margin) / graphWidth, (height - 2 * margin) / graphHeight);
    if (fit >= minReadableZoom) {
      fitView({ padding, maxZoom: 1, duration: 200 });
      return;
    }
    // The graph is too large to fit readably as a whole: show it at a readable zoom from the top,
    // centered horizontally if its width fits or aligned to the top node otherwise.
    const zoom = 0.6;
    const top = points.reduce((a, b) => (b.y < a.y || (b.y === a.y && b.x < a.x) ? b : a));
    const x =
      graphWidth * zoom <= width - 2 * margin
        ? (width - graphWidth * zoom) / 2 - minX * zoom
        : Math.min(margin - minX * zoom, width / 2 - (top.x + cardWidth / 2) * zoom);
    setViewport({ x, y: margin - minY * zoom, zoom }, { duration: 200 });
  }
</script>
