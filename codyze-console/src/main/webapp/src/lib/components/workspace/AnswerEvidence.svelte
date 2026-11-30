<script lang="ts">
  import { slide } from 'svelte/transition';
  import { citationLabel, diagnosticLocation } from '$lib/agentEvidence';
  import { Button, Icon, IconButton } from '$lib/components/ide';
  import {
    DIAGNOSTICS_PREVIEW,
    type ConversationEvidence
  } from '$lib/stores/conversationEvidence.svelte';
  import { motion } from '$lib/utils/motion';

  /**
   * The end of an answer: how many places it cites, to step through them or see them in a graph,
   * and where its evidence reaches the limits of the analysis. What the analysis could not resolve
   * and what no tool returned are warnings; code outside of the analysis is a note.
   */
  interface Props {
    conversation: ConversationEvidence;
    /** The index of the block of the answer in the timeline */
    block: number;
    hasGraph: boolean;
    /** Whether the limits of the evidence are listed */
    limitsOpen: boolean;
    onToggleLimits: () => void;
    onStepThrough: () => void;
    onGraph: () => void;
    /** Shows a node of the evidence in the code */
    onReveal: (nodeId: string) => void;
    /** Copies the answer; without it, there is no button to copy */
    onCopy?: () => void;
    /** The answer was just copied */
    copied?: boolean;
  }

  let {
    conversation,
    block,
    hasGraph,
    limitsOpen,
    onToggleLimits,
    onStepThrough,
    onGraph,
    onReveal,
    onCopy,
    copied = false
  }: Props = $props();

  const places = $derived(conversation.citedPlaces(block));
  const issues = $derived(conversation.blockDiagnostics[block] ?? []);
  const notes = $derived(issues.filter((i) => i.severity === 'INFO').length);
  const claimedIds = $derived(conversation.blockEvidence[block]?.claimed ?? []);
  const warnings = $derived(issues.length - notes + claimedIds.length);

  // The warnings first, then the calls to external code
  const diagnostics = $derived(
    issues.toSorted((x, y) => Number(x.severity === 'INFO') - Number(y.severity === 'INFO'))
  );
  const claimed = $derived(conversation.stepNodes(claimedIds));
  const expanded = $derived(!!conversation.diagnosticsExpanded[block]);
  const shown = $derived(expanded ? diagnostics : diagnostics.slice(0, DIAGNOSTICS_PREVIEW));

  function reveal(nodeId: string) {
    conversation.chosenBlock = block;
    onReveal(nodeId);
  }
</script>

<div class="mt-1 border-t border-line-soft pt-1.5 pb-0.5">
  <div class="flex items-start gap-1">
    <div class="flex min-w-0 flex-1 flex-wrap items-center gap-x-1 gap-y-1 text-ui">
      {#if places.length > 0}
        <span class="mr-1 text-ink-soft"
          ><span class="text-brand" aria-hidden="true">✦</span>
          {places.length}
          {places.length === 1 ? 'place' : 'places'} cited</span
        >
        <Button
          title="Go through the places the answer cites in the code, one after the other"
          onclick={onStepThrough}
        >
          Step through
        </Button>
        {#if hasGraph}
          <Button
            title="Show the paths and slices of all steps as one graph, with the dependences the answer relies on"
            onclick={onGraph}
          >
            Graph
          </Button>
        {/if}
      {:else}
        <span
          class="text-ink-muted"
          title="The answer cites no places in the code, so it is not backed by evidence from the analysis"
          >No places cited</span
        >
      {/if}
      {#if warnings + notes > 0}
        <button
          type="button"
          class="ml-auto flex items-center gap-1 rounded px-1.5 py-0.5 {warnings
            ? 'hover:bg-warn-soft'
            : 'hover:bg-sunken'}"
          aria-expanded={limitsOpen}
          title="Where the evidence reaches the limits of the analysis"
          onclick={onToggleLimits}
        >
          {#if warnings}
            <span class="text-warn"
              ><span aria-hidden="true">⚠</span>
              {warnings}
              {warnings === 1 ? 'warning' : 'warnings'}</span
            >
          {/if}
          {#if warnings && notes}<span class="text-ink-faint" aria-hidden="true">·</span>{/if}
          {#if notes}
            <span class="text-ink-muted"
              ><span aria-hidden="true">↗</span>
              {notes}
              {notes === 1 ? 'external call' : 'external calls'}</span
            >
          {/if}
          <Icon
            name="chevron-right"
            size={12}
            class="text-ink-muted transition-transform motion-reduce:transition-none {limitsOpen
              ? 'rotate-90'
              : ''}"
          />
        </button>
      {/if}
    </div>
    {#if onCopy}
      <IconButton
        label={copied ? 'Copied' : 'Copy the answer'}
        title={copied ? 'Copied' : 'Copy the answer as Markdown'}
        onclick={onCopy}
      >
        <Icon name={copied ? 'check' : 'copy'} size={13} />
      </IconButton>
    {/if}
  </div>
  {#if limitsOpen && (diagnostics.length > 0 || claimed.length > 0)}
    <ul
      class="space-y-0.5 pt-1 text-label leading-snug"
      transition:slide={{ duration: motion(150) }}
    >
      {#each shown as diagnostic (diagnostic.kind + diagnostic.location.id)}
        {@const subject = conversation.diagnosticSubject(diagnostic, block)}
        {@const info = diagnostic.severity === 'INFO'}
        <li>
          <button
            type="button"
            class="flex w-full min-w-0 items-start gap-1 rounded px-1 text-left disabled:hover:bg-transparent {info
              ? 'text-ink-soft hover:bg-canvas'
              : 'text-warn hover:bg-warn-soft'}"
            disabled={diagnostic.location.startLine < 1}
            title={diagnostic.location.code || diagnostic.location.name}
            onclick={() => reveal(diagnostic.location.id)}
          >
            <span class={info ? 'text-ink-muted' : ''} aria-hidden="true">{info ? '↗' : '⚠'}</span>
            <span class="min-w-0 flex-1"
              >{subject.text}
              {subject.plural ? 'rely' : 'relies'} on {diagnostic.reason}
              <span class="font-mono whitespace-nowrap opacity-80"
                >· {diagnosticLocation(diagnostic.location)}</span
              ></span
            >
          </button>
        </li>
      {/each}
      {#if diagnostics.length > DIAGNOSTICS_PREVIEW}
        <li>
          <button
            type="button"
            class="rounded px-1 text-ink-muted hover:bg-sunken hover:text-ink"
            onclick={() =>
              (conversation.diagnosticsExpanded = {
                ...conversation.diagnosticsExpanded,
                [block]: !expanded
              })}
          >
            {expanded ? 'Show less' : `+ ${diagnostics.length - DIAGNOSTICS_PREVIEW} more`}
          </button>
        </li>
      {/if}
      {#if claimed.length > 0}
        <!-- Cited nodes no tool returned are claims of the model, not results of the analysis -->
        <li class="flex flex-wrap items-center gap-1 px-1 text-warn">
          <span aria-hidden="true">⚠</span>
          <span
            >The answer cites {claimed.length === 1 ? 'a node' : `${claimed.length} nodes`} no tool returned:</span
          >
          {#each claimed as ref (ref.id)}
            <button
              type="button"
              class="rounded border border-dashed border-line-strong px-1 font-mono text-label text-ink-soft hover:border-ink-muted hover:bg-canvas"
              onclick={() => reveal(ref.id)}
            >
              {citationLabel(ref)}
            </button>
          {/each}
        </li>
      {/if}
    </ul>
  {/if}
</div>
