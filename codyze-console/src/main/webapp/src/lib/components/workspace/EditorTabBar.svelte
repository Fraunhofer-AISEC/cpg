<script lang="ts">
  import type { TranslationUnitJSON } from '$lib/types';
  import { Icon, IconButton } from '$lib/components/ide';

  /**
   * The tabs of the open files above the code. A tab closes with its button or a middle click.
   */
  interface Props {
    units: TranslationUnitJSON[];
    activeId: string | undefined;
    /** The name shown in a tab, with the folder if another tab has a file with the same name */
    label: (unit: TranslationUnitJSON) => { name: string; folder?: string };
    onSelect: (unit: TranslationUnitJSON) => void;
    onClose: (unitId: string) => void;
  }

  let { units, activeId, label, onSelect, onClose }: Props = $props();
</script>

<div
  class="flex h-9 shrink-0 items-stretch overflow-x-auto border-b border-line bg-canvas"
  role="tablist"
  aria-label="Open files"
>
  {#each units as unit (unit.id)}
    {@const active = unit.id === activeId}
    {@const text = label(unit)}
    <div
      class="group relative flex max-w-56 shrink-0 items-center border-r border-line {active
        ? 'bg-surface text-ink'
        : 'text-ink-muted hover:bg-sunken hover:text-ink'}"
      title={unit.path}
    >
      {#if active}
        <span class="absolute top-0 right-0 left-0 h-0.5 bg-brand"></span>
      {/if}
      <button
        type="button"
        role="tab"
        aria-selected={active}
        class="flex min-w-0 items-center gap-1.5 py-1 pr-1 pl-3 text-ui"
        onclick={() => !active && onSelect(unit)}
        onauxclick={(e) => {
          if (e.button === 1) {
            e.preventDefault();
            onClose(unit.id);
          }
        }}
      >
        <span class="truncate">{text.name}</span>
        {#if text.folder}
          <span class="shrink-0 font-sans text-label text-ink-muted">{text.folder}</span>
        {/if}
      </button>
      <IconButton
        label="Close {unit.name}"
        title="Close (middle-click on the tab)"
        class="mr-1 h-5! w-5! {active ? '' : 'opacity-0 group-hover:opacity-100 focus:opacity-100'}"
        onclick={() => onClose(unit.id)}
      >
        <Icon name="close" size={12} />
      </IconButton>
    </div>
  {/each}
</div>
