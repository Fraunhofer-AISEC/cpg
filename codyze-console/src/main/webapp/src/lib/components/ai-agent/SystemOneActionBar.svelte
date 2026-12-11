<script lang="ts">
  import { onMount, untrack } from 'svelte';
  import { fly } from 'svelte/transition';
  import { applyOverlays, endpoints, getJson, postJson } from '$lib/api';
  import { Button, Icon, IconButton } from '$lib/components/ide';
  import { motion } from '$lib/utils/motion';
  import type {
    OntologyClassJSON,
    OverlaySuggestionJSON,
    RankedClassJSON,
    SystemOneClassesResponseJSON,
    SystemOneIntentResponseJSON,
    SystemOneStatusJSON,
    SystemOneSuggestResponseJSON
  } from '$lib/types';

  /**
   * The action bar of the System One decision model above the chat input:
   * 1. While the user types, System One decides quickly what the question wants and offers the
   *    actions (generate a query, tag concepts and operations).
   * 2. For a question about code by its meaning (or on "Tag concepts"), it ranks the ontology
   *    classes the question needs; the user confirms them or adds others.
   * 3. "Find in code" classifies the nodes into the confirmed classes; the user reviews the
   *    suggestions and applies them, then generates the query with the agent.
   */
  interface Props {
    query: string;
    disabled?: boolean;
    /** Whether the System 2 agent is currently running a turn. */
    agentRunning?: boolean;
    /** Changes whenever concepts may have been added to the CPG. */
    conceptsRevision?: number;
    /** Called after the selected suggestions are applied, so that the overlays reload. */
    onConceptsApplied?: () => void;
    /** Runs a System 2 prompt through the chat agent (query generation). */
    onRunPrompt: (prompt: string) => void;
    /** Opens a node in the code editor when the user clicks its location. */
    onRevealNode?: (nodeId: string) => void;
  }

  let {
    query,
    disabled = false,
    agentRunning = false,
    conceptsRevision = 0,
    onConceptsApplied,
    onRunPrompt,
    onRevealNode
  }: Props = $props();

  /** A request to System One that the user can wait for and cancel. */
  class Task<T> {
    result = $state<T | null>(null);
    error = $state<string | null>(null);
    loading = $state(false);
    /** The seconds since the request started, while it runs. */
    elapsed = $state(0);
    private controller: AbortController | null = null;
    private timer: ReturnType<typeof setInterval> | null = null;

    async run(request: (fetchFn: typeof fetch) => Promise<T>): Promise<T | null> {
      this.cancel();
      const controller = new AbortController();
      this.controller = controller;
      this.loading = true;
      this.error = null;
      this.elapsed = 0;
      const started = Date.now();
      this.timer = setInterval(
        () => (this.elapsed = Math.floor((Date.now() - started) / 1000)),
        1000
      );
      try {
        const result = await request((input, init) =>
          fetch(input, { ...init, signal: controller.signal })
        );
        if (this.controller !== controller) return null;
        this.result = result;
        return result;
      } catch (err: unknown) {
        if (controller.signal.aborted) return null;
        this.error = err instanceof Error ? err.message : String(err);
        return null;
      } finally {
        if (this.controller === controller) this.stop();
      }
    }

    cancel() {
      this.controller?.abort();
      this.stop();
    }

    reset() {
      this.cancel();
      this.result = null;
      this.error = null;
    }

    private stop() {
      this.controller = null;
      this.loading = false;
      if (this.timer) clearInterval(this.timer);
      this.timer = null;
    }
  }

  let status = $state<SystemOneStatusJSON | null>(null);
  const intent = new Task<SystemOneIntentResponseJSON>();
  const ranking = new Task<SystemOneClassesResponseJSON>();
  const suggest = new Task<SystemOneSuggestResponseJSON>();

  /** The question the intent and the ranking belong to. */
  let analyzedQuery = $state('');
  /** Whether a class (by fully qualified name) is confirmed. */
  let chosenClasses = $state<Record<string, boolean>>({});
  /** Classes the user added from the catalog, in addition to the ranked ones. */
  let addedClasses = $state<OntologyClassJSON[]>([]);
  /** The ids of the selected suggestions. */
  let selected = $state<Record<string, boolean>>({});
  let applying = $state(false);
  let applyError = $state<string | null>(null);
  let applied = $state<{ count: number; failures: string[] } | null>(null);
  let dismissedFor = $state<string | null>(null);

  let catalog = $state<OntologyClassJSON[] | null>(null);
  let pickerOpen = $state(false);
  let pickerFilter = $state('');

  onMount(() => {
    getJson<SystemOneStatusJSON>(endpoints.systemOneStatus)
      .then((s) => (status = s))
      .catch(() => (status = { configured: false }));
    return () => {
      intent.cancel();
      ranking.cancel();
      suggest.cancel();
    };
  });

  // 1. While the user types: what the question wants, after a short pause
  $effect(() => {
    const text = query.trim();
    if (!status?.configured || disabled || text.length < 4 || text.startsWith('/')) {
      untrack(() => intent.cancel());
      return;
    }
    if (untrack(() => text === analyzedQuery)) return;
    const timer = setTimeout(() => {
      // A new question: what belongs to the previous one goes
      ranking.reset();
      suggest.reset();
      chosenClasses = {};
      addedClasses = [];
      applied = null;
      applyError = null;
      analyzedQuery = text;
      intent
        .run((fetchFn) =>
          postJson<SystemOneIntentResponseJSON>(endpoints.systemOneIntent, { query: text }, fetchFn)
        )
        .then((result) => {
          // 2. A question about code by its meaning needs classes: rank them right away, but only
          // if the question has not changed meanwhile. A local model answers one request after
          // the other, so a stale ranking would delay the next decision.
          if (result?.rankClasses && query.trim() === text) rankClasses();
        });
    }, 400);
    return () => clearTimeout(timer);
  });

  function rankClasses() {
    const text = analyzedQuery;
    ranking
      .run((fetchFn) =>
        postJson<SystemOneClassesResponseJSON>(
          endpoints.systemOneClasses,
          { query: text, conceptsRevision },
          fetchFn
        )
      )
      .then((result) => {
        if (!result) return;
        chosenClasses = Object.fromEntries(
          result.classes.map((c) => [c.ontologyClass.fqn, c.preselected])
        );
      });
  }

  /** The ranked classes and the added ones, as the chips show them. */
  const classChips = $derived.by(() => {
    const chips: { cls: OntologyClassJSON; ranked: RankedClassJSON | null }[] = (
      ranking.result?.classes ?? []
    ).map((r) => ({ cls: r.ontologyClass, ranked: r }));
    for (const cls of addedClasses) {
      if (!chips.some((c) => c.cls.fqn === cls.fqn)) chips.push({ cls, ranked: null });
    }
    return chips;
  });
  const chosenFqns = $derived(
    classChips.filter((c) => chosenClasses[c.cls.fqn]).map((c) => c.cls.fqn)
  );

  function toggleClass(fqn: string) {
    chosenClasses = { ...chosenClasses, [fqn]: !chosenClasses[fqn] };
  }

  async function togglePicker() {
    pickerOpen = !pickerOpen;
    pickerFilter = '';
    if (pickerOpen && !catalog) {
      catalog = await getJson<OntologyClassJSON[]>(endpoints.systemOneCatalog).catch(() => []);
    }
  }

  const pickerMatches = $derived.by(() => {
    if (!catalog) return [];
    const filter = pickerFilter.trim().toLowerCase();
    return catalog
      .filter((c) => !classChips.some((chip) => chip.cls.fqn === c.fqn))
      .filter(
        (c) =>
          !filter ||
          c.name.toLowerCase().includes(filter) ||
          c.domain.toLowerCase().includes(filter) ||
          (c.description ?? '').toLowerCase().includes(filter)
      )
      .slice(0, 80);
  });

  function addClass(cls: OntologyClassJSON) {
    addedClasses = [...addedClasses, cls];
    chosenClasses = { ...chosenClasses, [cls.fqn]: true };
    pickerOpen = false;
  }

  // 3. Classify the nodes into the confirmed classes; the unconfirmed ranked classes are offered
  // to System One as alternatives, so that it does not force a node into a confirmed class
  function findInCode() {
    applied = null;
    applyError = null;
    const alternatives = classChips.map((c) => c.cls.fqn).filter((fqn) => !chosenClasses[fqn]);
    suggest
      .run((fetchFn) =>
        postJson<SystemOneSuggestResponseJSON>(
          endpoints.systemOneSuggest,
          { query: analyzedQuery, classes: chosenFqns, alternatives },
          fetchFn
        )
      )
      .then((result) => {
        if (!result) return;
        selected = Object.fromEntries(result.suggestions.map((s) => [s.id, !!s.preselected]));
      });
  }

  /** A new concept and the operations that belong to it. */
  interface SuggestionGroup {
    concept: OverlaySuggestionJSON | null;
    operations: OverlaySuggestionJSON[];
  }

  /** The suggestions grouped by concept; operations of concepts already in the CPG come last. */
  const groups = $derived.by((): SuggestionGroup[] => {
    const all = suggest.result?.suggestions ?? [];
    const result: SuggestionGroup[] = all
      .filter((s) => s.kind === 'concept')
      .map((concept) => ({
        concept,
        operations: all.filter((s) => s.conceptSuggestionId === concept.id)
      }))
      // Concepts with operations first, then by how sure System One is
      .sort(
        (a, b) =>
          Number(b.operations.length > 0) - Number(a.operations.length > 0) || best(b) - best(a)
      );
    const existing = all.filter((s) => s.kind === 'operation' && !s.conceptSuggestionId);
    if (existing.length > 0) result.push({ concept: null, operations: existing });
    return result;
  });

  function best(group: SuggestionGroup): number {
    return Math.max(
      group.concept?.confidence ?? 0,
      ...group.operations.map((o) => o.confidence ?? (o.preselected ? 1 : 0))
    );
  }

  const selectedCount = $derived(Object.values(selected).filter(Boolean).length);
  const suggestionCount = $derived(suggest.result?.suggestions.length ?? 0);

  /** Toggles a concept together with its operations, which cannot be applied without it. */
  function toggleConcept(group: SuggestionGroup) {
    if (!group.concept) return;
    const next = !selected[group.concept.id];
    const updated = { ...selected, [group.concept.id]: next };
    for (const op of group.operations) updated[op.id] = next;
    selected = updated;
  }

  /** Toggles an operation; selecting it also selects the new concept it belongs to. */
  function toggleOperation(op: OverlaySuggestionJSON) {
    const next = !selected[op.id];
    const updated = { ...selected, [op.id]: next };
    if (next && op.conceptSuggestionId) updated[op.conceptSuggestionId] = true;
    selected = updated;
  }

  function selectAll(which: 'sure' | 'all' | 'none') {
    selected = Object.fromEntries(
      (suggest.result?.suggestions ?? []).map((s) => [
        s.id,
        which === 'all' || (which === 'sure' && !!s.preselected)
      ])
    );
  }

  async function applySelected() {
    const chosen = (suggest.result?.suggestions ?? []).filter((s) => selected[s.id]);
    if (chosen.length === 0 || applying) return;
    applying = true;
    applyError = null;
    try {
      const failures = await applyOverlays(chosen);
      applied = { count: chosen.length - failures.length, failures };
      suggest.reset();
      onConceptsApplied?.();
    } catch (err: unknown) {
      applyError = err instanceof Error ? err.message : String(err);
    } finally {
      applying = false;
    }
  }

  function generateQuery() {
    const prompt = intent.result?.queryPrompt;
    if (!prompt || disabled) return;
    dismiss();
    onRunPrompt(prompt);
  }

  function dismiss() {
    dismissedFor = analyzedQuery;
    intent.cancel();
    ranking.cancel();
    suggest.cancel();
    pickerOpen = false;
  }

  function shortFile(path: string | null | undefined): string {
    if (!path) return '';
    return path.split('/').pop() ?? path;
  }

  function percent(p: number | null | undefined): string {
    return p == null ? '' : `${Math.round(p * 100)}%`;
  }

  const INTENT_LABELS: Record<string, string> = {
    QUERY_OR_CHECK: 'Security / dataflow check',
    TAG_CONCEPTS: 'Semantic concept tagging',
    EXPLAIN_CODE: 'Code explanation',
    OTHER: 'Question about the code'
  };

  const busy = $derived(intent.loading || ranking.loading || suggest.loading);
  const visible = $derived(
    Boolean(status?.configured) &&
      dismissedFor !== analyzedQuery &&
      (intent.loading ||
        intent.error !== null ||
        (intent.result?.offerActions ?? false) ||
        applied !== null)
  );
  const showClasses = $derived(
    ranking.loading || ranking.error !== null || ranking.result !== null
  );
  const activeStep = $derived(
    applied ? 3 : suggest.result || suggest.loading ? 2 : showClasses ? 1 : 3
  );
