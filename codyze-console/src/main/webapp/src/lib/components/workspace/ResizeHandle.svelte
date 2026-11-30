<script module lang="ts">
  /** The width remembered under [key], or [fallback] if there is none of at least [min]. */
  export function storedWidth(key: string, min: number, fallback: number): number {
    try {
      const stored = Number(localStorage.getItem(key));
      if (stored >= min) return stored;
    } catch {
      // Storage is not available, e.g. in a private window
    }
    return fallback;
  }
</script>

<script lang="ts">
  /**
   * The border of a panel at the right of the workspace, which resizes it: dragged with the mouse,
   * or with the arrow keys once it has the focus. The width is remembered under [storageKey].
   */
  interface Props {
    width: number;
    min: number;
    /** The largest width as a share of the window */
    maxShare?: number;
    /** The largest width at least, also on a narrow window */
    maxAtLeast?: number;
    storageKey: string;
    label: string;
  }

  let {
    width = $bindable(),
    min,
    maxShare = 0.6,
    maxAtLeast = min + 40,
    storageKey,
    label
  }: Props = $props();

  const max = () => Math.max(maxAtLeast, window.innerWidth * maxShare);
  const clamp = (value: number) => Math.round(Math.min(max(), Math.max(min, value)));

  function remember() {
    try {
      localStorage.setItem(storageKey, String(width));
    } catch {
      // Not remembering the width is fine
    }
  }

  // The panel is at the right of the handle, so moving the handle to the left widens it
  function startDrag(event: PointerEvent) {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = width;
    const move = (e: PointerEvent) => (width = clamp(startWidth + startX - e.clientX));
    const stop = () => {
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', stop);
      document.body.style.removeProperty('cursor');
      remember();
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', stop);
    document.body.style.cursor = 'col-resize';
  }

  function onkeydown(event: KeyboardEvent) {
    const step = event.shiftKey ? 80 : 20;
    const delta = event.key === 'ArrowLeft' ? step : event.key === 'ArrowRight' ? -step : 0;
    if (!delta) return;
    event.preventDefault();
    width = clamp(width + delta);
    remember();
  }
</script>

<!-- A focusable separator with a value is the window splitter of WAI-ARIA, an interactive widget -->
<!-- svelte-ignore a11y_no_noninteractive_tabindex, a11y_no_noninteractive_element_interactions -->
<div
  role="separator"
  aria-orientation="vertical"
  aria-label={label}
  aria-valuenow={width}
  aria-valuemin={min}
  tabindex="0"
  class="w-1 shrink-0 cursor-col-resize border-l border-line hover:bg-brand-line focus-visible:bg-brand-line focus-visible:outline-none"
  title="Drag to resize, or use the arrow keys"
  onpointerdown={startDrag}
  {onkeydown}
></div>
