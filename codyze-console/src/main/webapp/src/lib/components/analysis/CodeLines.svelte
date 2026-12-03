<script lang="ts">
  import { restoreText, splitHighlightedLines } from '$lib/highlight';

  /**
   * Renders highlighted code with line numbers, but only the lines in `[start, end)`. The element
   * itself has the full height of the file, so the scrollbar and absolutely positioned overlays
   * (which use the same rem-based geometry) behave as if every line was rendered.
   */
  interface Props {
    highlighted: string;
    /** The original text of lines that were highlighted with other characters, by index */
    plainLines?: Map<number, string>;
    /** 0-based index of the first line to render */
    start: number;
    /** 0-based index after the last line to render */
    end: number;
    /** 0-based line indices to highlight, e.g. the line that was navigated to */
    highlightedLines: number[];
    /** 0-based line indices of findings, tinted in the color of violations */
    findingLines?: number[];
    /** The widest line in characters, used for the horizontal extent */
    maxColumns: number;
    lineHeight: number;
    charWidth: number;
    offsetTop: number;
    offsetLeft: number;
    /** The font size of the code in rem */
    fontSize?: number;
    /** The space between the line numbers and the code in rem, e.g. for a lane of the gutter */
    gutterPadding?: number;
    /** The lines of the selection (1-based, inclusive): tinted, with emphasized line numbers */
    selection?: { first: number; last: number } | null;
    /** The lines of a slice of the dependence graph (1-based): tinted, with a bar at the gutter */
    sliceLines?: number[];
    /** The lines of the statement hovered in the dependence graph, tinted more strongly */
    sliceHover?: { first: number; last: number } | null;
    /** The lines of the citation hovered in an answer of the agent, tinted in its color */
    citedHover?: { first: number; last: number } | null;
    /**
     * The lines of a citation that was just followed, which light up in the color of the agent once.
     * A new key lights them up again
     */
    citedFlash?: { first: number; last: number; key: number } | null;
  }

  let {
    highlighted,
    plainLines,
    start,
    end,
    highlightedLines,
    findingLines = [],
    maxColumns,
    lineHeight,
    charWidth,
    offsetTop,
    offsetLeft,
    fontSize = 1,
    gutterPadding = 0.75,
    selection = null,
    sliceLines = [],
    sliceHover = null,
    citedHover = null,
    citedFlash = null
  }: Props = $props();

  const isSelected = (line: number) =>
    !!selection && line >= selection.first && line <= selection.last;

  const inSlice = $derived(new Set(sliceLines));

  // Contiguous runs of the lines of the slice
  const sliceRanges = $derived.by(() => {
    const ranges: { first: number; last: number }[] = [];
    for (const line of [...inSlice].sort((a, b) => a - b)) {
      const previous = ranges.at(-1);
      if (previous && previous.last === line - 1) previous.last = line;
      else ranges.push({ first: line, last: line });
    }
    return ranges;
  });

  const lines = $derived.by(() => {
    const result = splitHighlightedLines(highlighted);
    plainLines?.forEach((text, i) => {
      if (i < result.length) result[i] = restoreText(result[i], text);
    });
    return result;
  });
  const visibleLines = $derived(lines.slice(start, end));

  // Contiguous runs of lines, so that a node spanning many lines is a single element
  function rangesOf(lines: number[]): { first: number; last: number }[] {
    const sorted = [...new Set(lines)].sort((a, b) => a - b);
    const ranges: { first: number; last: number }[] = [];
    for (const line of sorted) {
      const previous = ranges.at(-1);
      if (previous && previous.last === line - 1) {
        previous.last = line;
      } else {
        ranges.push({ first: line, last: line });
      }
    }
    return ranges;
  }

  const highlightedRanges = $derived(rangesOf(highlightedLines));
  const findingRanges = $derived(rangesOf(findingLines));

  // CPG columns are 1-based and overlays are placed at `column * charWidth + offsetLeft`, so the
  // first character of a line has to start one character after offsetLeft
  const codeStart = $derived(offsetLeft + charWidth);
</script>

<div
  class="hljs relative min-w-full"
  style:font-size="{fontSize}rem"
  style:height="{2 * offsetTop + lines.length * lineHeight}rem"
  style:width="{codeStart + maxColumns * charWidth + 2}rem"