</script>

{#snippet pulse()}
  <span class="h-1.5 w-1.5 shrink-0 animate-pulse rounded-full bg-brand" aria-hidden="true"></span>
{/snippet}

{#snippet suggestionRow(s: OverlaySuggestionJSON, toggle: () => void)}
  <div class="flex items-start gap-2 rounded px-1 py-1 hover:bg-sunken">
    <input
      id="s1-{s.id}"
      type="checkbox"
      class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-brand"
      checked={Boolean(selected[s.id])}
      onchange={toggle}
    />
    <label for="s1-{s.id}" class="min-w-0 flex-1 cursor-pointer">
      <span class="flex min-w-0 items-center gap-1.5">
        <span
          class="shrink-0 font-mono text-label font-semibold {s.kind === 'concept'
            ? 'text-concept'
            : 'text-ink'}"
          title={s.description ?? s.fqn}
        >
          {s.kind === 'concept' ? '◆ ' : ''}{s.className}
        </span>
        <span class="min-w-0 truncate font-mono text-label text-ink-soft">{s.code}</span>
      </span>
      {#if s.arguments.length > 0}
        <span class="mt-0.5 flex flex-wrap gap-1">
          {#each s.arguments as arg, i (i)}
            <span
              class="rounded bg-sunken px-1 font-mono text-label text-ink-muted"
              title={arg.label}
            >
              {arg.name}={arg.label.length > 28 ? arg.label.slice(0, 28) + '…' : arg.label}
            </span>
          {/each}
        </span>
      {/if}
    </label>
    <span class="flex shrink-0 items-center gap-2 pt-px">
      {#if s.confidence != null}
        {@const pct = Math.round(s.confidence * 100)}
        <span
          class="inline-flex items-center gap-1 font-mono text-label text-ink-muted"
          title="Confidence score"
        >
          <span class="h-1 w-8 overflow-hidden rounded-full bg-muted">
            <span
              class="block h-full rounded-full {s.kind === 'concept' ? 'bg-concept' : 'bg-brand'}"
              style="width: {pct}%"
            ></span>
          </span>
          {pct}%
        </span>
      {:else}
        <span
          class="rounded bg-sunken px-1.5 py-0.25 text-label text-ink-muted italic"
          title={s.reason ?? ''}>{s.source}</span
        >
      {/if}
      {#if s.fileName}
        <button
          type="button"
          class="rounded font-mono text-label text-brand hover:underline focus-visible:outline-2 focus-visible:outline-brand"
          title="Show in the code"
          onclick={() => onRevealNode?.(s.nodeId)}
        >
          {shortFile(s.fileName)}{s.startLine ? `:${s.startLine}` : ''}
        </button>
      {/if}
    </span>
  </div>
{/snippet}

{#if visible}
  <section
    class="mb-2 overflow-hidden rounded-lg border border-brand-line bg-surface text-ui shadow-sm"
    aria-label="Guided analysis actions"
    transition:fly={{ y: 6, duration: motion(160) }}
  >
    <!-- Header strip: guided badge, visible model/latency/score & 3-step stepper -->
    <div
      class="flex flex-wrap items-center justify-between gap-2 border-b border-line bg-brand-soft px-2.5 py-1.5"
    >
      <div class="flex min-w-0 items-center gap-1.5">
        <span
          class="inline-flex h-5 shrink-0 items-center gap-1 rounded-full bg-brand px-2 text-label font-semibold text-on-brand"
        >
          {#if busy}
            <span class="h-1.5 w-1.5 animate-pulse rounded-full bg-on-brand" aria-hidden="true"
            ></span>
          {:else}
            <span aria-hidden="true">✦</span>
          {/if}
          Guided Analysis
        </span>
        {#if status?.model}
          <span class="truncate font-mono text-label text-ink-soft">{status.model}</span>
        {/if}
        {#if intent.result}
          <span class="font-mono text-label text-ink-muted">· {intent.result.latencyMs} ms</span>
          {#if intent.result.intentProbability > 0}
            <span
              class="rounded border border-brand-line bg-surface px-1.5 py-0.25 font-mono text-label font-medium text-brand"
              title="Intent confidence"
            >
              {percent(intent.result.intentProbability)}
            </span>
          {/if}
        {/if}
      </div>

      <div class="flex items-center gap-2">
        <div class="hidden items-center gap-1 text-label sm:flex">
          <span
            class="inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-medium {applied ||
            activeStep > 1
              ? 'bg-ok-soft text-ok'
              : activeStep === 1
                ? 'bg-surface text-brand shadow-xs'
                : 'text-ink-muted'}"
          >
            <span>{applied || activeStep > 1 ? '✓' : '1'}</span>
            <span>Classes</span>
          </span>
          <span class="text-ink-faint">→</span>
          <span
            class="inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-medium {applied
              ? 'bg-ok-soft text-ok'
              : activeStep === 2
                ? 'bg-surface text-brand shadow-xs'
                : 'text-ink-muted'}"
          >
            <span>{applied ? '✓' : '2'}</span>
            <span>Code</span>
          </span>
          <span class="text-ink-faint">→</span>
          <span
            class="inline-flex items-center gap-1 rounded px-1.5 py-0.5 font-medium {activeStep ===
            3
              ? 'bg-surface text-brand shadow-xs'
              : 'text-ink-muted'}"
          >
            <span>3</span>
            <span>Query</span>
          </span>
        </div>
        <IconButton label="Dismiss" onclick={dismiss}>
          <Icon name="close" size={12} />
        </IconButton>
      </div>
    </div>

    <!-- 1. Intent summary & primary actions -->
    <div
      class="flex min-h-9 items-center gap-2 px-2.5 py-1.5 {applied ? 'bg-ok-soft' : 'bg-canvas'}"
    >
      <span class="min-w-0 flex-1 truncate text-ink-soft" aria-live="polite">
        {#if applied}
          <span class="inline-flex items-center gap-1 font-semibold text-ok">
            <Icon name="check" size={12} />
            Applied {applied.count} concept{applied.count === 1 ? '' : 's'} &amp; operations — ready for
            query
          </span>
        {:else if intent.loading && !intent.result}
          <span class="inline-flex items-center gap-1.5 text-ink-muted">
            {@render pulse()}
            Analyzing your question…
          </span>
        {:else if intent.error}
          <span class="text-bad">{intent.error}</span>
        {:else if intent.result?.intent}
          <span class="font-medium text-ink">
            {INTENT_LABELS[intent.result.intent] ?? INTENT_LABELS.OTHER}
          </span>
        {/if}
      </span>
      {#if intent.result?.offerActions || applied}
        {#if !showClasses && !applied}
          <Button variant="outline" disabled={disabled || ranking.loading} onclick={rankClasses}>
            ◆ Tag concepts
          </Button>
        {/if}
        <Button
          variant={applied || !showClasses ? 'primary' : 'outline'}
          disabled={disabled || agentRunning || !intent.result?.queryPrompt}
          onclick={generateQuery}
        >
          Generate query
          <Icon name="arrow-right" size={12} />
        </Button>
      {/if}
    </div>

    <!-- 2. The classes the question needs -->
    {#if showClasses && !applied}
      <div class="border-t border-line-soft px-2.5 py-2">
        {#if ranking.loading}
          <p class="flex items-center gap-2 text-ink-muted">
            {@render pulse()}
            Ranking the ontology classes for this question… {ranking.elapsed} s
            <span class="flex-1"></span>
            <Button variant="ghost" onclick={() => ranking.cancel()}>
              <Icon name="stop" size={11} /> Stop
            </Button>
          </p>
        {:else if ranking.error}
          <p class="text-bad">{ranking.error}</p>
        {:else}
          <p class="mb-1.5 text-label text-ink-muted">
            Classes this question needs — confirm or add more:
          </p>
          <div class="flex flex-wrap items-center gap-1.5">
            {#each classChips as { cls, ranked } (cls.fqn)}
              {@const on = Boolean(chosenClasses[cls.fqn])}
              <button
                type="button"
                aria-pressed={on}
                class="inline-flex h-6 items-center gap-1 rounded-full px-2 text-label transition-colors focus-visible:outline-2 focus-visible:outline-brand {on
                  ? 'bg-concept-soft font-semibold text-concept ring-1 ring-concept-line'
                  : 'bg-sunken text-ink-muted ring-1 ring-line hover:text-ink'}"
                title="{cls.description ?? cls.fqn}{ranked
                  ? `\n${percent(ranked.probability)} · ${cls.domain}`
                  : '\nadded by you'}"
                onclick={() => toggleClass(cls.fqn)}
              >
                {#if on}<Icon name="check" size={10} />{/if}
                <span>{cls.kind === 'concept' ? '◆ ' : ''}{cls.name}</span>
                {#if ranked}
                  <span class="font-mono opacity-75">{percent(ranked.probability)}</span>
                {/if}
                {#if ranked && ranked.inCpg > 0}
                  <span class="font-mono text-ok" title="{ranked.inCpg} already in the CPG"
                    >✓{ranked.inCpg}</span
                  >
                {/if}
              </button>
            {/each}
            <div class="relative">
              <Button variant="ghost" onclick={togglePicker} aria-expanded={pickerOpen}>
                <Icon name="plus" size={11} /> Class
              </Button>
              {#if pickerOpen}
                <div
                  class="absolute bottom-full left-0 z-20 mb-1 w-72 rounded-md border border-line bg-surface p-1.5 shadow-md"
                >
                  <!-- svelte-ignore a11y_autofocus -->
                  <input
                    class="mb-1 h-7 w-full rounded border border-line bg-canvas px-2 text-ui focus-visible:outline-2 focus-visible:outline-brand"
                    placeholder="Search classes…"
                    aria-label="Search ontology classes"
                    bind:value={pickerFilter}
                    autofocus
                    onkeydown={(e) => {
                      if (e.key === 'Escape') pickerOpen = false;
                      if (e.key === 'Enter' && pickerMatches[0]) addClass(pickerMatches[0]);
                    }}
                  />
                  <ul class="max-h-56 overflow-y-auto">
                    {#if !catalog}
                      <li class="px-2 py-1 text-ink-muted">Loading…</li>
                    {/if}
                    {#each pickerMatches as cls (cls.fqn)}
                      <li>
                        <button
                          type="button"
                          class="flex w-full flex-col items-start rounded px-2 py-1 text-left hover:bg-sunken focus-visible:outline-2 focus-visible:outline-brand"
                          onclick={() => addClass(cls)}
                        >
                          <span class="font-mono text-label text-ink">
                            {cls.kind === 'concept' ? '◆ ' : ''}{cls.name}
                            <span class="font-sans text-ink-muted">· {cls.domain}</span>
                          </span>
                          {#if cls.description}
                            <span class="line-clamp-1 text-label text-ink-muted">
                              {cls.description}
                            </span>
                          {/if}
                        </button>
                      </li>
                    {/each}
                  </ul>
                </div>
              {/if}
            </div>
            <span class="flex-1"></span>
            {#if suggest.loading}
              <Button variant="outline" onclick={() => suggest.cancel()}>
                <Icon name="stop" size={11} /> Stop · {suggest.elapsed} s
              </Button>
            {:else}
              <Button
                variant={suggest.result ? 'outline' : 'primary'}
                disabled={disabled || chosenFqns.length === 0}
                onclick={findInCode}
              >
                Find in code
              </Button>
            {/if}
          </div>
          {#if suggest.error}
            <p class="mt-1.5 text-label text-bad">{suggest.error}</p>
          {/if}
        {/if}
      </div>
    {/if}

    <!-- 3. The suggestions -->
    {#if suggest.result && !applied}
      {@const r = suggest.result}
      <div class="border-t border-line-soft">
        <div class="flex flex-wrap items-center gap-x-3 gap-y-1 px-2.5 py-1.5 text-label">
          <span class="font-semibold text-ink-soft">
            {suggestionCount} suggestion{suggestionCount === 1 ? '' : 's'}
          </span>
          <span
            class="text-ink-muted"
            title="{r.questions} questions in {Math.round(r.latencyMs / 1000)} s"
          >
            {r.classifiedNodes} nodes classified{r.skippedNodes > 0
              ? ` · ${r.skippedNodes} skipped (limit)`
              : ''}
          </span>
          <span class="flex-1"></span>
          {#if suggestionCount > 0}
            <span class="flex items-center gap-0.5 text-ink-muted">
              Select
              <Button variant="ghost" onclick={() => selectAll('sure')}>sure</Button>
              <Button variant="ghost" onclick={() => selectAll('all')}>all</Button>
              <Button variant="ghost" onclick={() => selectAll('none')}>none</Button>
            </span>
          {/if}
        </div>
        {#if suggestionCount === 0}
          <p class="px-2.5 pb-2 text-ink-muted">
            No node matches {r.classes.join(', ')}. You can generate the query directly.
          </p>
        {:else}
          <ul class="max-h-72 overflow-y-auto px-1.5 pb-1.5">
            {#each groups as group (group.concept?.id ?? 'existing')}
              <li class="border-t border-line-soft py-1 first:border-t-0">
                {#if group.concept}
                  {@render suggestionRow(group.concept, () => toggleConcept(group))}
                {:else}
                  <p class="px-1 py-1 text-label text-ink-muted">
                    Operations of concepts already in the CPG
                  </p>
                {/if}
                {#if group.operations.length > 0}
                  <ul class="ml-4 border-l border-line pl-1.5">
                    {#each group.operations as op (op.id)}
                      <li>{@render suggestionRow(op, () => toggleOperation(op))}</li>
                    {/each}
                  </ul>
                {/if}
              </li>
            {/each}
          </ul>
          <div class="flex items-center gap-2 border-t border-line-soft px-2.5 py-1.5">
            {#if applyError}
              <span class="min-w-0 flex-1 truncate text-label text-bad" title={applyError}>
                {applyError}
              </span>
            {:else}
              <span class="flex-1 text-label text-ink-muted">
                Applied concepts and operations become part of the CPG for the query.
              </span>
            {/if}
            <Button
              variant="primary"
              disabled={applying || selectedCount === 0}
              onclick={applySelected}
            >
              <Icon name="check" size={12} />
              {applying ? 'Applying…' : `Apply ${selectedCount}`}
            </Button>
          </div>
        {/if}
      </div>
    {/if}

    {#if applied && applied.failures.length > 0}
      <p class="border-t border-line-soft px-2.5 py-1.5 text-label whitespace-pre-line text-bad">
        {applied.failures.join('\n')}
      </p>
    {/if}
  </section>
{/if}
