<script lang="ts">
  import { SvelteSet } from 'svelte/reactivity';
  import { slide } from 'svelte/transition';
  import { Button, Chip, Icon } from '$lib/components/ide';
  import { ConceptChecklist } from '$lib/components/analysis';
  import { AnswerEvidence } from '$lib/components/workspace';
  import { formatDuration, segmentsOf, stepsSummary } from '$lib/agentThread';
  import {
    answerAsText,
    citationName,
    resolveNodes,
    toolStepResult,
    type ToolStepResult
  } from '$lib/agentEvidence';
  import type { ConversationEvidence } from '$lib/stores/conversationEvidence.svelte';
  import { toolCallLabel, toolNodeIds, type ToolCallLabel } from '$lib/toolLabels';
  import { motion } from '$lib/utils/motion';
  import type { GraphSlice } from '$lib/graph';
  import type { ChatMessage, ConceptSuggestionItem, NodeJSON, ToolActivity } from '$lib/types';
  import MarkdownRenderer from './MarkdownRenderer.svelte';
  import QueryActionCard from './QueryActionCard.svelte';
  import { answerQuery, queryValidations } from '$lib/utils/cpgQuery';
  import ToolStep from './ToolStep.svelte';

  /**
   * The conversation with the agent: each question with the steps the agent took, folded into one
   * line once it is done, and its answer with the evidence it relies on. What the steps and answers
   * point to is shown by the workspace around it, through the callbacks.
   */
  interface Props {
    conversation: ConversationEvidence;
    messages: ChatMessage[];
    isLoading: boolean;
    streamingContent: string;
    /** The tool call the agent is running, until its result arrives */
    activity?: ToolActivity | null;
    /** Whether a question can be sent, i.e. a model is configured */
    canAsk: boolean;
    suggestions?: ConceptSuggestionItem[];
    /** The ID of the node shown in the inspector, marked among the nodes of a step */
    selectedId?: string;
    onAsk: (question: string) => void;
    /** Sends a question again, with the code it referred to */
    onAskAgain: (question: ChatMessage) => void;
    /** Shows a node the agent found in the code */
    onReveal: (nodeId: string | null | undefined) => void;
    onCite: (nodeId: string) => void;
    onCiteHover: (nodeId: string | null, chip: HTMLElement | null) => void;
    onApplySuggestions?: (accepted: ConceptSuggestionItem[]) => Promise<void> | void;
    /** Shows what a step of block [b] found: its graph, or else its first node */
    onStepActivate: (b: number, result: ToolStepResult, nodes: NodeJSON[]) => void;
    /** Marks a step of the active thread in the code, or none */
    onHighlightStep: (step: number | null) => void;
    /** Whether block [b] has evidence to show as a graph */
    hasGraph: (b: number) => boolean;
    onStepThrough: (b: number) => void;
    onShowGraph: (b: number) => void;
    /** Shows a graph slice returned by running a generated CPG query. */
    onShowQueryGraph?: (slice: GraphSlice, pathCount: number) => void;
  }

  let {
    conversation,
    messages,
    isLoading,
    streamingContent,
    activity = null,
    canAsk,
    suggestions = $bindable([]),
    selectedId,
    onAsk,
    onAskAgain,
    onReveal,
    onCite,
    onCiteHover,
    onApplySuggestions,
    onStepActivate,
    onHighlightStep,
    hasGraph,
    onStepThrough,
    onShowGraph,
    onShowQueryGraph
  }: Props = $props();

  const SUGGEST_LLM_CONCEPTS_TOOL = 'cpg_suggest_llm_concepts_and_operations';

  // The block whose answer was just copied, to say so on its button for a moment
  let copiedBlock = $state<number | null>(null);
  let copiedTimer: ReturnType<typeof setTimeout> | undefined;

  // The text of the answers of a block, without the errors
  function answerText(answers: { message: ChatMessage }[]): string {
    return answers
      .filter((e) => e.message.contentType === 'text')
      .map((e) => e.message.content)
      .join('\n\n');
  }

  async function copyAnswer(b: number, text: string) {
    await navigator.clipboard.writeText(answerAsText(text, conversation.citedRefs));
    copiedBlock = b;
    clearTimeout(copiedTimer);
    copiedTimer = setTimeout(() => (copiedBlock = null), 1500);
  }

  // Said to screen readers once the agent is done, since the answer streams in piece by piece.
  // Errors announce themselves
  const status = $derived.by(() => {
    if (isLoading) return '';
    const last = conversation.timeline.at(-1);
    return last?.question && last.entries.some((e) => e.message.contentType === 'text')
      ? 'The agent answered'
      : '';
  });

  // Questions to start with, as long as the chat is empty
  const starterQuestions = [
    'What does this project do, and where are its entry points?',
    'Which functions handle external input (network, files, arguments)?',
    'Where is cryptography used, and how?',
    'Which memory operations could be dangerous (memcpy, strcpy, …)?'
  ];

  let displayContent = $derived(streamingContent.trim().length > 0 ? streamingContent : '');

  // Whether the limits of the evidence of a block are listed below its answer
  let limitsOpen = $state<Record<number, boolean>>({});

  // Whether the steps of a block are listed. Without a choice of the user, they are one line: the
  // call the agent runs, or how many steps it took
  let stepsOpen = $state<Record<number, boolean>>({});

  // A new chat starts without the choices made for the blocks of the last one
  $effect(() => {
    if (messages.length > 0) return;
    stepsOpen = {};
    limitsOpen = {};
  });

  // The current time while the agent works, to show for how long
  let now = $state(Date.now());
  $effect(() => {
    if (!isLoading) return;
    now = Date.now();
    const timer = setInterval(() => (now = Date.now()), 1000);
    return () => clearInterval(timer);
  });

  // How long the agent worked on a block, e.g. "52 s" or "2 min 5 s"
  function duration(b: number): string {
    const block = conversation.timeline[b];
    const start = block?.question?.timestamp;
    if (!start) return '';
    const running = b === conversation.timeline.length - 1 && isLoading;
    const end = running ? now : (block.entries.at(-1)?.message.timestamp.getTime() ?? now);
    return formatDuration(end - new Date(start).getTime());
  }

  // The nodes among the arguments of the tool calls, to name them in the labels of the calls
  let argRefs = $state.raw<Map<string, NodeJSON>>(new Map());
  const argKey = $derived(
    [
      ...new Set([
        ...toolNodeIds(activity?.args),
        ...messages.flatMap((m) => toolNodeIds(m.toolResult?.args))
      ])
    ]
      .sort()
      .join(',')
  );

  $effect(() => {
    const key = argKey;
    if (!key) return;
    resolveNodes(key.split(',')).then((refs) => {
      if (key === argKey) argRefs = refs;
    });
  });

  // A tool call with its main argument, e.g. `cpg_list_calls_to net_send`
  function labelOf(toolName: string, args: Record<string, unknown> | undefined): ToolCallLabel {
    return toolCallLabel(toolName, args, (id) => {
      const ref = argRefs.get(id);
      return ref ? citationName(ref) : undefined;
    });
  }

  // What the agent does right now: the call it waits for, or else thinking about its next step.
  // The thread above already shows the calls it made
  const liveLabel = $derived.by((): ToolCallLabel | string =>
    activity ? labelOf(activity.toolName, activity.args) : 'Thinking'
  );

  // The concept suggestions are attached to the last tool result that suggested a concept
  const suggestionAnchorIndex = $derived(
    suggestions.length > 0
      ? messages.findLastIndex((m) => m.toolResult?.toolName === SUGGEST_LLM_CONCEPTS_TOOL)
      : -1
  );

  // The messages are only rendered while the agent panel is open
  let messagesContainer = $state<HTMLDivElement>();
  let shouldAutoScroll = $state(true);

  function isNearBottom(): boolean {
    if (!messagesContainer) return true;
    const threshold = 150;
    const position = messagesContainer.scrollTop + messagesContainer.clientHeight;
    return messagesContainer.scrollHeight - position < threshold;
  }

  function handleScroll() {
    shouldAutoScroll = isNearBottom();
  }

  // Back to the end of the conversation after scrolling up, following it again from there
  function jumpToLatest() {
    shouldAutoScroll = true;
    scrollToBottom();
  }

  function scrollToBottom() {
    if (messagesContainer) {
      messagesContainer.scrollTop = messagesContainer.scrollHeight;
    }
  }

  $effect(() => {
    void messages.length;
    void streamingContent;
    if (shouldAutoScroll) {
      requestAnimationFrame(() => scrollToBottom());
    }
  });

  const expandedReasoning = new SvelteSet<string>();

  function toggleReasoning(id: string) {
    if (expandedReasoning.has(id)) {
      expandedReasoning.delete(id);
    } else {
      expandedReasoning.add(id);
    }
  }