>
  {#each findingRanges as range (range.first)}
    <div
      class="pointer-events-none absolute right-0 left-0"
      style:top="{offsetTop + range.first * lineHeight}rem"
      style:height="{(range.last - range.first + 1) * lineHeight}rem"
      style:background-color="color-mix(in srgb, var(--cz-bad) 10%, transparent)"
    ></div>
  {/each}

  {#each highlightedRanges as range (range.first)}
    <div
      class="pointer-events-none absolute right-0 left-0"
      style:top="{offsetTop + range.first * lineHeight}rem"
      style:height="{(range.last - range.first + 1) * lineHeight}rem"
      style:background-color="color-mix(in srgb, var(--cz-brand) 12%, transparent)"
    ></div>
  {/each}

  {#each sliceRanges as range (range.first)}
    <div
      class="pointer-events-none absolute right-0 left-0"
      style:top="{offsetTop + (range.first - 1) * lineHeight}rem"
      style:height="{(range.last - range.first + 1) * lineHeight}rem"
      style:background-color="color-mix(in srgb, var(--cz-brand) 6%, transparent)"
    ></div>
  {/each}

  {#if sliceHover}
    <div
      class="pointer-events-none absolute right-0 left-0"
      style:top="{offsetTop + (sliceHover.first - 1) * lineHeight}rem"
      style:height="{(sliceHover.last - sliceHover.first + 1) * lineHeight}rem"
      style:background-color="color-mix(in srgb, var(--cz-brand) 14%, transparent)"
    ></div>
  {/if}

  {#if citedHover}
    <div
      class="pointer-events-none absolute right-0 left-0"
      style:top="{offsetTop + (citedHover.first - 1) * lineHeight}rem"
      style:height="{(citedHover.last - citedHover.first + 1) * lineHeight}rem"
      style:background-color="color-mix(in srgb, var(--cz-ink) 8%, transparent)"
    ></div>
  {/if}

  {#if citedFlash}
    {#key citedFlash.key}
      <div
        class="cited-flash pointer-events-none absolute right-0 left-0"
        style:top="{offsetTop + (citedFlash.first - 1) * lineHeight}rem"
        style:height="{(citedFlash.last - citedFlash.first + 1) * lineHeight}rem"
      ></div>
    {/key}
  {/if}

  {#if selection}
    <div
      class="pointer-events-none absolute right-0 left-0 bg-brand/5"
      style:top="{offsetTop + (selection.first - 1) * lineHeight}rem"
      style:height="{(selection.last - selection.first + 1) * lineHeight}rem"
    ></div>
  {/if}

  {#each visibleLines as line, i (start + i)}
    {@const selected = isSelected(start + i + 1)}
    <div
      class="absolute right-0 left-0 flex whitespace-pre"
      data-line={start + i + 1}
      style:top="{offsetTop + (start + i) * lineHeight}rem"
      style:height="{lineHeight}rem"
      style:line-height="{lineHeight}rem"
    >
      <!-- The line numbers of the selection are tinted like their lines (the brand color at 5% on the surface) -->
      <span
        class="sticky left-0 z-[25] shrink-0 text-right select-none {selected
          ? 'bg-brand/5 font-semibold text-brand'
          : inSlice.has(start + i + 1)
            ? 'bg-brand/[0.06] text-ink-muted'
            : 'bg-surface text-ink-muted'} {inSlice.has(start + i + 1)
          ? 'shadow-[inset_3px_0_0_var(--cz-brand-line)]'
          : ''}"
        style:width="{codeStart}rem"
        style:padding-right="{gutterPadding}rem"
      >
        {start + i + 1}
      </span>
      <!-- The HTML of the syntax highlighter, which escapes the code -->
      <!-- eslint-disable-next-line svelte/no-at-html-tags -->
      <span data-code>{@html line}</span>
    </div>
  {/each}
</div>

<style>
  /* A followed citation lights up once and fades, so that the eye finds it after the jump. It waits
  for the code to scroll there first */
  .cited-flash {
    background-color: transparent;
    animation: cited-flash 1000ms ease-out 350ms;
  }

  @keyframes cited-flash {
    from {
      background-color: color-mix(in srgb, var(--cz-ink) 18%, transparent);
    }
    to {
      background-color: transparent;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .cited-flash {
      animation: none;
    }
  }
</style>
