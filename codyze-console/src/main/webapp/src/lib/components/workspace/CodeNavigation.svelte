<script lang="ts">
  import type { NodeJSON } from '$lib/types';
  import { Icon, IconButton } from '$lib/components/ide';

  /**
   * The start of the header of the code: back and forward through the visited locations, like in
   * an editor, and where the open file is (component › folders › file › function), each part
   * clickable.
   */
  interface Props {
    back: { label: string } | undefined;
    forward: { label: string } | undefined;
    onBack: () => void;
    onForward: () => void;
    componentName: string | undefined;
    /** The folders and the file of the open file */
    path: string[];
    /** The function at the selection or at the top of the visible code */
    fn: NodeJSON | null;
    /** Shows the open file in the file tree */
    onReveal: () => void;
    onSelectFunction: (fn: NodeJSON) => void;
  }

  let {
    back,
    forward,
    onBack,
    onForward,
    componentName,
    path,
    fn,
    onReveal,
    onSelectFunction
  }: Props = $props();
</script>

<div class="flex shrink-0 items-center">
  <IconButton
    label="Go back"
    disabled={!back}
    onclick={onBack}
    title={back ? `Go back to ${back.label} (Alt+←)` : 'Go back (Alt+←)'}
  >
    <Icon name="arrow-left" />
  </IconButton>
  <IconButton
    label="Go forward"
    disabled={!forward}
    onclick={onForward}
    title={forward ? `Go forward to ${forward.label} (Alt+→)` : 'Go forward (Alt+→)'}
  >
    <Icon name="arrow-right" />
  </IconButton>
</div>

<nav
  class="flex min-w-0 items-center gap-0.5 overflow-hidden text-ui whitespace-nowrap text-ink-muted"
  aria-label="Breadcrumb"
>
  {#if componentName}
    <button
      type="button"
      class="shrink-0 rounded px-1 hover:bg-sunken hover:text-ink"
      onclick={onReveal}
      title="Component {componentName}: show the file in the file tree"
    >
      {componentName}
    </button>
  {/if}
  {#each path as segment, i (i)}
    {@const isFile = i === path.length - 1}
    <span class="shrink-0 text-ink-faint" aria-hidden="true">›</span>
    <button
      type="button"
      class="min-w-0 truncate rounded px-1 font-mono hover:bg-sunken hover:text-ink {isFile
        ? 'shrink-0 text-ink'
        : ''}"
      onclick={onReveal}
      title="Show {path.slice(0, i + 1).join('/')} in the file tree"
    >
      {segment}
    </button>
  {/each}
  {#if fn}
    {@const selected = fn}
    <span class="shrink-0 text-ink-faint" aria-hidden="true">›</span>
    <button
      type="button"
      class="min-w-0 truncate rounded px-1 font-mono text-ink hover:bg-sunken hover:text-ink"
      onclick={() => onSelectFunction(selected)}
      title="Go to the start of {selected.name} (line {selected.startLine})"
    >
      {selected.name}()
    </button>
  {/if}
</nav>