</script>

<!-- What the agent does: a tool call with its main argument, or else e.g. "Thinking" -->
{#snippet labelText(label: ToolCallLabel | string)}
  {#if typeof label === 'string'}{label}{:else}<span class="font-mono">{label.tool}</span
    >{#if label.argument}&nbsp;<span class="font-mono">{label.argument}</span
      >{/if}{#if label.detail}&nbsp;· {label.detail}{/if}{/if}
{/snippet}

<!-- The line of the steps of a block: how many the agent took. [toggle] lists them; without it,
the line is no button -->
{#snippet groupLine(
  line: { label: ToolCallLabel | string },
  open: boolean,
  toggle: (() => void) | null
)}
  {#snippet content()}
    <Icon
      name="chevron-right"
      size={12}
      class="transition-transform motion-reduce:transition-none {open ? 'rotate-90' : ''} {toggle
        ? ''
        : 'invisible'}"
    />
    <span class="min-w-0 flex-1 truncate">{@render labelText(line.label)}</span>
  {/snippet}
  {#if toggle}
    <button
      type="button"
      class="-mx-1 flex w-[calc(100%+0.5rem)] min-w-0 items-center gap-1.5 rounded px-1 py-1 text-left text-ui text-brand hover:bg-brand-soft hover:text-brand-strong"
      aria-expanded={open}
      onclick={toggle}
    >
      {@render content()}
    </button>
  {:else}
    <div class="-mx-1 flex min-w-0 items-center gap-1.5 px-1 py-1 text-ui text-ink-muted">
      {@render content()}
    </div>
  {/if}
{/snippet}

<!-- What the model wrote before a tool call, with code between backticks in a mono font -->
{#snippet narrationText(text: string)}
  {#each text.split('`') as part, i (i)}{#if i % 2 === 1}<span class="font-mono">{part}</span
      >{:else}{part}{/if}{/each}
{/snippet}

<!-- What the model reasoned before a step or its answer, an entry of the thread of its own. It is
folded, so that it does not read like what the model wrote in between; opened, it shows all -->
{#snippet reasoning(message: ChatMessage)}
  {#if message.reasoning}
    {@const expanded = expandedReasoning.has(message.id)}
    <button
      type="button"
      class="flex min-w-0 items-center gap-1 py-0.5 text-label text-ink-muted hover:text-ink-soft"
      aria-expanded={expanded}
      onclick={() => toggleReasoning(message.id)}
    >
      <Icon
        name="chevron-right"
        size={10}
        class="transition-transform motion-reduce:transition-none {expanded ? 'rotate-90' : ''}"
      />
      Thought
    </button>
    {#if expanded}
      <p
        class="mb-1 ml-[0.3125rem] border-l border-line pl-2 text-label leading-relaxed whitespace-pre-wrap text-ink-muted italic"
        transition:slide={{ duration: motion(150) }}
      >
        {message.reasoning.trim()}
      </p>
    {/if}
  {/if}
{/snippet}

<!-- An answer of the agent, with the nodes it cites as chips -->
{#snippet answer(content: string)}
  <div class="max-w-none min-w-0 py-1.5 text-ink">
    <MarkdownRenderer {content} citations={conversation.citedRefs} {onCite} {onCiteHover} />
  </div>
{/snippet}

<!-- The agent is still working on block [b]: what it does right now, if given, and for how long -->
{#snippet working(b: number, label?: ToolCallLabel | string)}
  <div
    class="flex min-w-0 items-center gap-1.5 py-1 text-ui text-ink-muted tabular-nums"
    aria-live={label ? 'polite' : undefined}
    title="The agent is still working"
  >
    <span class="flex w-2.5 shrink-0 justify-center" aria-hidden="true">
      <span class="h-1.5 w-1.5 rounded-full bg-brand"></span>
    </span>
    {#if label}
      <span class="min-w-0 flex-1 truncate">{@render labelText(label)}</span>
    {/if}
    <span class="shrink-0">{duration(b)}</span>
  </div>
{/snippet}

<div class="relative flex min-h-0 flex-1 flex-col">
  <div
    class="min-h-0 flex-1 overflow-y-auto bg-surface"
    style="transform: translateZ(0);"
    bind:this={messagesContainer}
    onscroll={handleScroll}
  >
    {#if messages.length === 0 && !isLoading}
      <div class="p-4">
        <p class="text-body text-ink-soft">
          Ask about the code, or click into it and use the questions in the inspector. The agent
          uses the code property graph to answer.
        </p>
        <div class="mt-3 space-y-1.5">
          {#each starterQuestions as question (question)}
            <button
              type="button"
              class="w-full rounded border border-line-strong px-2.5 py-1.5 text-left text-ui text-ink-soft hover:border-ink-faint hover:text-ink disabled:text-ink-faint"
              disabled={!canAsk}
              onclick={() => onAsk(question)}
            >
              {question}
            </button>
          {/each}
        </div>
      </div>
    {/if}

    {#each conversation.timeline as block, b (b)}
      {@const isLast = b === conversation.timeline.length - 1}
      {@const running = isLast && isLoading}
      {@const isActive = b === conversation.activeBlock}
      {@const evidence = conversation.blockEvidence[b]}
      {@const hasEvidence = evidence.steps.some((s) => s.ids.length) || evidence.claimed.length > 0}
      {@const segments = segmentsOf(block)}
      {@const stepCount = block.entries.filter((e) => e.step).length}
      {@const usedSteps = running ? new Set<number>() : conversation.usedSteps(b)}
      {@const open = running || (stepsOpen[b] ?? false)}
      {@const toggleSteps = stepCount > 0 ? () => (stepsOpen = { ...stepsOpen, [b]: !open }) : null}
      {@const answers = block.entries.filter(
        (e) =>
          e.message.contentType !== 'tool-result' &&
          e.message.contentType !== 'narration' &&
          e.message.content
      )}
      <!-- A question and its answer. The one whose evidence is shown in the code is selected,
    marked at its edge -->
      <section
        class="border-b border-line {isActive && hasEvidence
          ? 'shadow-[inset_2px_0_0_var(--cz-brand)]'
          : ''}"
      >
        {#if block.question}
          <!-- The question, with the code it refers to -->
          <header class="px-3 pt-3 pb-1">
            <p
              class="rounded bg-brand-soft px-2.5 py-1.5 text-body leading-snug font-medium whitespace-pre-wrap text-brand-strong"
            >
              {block.question.content}
            </p>
            {#if block.question.context}
              <div class="mt-1.5 flex">
                <Chip title="Sent as context: {block.question.context}">
                  <Icon name="code" size={12} class="text-ink-muted" />
                  <span class="min-w-0 truncate font-mono"
                    >{block.question.contextLabel ?? block.question.context}</span
                  >
                </Chip>
              </div>
            {/if}
          </header>
        {/if}
        <div class="px-3 py-1.5">
          <!-- The steps of the agent. While it works, they grow one line per tool call, with
        what the model wrote in between and the call it waits for at the end. Done, they
        fold into one line that tells how many steps it took and how many the answer relies
        on. What the model reasoned before a step stands folded before it -->
          {#if !running && stepCount > 0}
            {@render groupLine(
              { label: stepsSummary(stepCount, duration(b), usedSteps.size) },
              open,
              toggleSteps
            )}
          {/if}
          {#if open && (stepCount > 0 || running)}
            <!-- The thread of the steps, numbered as in the bar above the code -->
            <div
              class="mb-1 {running ? '' : 'ml-[0.3125rem] border-l border-line pl-2'}"
              transition:slide={{ duration: motion(200) }}
            >
              {#each segments as segment (segment.key)}
                {#if segment.kind === 'narration'}
                  <p class="py-1 text-ui leading-snug text-ink-muted">
                    {@render narrationText(segment.entry.message.content)}
                  </p>
                {:else}
                  {#each segment.entries as entry (entry.index)}
                    {@const message = entry.message}
                    {#if message.toolResult}
                      {@const nodes = conversation.stepNodes(
                        evidence.steps.find((s) => s.step === entry.step)?.ids ?? []
                      )}
                      {@const result = toolStepResult(message.toolResult)}
                      {@render reasoning(message)}
                      <ToolStep
                        toolResult={message.toolResult}
                        label={message.toolResult.args
                          ? labelOf(message.toolResult.toolName ?? '', message.toolResult.args)
                          : undefined}
                        paths={result.paths}
                        slice={result.slice}
                        step={entry.step ?? 0}
                        used={usedSteps.has(entry.step ?? 0)}
                        {nodes}
                        {selectedId}
                        onSelect={(ref) => onReveal(ref.id)}
                        onActivate={() => onStepActivate(b, result, nodes)}
                        onHover={(hovered) => {
                          // Only the steps of the thread in the code can stand out there
                          onHighlightStep(hovered && isActive ? (entry.step ?? null) : null);
                        }}
                      />
                    {/if}
                  {/each}
                {/if}
              {/each}
              {#if running && !displayContent}
                <!-- What the agent does right now: the call it waits for, or thinking -->
                {@render working(b, liveLabel)}
              {/if}
              {#each answers as entry (entry.index)}
                <!-- What the model reasoned before its answer ends the thread -->
                {@render reasoning(entry.message)}
              {/each}
            </div>
          {/if}

          {#if block.entries.some((e) => e.index === suggestionAnchorIndex)}
            <!-- The pending concept suggestions of the agent, to accept or reject. They stay in
          view when the steps are folded -->
            <div class="my-1 overflow-hidden rounded border border-line">
              <ConceptChecklist
                bind:items={suggestions}
                {onApplySuggestions}
                onHighlightNode={onReveal}
              />
            </div>
          {/if}

          {#each answers as entry (entry.index)}
            <!-- The answer (or an error). With steps, its reasoning ends their thread -->
            {#if stepCount === 0}
              {@render reasoning(entry.message)}
            {/if}
            {#if entry.message.contentType === 'error'}
              <p
                class="my-1.5 rounded border border-bad-line bg-bad-soft px-2.5 py-1.5 text-ui break-words text-ink-soft"
                role="alert"
              >
                <span class="font-semibold text-bad">Error</span>
                {entry.message.content}
              </p>
            {:else}
              {@const query = answerQuery(
                entry.message.content,
                queryValidations(block.entries.map((e) => e.message))
              )}
              {@render answer(entry.message.content)}
              {#if query}
                <QueryActionCard
                  queryCode={query.code}
                  validation={query.validation}
                  onRevealNode={(nodeId) => onReveal(nodeId)}
                  onShowGraph={onShowQueryGraph}
                />
              {/if}
            {/if}
          {/each}

          {#if running && displayContent}
            <!-- What the agent writes right now: the start of its answer, or what it is about
          to do, which stands between its groups once it calls a tool -->
            {@render answer(displayContent)}
            <!-- The agent is not done until its run ends, also after the text has stopped: it
          may still check the reply or continue. The time keeps counting until then -->
            {@render working(b)}
          {/if}

          {#if !running && answers.some((e) => e.message.contentType === 'text')}
            <AnswerEvidence
              {conversation}
              block={b}
              hasGraph={hasGraph(b)}
              limitsOpen={!!limitsOpen[b]}
              onToggleLimits={() => (limitsOpen = { ...limitsOpen, [b]: !limitsOpen[b] })}
              onStepThrough={() => onStepThrough(b)}
              onGraph={() => onShowGraph(b)}
              {onReveal}
              onCopy={() => copyAnswer(b, answerText(answers))}
              copied={copiedBlock === b}
            />
          {:else if !running && answers.length === 0}
            <p class="pb-0.5 text-ui text-ink-muted">
              No answer: the agent was stopped or ended without one.
            </p>
          {/if}

          {#if !running && block.question && isLast && !isLoading && (answers.length === 0 || answers.some((e) => e.message.contentType === 'error'))}
            <!-- A run that failed or was stopped without an answer can be asked once more -->
            {@const question = block.question}
            <div class="-ml-2 pb-1">
              <Button
                title="Send the question again"
                disabled={!canAsk}
                onclick={() => onAskAgain(question)}
              >
                Ask again
              </Button>
            </div>
          {/if}
        </div>
      </section>
    {/each}
  </div>
  {#if !shouldAutoScroll && conversation.timeline.length > 0}
    <!-- Scrolled up, the end of the conversation is one click away -->
    <Button
      variant="outline"
      class="absolute bottom-2 left-1/2 -translate-x-1/2 shadow-sm"
      onclick={jumpToLatest}
    >
      <Icon name="arrow-down" size={12} />
      Latest
    </Button>
  {/if}
  <p class="sr-only" aria-live="polite">{status}</p>
</div>
