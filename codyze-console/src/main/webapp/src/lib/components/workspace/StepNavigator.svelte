<script module lang="ts">
  /** A sequence of places to step through in the code, e.g. the places an answer cites. */
  export interface StepSequence {
    id: string;
    label: string;
    /** The steps of the agent are marked with its sign */
    agent?: boolean;
    steps: { label: string; title: string }[];
    /** The current step, or -1 if the current location is none of them */
    index: number;
    onSelect: (index: number) => void;
    onClose: () => void;
    closeTitle: string;
  }
</script>

<script lang="ts">
  import { Icon, IconButton } from '$lib/components/ide';

  /**
   * A small navigator over the code through the steps of a sequence, like the find widget of an
   * editor: the previous and next step, where one is, and the list of all steps on a click. With
   * more than one sequence, e.g. the answer and a dataflow path, the list switches between them.
   */
  interface Props {
    sequences: StepSequence[];
    active: string;
    onSwitch: (id: string) => void;
  }

  let { sequences, active, onSwitch }: Props = $props();

  const sequence = $derived(sequences.find((s) => s.id === active) ?? sequences[0]);
  const previous = $derived(sequence.index < 0 ? sequence.steps.length - 1 : sequence.index - 1);
  const next = $derived(sequence.index < 0 ? 0 : sequence.index + 1);
  const current = $derived(sequence.steps[sequence.index]);

  let open = $state(false);
  let root: HTMLElement | undefined = $state();

  function select(index: number) {
    sequence.onSelect(index);
    open = false;
  }
</script>

<svelte:window
  onpointerdown={(e) => {
    if (open && root && !root.contains(e.target as Node)) open = false;
  }}
/>

<div bind:this={root} class="relative text-ui">
  <div
    class="flex h-8 items-center gap-0.5 rounded-md border border-line bg-surface pr-1 pl-1 shadow-md"
    role="toolbar"
    aria-label="Steps of the {sequence.label.toLowerCase()}"
  >
    <button
      type="button"
      class="flex h-6 min-w-0 items-center gap-1.5 rounded px-1.5 hover:bg-sunken"
      aria-expanded={open}
      aria-haspopup="listbox"
      title="All steps"
      onclick={() => (open = !open)}
    >
      <span class="text-label font-semibold tracking-wider text-ink-muted uppercase"
        >{#if sequence.agent}<span class="text-brand" aria-hidden="true"
            >✦
          </span>{/if}{sequence.label}</span
      >
      <span class="text-ink tabular-nums"
        >{sequence.index < 0 ? '–' : sequence.index + 1} / {sequence.steps.length}</span
      >
      {#if current}
        <span class="max-w-48 truncate font-mono text-label text-ink-soft" title={current.title}
          >{current.label}</span
        >
      {/if}
      <Icon name="chevron-down" size={12} class="text-ink-muted" />
    </button>
    <IconButton
      label="Previous step"
      title="Previous step (Shift+F8)"
      disabled={previous < 0}
      onclick={() => sequence.onSelect(previous)}
    >
      <Icon name="chevron-left" />
    </IconButton>
    <IconButton
      label="Next step"
      title="Next step (F8)"
      disabled={next >= sequence.steps.length}
      onclick={() => sequence.onSelect(next)}
    >
      <Icon name="chevron-right" />
    </IconButton>
    <IconButton label={sequence.closeTitle} onclick={sequence.onClose}>
      <Icon name="close" size={12} />
    </IconButton>
  </div>

  {#if open}
    <div
      class="absolute top-full right-0 mt-1 w-80 overflow-hidden rounded-md border border-line bg-surface shadow-lg"
    >
      {#if sequences.length > 1}
        <div class="flex gap-0.5 border-b border-line-soft p-1" role="group" aria-label="Steps of">
          {#each sequences as option (option.id)}
            <button
              type="button"
              class="h-6 flex-1 rounded px-2 text-label {option.id === sequence.id
                ? 'bg-sunken font-semibold text-ink'
                : 'text-ink-muted hover:text-ink'}"
              aria-pressed={option.id === sequence.id}
              onclick={() => onSwitch(option.id)}
            >
              {#if option.agent}<span aria-hidden="true">✦ </span>{/if}{option.label}
            </button>
          {/each}
        </div>
      {/if}
      <ol class="max-h-72 overflow-y-auto py-1" role="listbox" aria-label="Steps">
        {#each sequence.steps as step, i (i)}
          <li role="option" aria-selected={i === sequence.index}>
            <button
              type="button"
              class="flex w-full min-w-0 items-center gap-2 px-2.5 py-1 text-left hover:bg-sunken {i ===
              sequence.index
                ? 'bg-brand-soft'
                : ''}"
              title={step.title}
              onclick={() => select(i)}
            >
              <span
                class="flex h-4 min-w-4 shrink-0 items-center justify-center rounded-sm px-0.5 text-[10px] font-semibold text-surface tabular-nums {sequence.agent
                  ? 'bg-brand'
                  : 'bg-ink-muted'}">{i + 1}</span
              >
              <span class="min-w-0 truncate font-mono text-label text-ink">{step.label}</span>
            </button>
          </li>
        {/each}
      </ol>
    </div>
  {/if}
</div>
