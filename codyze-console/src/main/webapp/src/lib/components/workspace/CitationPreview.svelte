<script lang="ts">
  import type { NodeJSON } from '$lib/types';

  /**
   * The preview of the citation under the mouse in an answer: where it is and its code, the cited
   * lines emphasized. It hangs below the chip of the citation.
   */
  interface Props {
    ref: NodeJSON;
    /** Where the chip of the citation is on the screen */
    chip: DOMRect;
    lines: { number: number; text: string; cited: boolean }[];
  }

  let { ref, chip, lines }: Props = $props();
</script>

<div
  class="pointer-events-none fixed z-[60] w-[22rem] overflow-hidden rounded-md border border-line bg-surface shadow-lg"
  style:left="{Math.max(8, Math.min(chip.left, window.innerWidth - 360))}px"
  style:top="{chip.bottom + 6}px"
>
  <div class="flex items-center gap-2 border-b border-line-soft px-2.5 py-1.5 text-label">
    <span class="font-mono text-ink-soft"
      >{ref.fileName ?? ref.name}{ref.startLine >= 1 ? `:${ref.startLine}` : ''}</span
    >
    <span class="text-ink-muted">{ref.type}</span>
    {#if ref.isInferred || !ref.translationUnitId}
      <span class="ml-auto text-ink-muted" title="Not part of the analysed code">↗ external</span>
    {/if}
  </div>
  {#if lines.length > 0}
    <pre
      class="m-0 overflow-hidden bg-canvas py-1 font-mono text-label leading-[1.15rem]">{#each lines as line (line.number)}<div
          class="flex px-2 {line.cited ? 'bg-muted text-ink' : 'text-ink-muted'}"><span
            class="mr-2 w-6 shrink-0 text-right text-ink-muted select-none">{line.number}</span
          ><span class="overflow-hidden text-ellipsis whitespace-pre">{line.text}</span
          ></div>{/each}</pre>
  {:else}
    <div class="truncate px-2.5 py-1.5 font-mono text-label text-ink-soft">
      {ref.code || ref.name}
    </div>
  {/if}
  <div class="px-2.5 py-1 text-label text-ink-muted">Click to show it in the code</div>
</div>
