<script module lang="ts">
  /** The icons of the workspace, drawn on a 16 by 16 grid with round strokes. */
  const paths = {
    'chevron-left': 'M10 3.5 5.5 8l4.5 4.5',
    'chevron-right': 'M6 3.5 10.5 8 6 12.5',
    'chevron-down': 'M3.5 6 8 10.5 12.5 6',
    'chevrons-right': 'M3.5 4 7.5 8l-4 4M8.5 4l4 4-4 4',
    'arrow-left': 'M13 8H3m4-4.5L2.5 8 7 12.5',
    'arrow-right': 'M3 8h10M9 3.5 13.5 8 9 12.5',
    'arrow-up': 'M8 13V3M3.5 7.5 8 3l4.5 4.5',
    'arrow-down': 'M8 3v10M3.5 8.5 8 13l4.5-4.5',
    check: 'M3.5 8.5l3 3 6-7',
    copy: 'M5.5 5.5h7v7h-7zM10.5 5.5v-2h-7v7h2',
    plus: 'M8 3v10M3 8h10',
    stop: 'M5 5h6v6H5z',
    close: 'M4 4l8 8M12 4l-8 8',
    swap: 'M3 5.5h9.5m-2.5-3 3 3-3 3M13 10.5H3.5m2.5-3-3 3 3 3',
    code: 'M5.5 4.5 2 8l3.5 3.5M10.5 4.5 14 8l-3.5 3.5',
    settings:
      'M14.83 7.03 L14.83 8.97 L12.94 9.27 L12.39 10.60 L13.52 12.14 L12.14 13.52 L10.60 12.39 L9.27 12.94 L8.97 14.83 L7.03 14.83 L6.73 12.94 L5.40 12.39 L3.86 13.52 L2.48 12.14 L3.61 10.60 L3.06 9.27 L1.17 8.97 L1.17 7.03 L3.06 6.73 L3.61 5.40 L2.48 3.86 L3.86 2.48 L5.40 3.61 L6.73 3.06 L7.03 1.17 L8.97 1.17 L9.27 3.06 L10.60 3.61 L12.14 2.48 L13.52 3.86 L12.39 5.40 L12.94 6.73ZM10 8a2 2 0 1 1-4 0 2 2 0 0 1 4 0Z'
  } as const;

  export type IconName = keyof typeof paths;
</script>

<script lang="ts">
  let {
    name,
    size = 14,
    class: extra = ''
  }: { name: IconName; size?: number; class?: string } = $props();
</script>

<svg
  class="shrink-0 {extra}"
  width={size}
  height={size}
  viewBox="0 0 16 16"
  fill="none"
  stroke="currentColor"
  stroke-width="1.6"
  stroke-linecap="round"
  stroke-linejoin="round"
  aria-hidden="true"><path d={paths[name]} /></svg
>
