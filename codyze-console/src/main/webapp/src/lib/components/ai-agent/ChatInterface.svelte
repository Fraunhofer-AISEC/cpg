<script lang="ts">
  import { endpoints, getJsonOrNull } from '$lib/api';
  import { untrack } from 'svelte';
  import { fly } from 'svelte/transition';
  import AgentThread from './AgentThread.svelte';
  import MessageInput from './MessageInput.svelte';
  import SystemOneActionBar from './SystemOneActionBar.svelte';
  import NotConfigured from './NotConfigured.svelte';
  import {
    ActivityBar,
    CitationPreview,
    CodeNavigation,
    ContextStrip,
    EditorTabBar,
    ResizeHandle,
    StepNavigator,
    storedWidth,
    type StepSequence
  } from '$lib/components/workspace';
  import { motion } from '$lib/utils/motion';
  import {
    citedRange,
    describeNode,
    describeSelection,
    fileName,
    nodeLabel,
    selectionLines,
    tabLabel
  } from '$lib/agentThread';
  import SessionBar from './SessionBar.svelte';
  import { CodeViewer, FileTree } from '$lib/components/analysis';
  import Outline from '$lib/components/analysis/Outline.svelte';
  import FindingsView from '$lib/components/analysis/FindingsView.svelte';
  import NodeInspector from '$lib/components/analysis/inspector/NodeInspector.svelte';
  import { LoadingSpinner } from '$lib/components/ui';
  import { Button, Chip, Icon, IconButton, PanelTabs } from '$lib/components/ide';
  import { agentSession } from '$lib/stores/agentSession.svelte';
  import { settings } from '$lib/stores/settings.svelte';
  import { CodeFocus, type CodeLocation } from '$lib/stores/codeFocus.svelte';
  import { hasModifier, isTyping, modifierLabel } from '$lib/utils/keyboard';
  import { layers, layerInfos } from '$lib/stores/layers.svelte';
  import { navigation } from '$lib/stores/navigation.svelte';
  import { collapseWhenNarrow } from '$lib/narrow.svelte';
  import type { InspectorSection } from '$lib/stores/codeFocus.svelte';
  import { EditorTabs } from '$lib/stores/editorTabs.svelte';
  import { relativePath } from '$lib/utils/paths';
  import {
    extractCitations,
    toolStepResult,
    type ToolStepResult,
    pathNodeIds,
    resolveNodes
  } from '$lib/agentEvidence';
  import {
    ConversationEvidence,
    type TimelineBlock
  } from '$lib/stores/conversationEvidence.svelte';
  import type { ThreadNode } from '$lib/stores/codeFocus.svelte';
  import CommandPalette, { type PaletteCommand } from './CommandPalette.svelte';
  import { clearNodeDetailsCache, getNodeDetails, getNodeDetailsAt } from '$lib/nodeDetails';
  import { GraphPanel } from '$lib/stores/graphPanel.svelte';
  import {
    clearGraphCache,
    evidencePath,
    getEvidenceGraph,
    getPathsGraph,
    getSliceCounts,
    type EvidenceStep,
    type SliceCounts,
    type GraphNode
  } from '$lib/graph';
  import GraphPanelView from '$lib/components/analysis/graph/GraphPanel.svelte';
  import CodeContextMenu, {
    type ContextMenuItem
  } from '$lib/components/analysis/CodeContextMenu.svelte';
  import { countByTranslationUnit, getComponentOverlays, type FileOverview } from '$lib/overview';
  import type {
    FindingsJSON,
    NodePathsJSON,
    NodeSliceJSON,
    RequirementJSON,
    AnalysisResultJSON,
    TranslationUnitJSON,
    ChatMessage,
    ComponentJSON,
    ConceptSuggestionItem,
    Model,
    NodeDetailsJSON,
    NodeJSON,
    OverlayJSON,
    ToolActivity,
    ContextUsageJSON,
    CodeSelection
  } from '$lib/types';

  let selectedNode = $state<NodeJSON | null>(null);
  let selectedTranslationUnit = $state<TranslationUnitJSON | null>(null);
  let selectedComponentName = $state<string | null>(null);
  // The selected unit including its code, which is not part of the units in analysisResult
  let openedUnit = $state.raw<TranslationUnitJSON | null>(null);

  // The inspected node, shared with the code viewer
  const focus = new CodeFocus();

  // The files opened in tabs, with their code and scroll positions, so switching between tabs is
  // instant and keeps the place in each file. Both are only kept while the tab is open
  const tabs = new EditorTabs();
  // They are caches that are never rendered, so they are not reactive on purpose
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const unitCode = new Map<string, TranslationUnitJSON>();
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const scrollPositions = new Map<string, number>();

  async function loadUnit(componentName: string, tuId: string) {
    const unit = await getJsonOrNull<TranslationUnitJSON>(
      endpoints.translationUnit(componentName, tuId)
    );
    if (unit && tabs.tabs.some((t) => t.id === tuId)) unitCode.set(tuId, unit);
    // Ignore the response if another unit was selected in the meantime
    if (selectedTranslationUnit?.id === tuId) openedUnit = unit;
  }

  // Shows a file in its tab, opening the tab and loading the code if needed
  function showUnit(unit: TranslationUnitJSON) {
    for (const closed of tabs.open(unit)) forgetUnit(closed.id);
    selectedTranslationUnit = unit;
    const comp = findComponentForTu(unit.id);
    selectedComponentName = comp?.name ?? null;
    const cached = unitCode.get(unit.id);
    if (cached) openedUnit = cached;
    else if (comp) loadUnit(comp.name, unit.id);
  }

  function forgetUnit(unitId: string) {
    unitCode.delete(unitId);
    scrollPositions.delete(unitId);
  }

  function closeTab(unitId: string) {
    const next = tabs.close(unitId);
    forgetUnit(unitId);
    if (unitId !== selectedTranslationUnit?.id) return;
    if (next) {
      handleFileSelect(next);
    } else {
      selectedTranslationUnit = null;
      selectedNode = null;
      openedUnit = null;
    }
  }

  function findTranslationUnit(node: NodeJSON): TranslationUnitJSON | null {
    if (!analysisResult) return null;
    if (node.translationUnitId) {
      for (const component of analysisResult.components) {
        const tu = component.translationUnits.find((tu) => tu.id === node.translationUnitId);
        if (tu) return tu;
      }
    }
    if (node.fileName) {
      for (const component of analysisResult.components) {
        const tu = component.translationUnits.find((tu) => tu.name.includes(node.fileName!));
        if (tu) return tu;
      }
    }
    if (node.componentName) {
      const component = analysisResult.components.find((c) => c.name === node.componentName);
      if (component?.translationUnits.length) return component.translationUnits[0];
    }
    return null;
  }

  async function handleNodeClick(node: NodeJSON) {
    // Compact tool results (nodeId, signature, file:line) carry no translation unit, so look the node up by its ID
    if (!node.translationUnitId && !node.fileName) {
      const id = (node as NodeJSON & { nodeId?: string }).nodeId ?? node.id;
      if (!id) return;
      const resolved = (await resolveNodes([id])).get(id);
      if (!resolved) return;
      node = resolved;
    }
    const tu = findTranslationUnit(node);
    if (!tu) return;
    selectedNode = node;
    showUnit(tu);
  }

  // Opens the file of a node selected in the inspector and inspects the node there
  function handleNavigateToNode(ref: NodeJSON) {
    handleNodeClick({
      ...ref,
      code: ref.code,
      astChildren: [],
      prevDFG: [],
      nextDFG: []
    });
  }

  // Questions about the inspected node, which are put into the input so they can be adjusted
  const nodeQuestions: { label: string; question: (where: string) => string }[] = [
    {
      label: 'Explain',
      question: (where) => `Explain what ${where} does and why it matters for security.`
    },
    {
      label: 'Where does the value come from?',
      question: (where) =>
        `Where does the value of ${where} come from? Follow the dataflow backwards to its origins (e.g. user input, files, network, constants).`
    },
    {
      label: 'Reachable from outside?',
      question: (where) =>
        `Can ${where} be reached from an entry point of the program? Show the call path.`
    },
    {
      label: 'How does it depend on its function?',
      question: (where) =>
        `How does ${where} depend on the rest of its function? Look at its data and control dependences: what affects it, and what does it affect?`
    }
  ];

  function askAboutNode(details: NodeDetailsJSON, question: (where: string) => string) {
    onMessageChange(question(describeNode(details.node)));
  }

  // The input next to selected code asks right away. The selection is the context of the question,
  // instead of the inspected node

  function askAboutSelection(question: string, selection: CodeSelection) {
    if (isLoading) return;
    // The draft in the input stays where it is
    const draft = currentMessage;
    showAgent();
    conversation.chosenBlock = null;
    onMessageChange(question);
    onSendMessage(
      describeSelection(selection),
      `${fileName(selection.fileName)}:${selectionLines(selection)}`
    );
    onMessageChange(draft);
  }

  // Selects a node in the inspector: nodes in the open file are revealed in it, others open their file
  function selectRef(ref: NodeJSON) {
    if (ref.translationUnitId && ref.translationUnitId !== selectedTranslationUnit?.id) {
      handleNavigateToNode(ref);
    } else {
      showInspector();
      focus.inspect(() => getNodeDetails(ref.id), true);
    }
  }

  function handleFileSelect(unit: TranslationUnitJSON, record = true) {
    if (record) focus.record({ unitId: unit.id, label: unit.name });
    selectedNode = null;
    showUnit(unit);
  }

  function findUnitById(unitId: string): TranslationUnitJSON | null {
    for (const component of analysisResult?.components ?? []) {
      const unit = component.translationUnits.find((tu) => tu.id === unitId);
      if (unit) return unit;
    }
    return null;
  }

  // Shows a location of the history, without recording it again
  function goTo(location: CodeLocation | null) {
    if (!location) return;
    const unit = findUnitById(location.unitId);
    if (!unit) return;
    if (unit.id !== selectedTranslationUnit?.id) handleFileSelect(unit, false);
    const nodeId = location.nodeId;
    if (nodeId) {
      showInspector();
      focus.inspect(() => getNodeDetails(nodeId), true, undefined, false);
    }
  }

  const goBack = () => goTo(focus.back());
  const goForward = () => goTo(focus.forward());

  // Goes to a step of the dataflow path, opening its file if needed
  function goToStep(index: number) {
    const ref = focus.path[index];
    if (ref) selectRef(ref);
  }

  function stepPath(delta: number) {
    const ref = focus.pathStep(delta);
    if (ref) selectRef(ref);
  }

  // The steps of the path in the navigator over the code
  const pathSteps = $derived(
    focus.path.map((ref) => {
      const code = ref.code.length <= 28 ? ref.code : '';
      return {
        label: code || ref.name || ref.code,
        title: `${ref.type} ${ref.code} · ${ref.startLine >= 1 ? `${ref.fileName}:${ref.startLine}` : 'no location'}`
      };
    })
  );

  // The sequences of steps the navigator over the code goes through: the places the answer cites
  // and a dataflow path that was followed
  const stepSequences = $derived.by((): StepSequence[] => {
    const sequences: StepSequence[] = [];
    if (conversation.threadSteps.length > 0) {
      sequences.push({
        id: 'thread',
        label: 'Answer',
        agent: true,
        steps: conversation.threadSteps.map((s) => ({ label: s.label, title: s.title })),
        index: threadStepIndex,
        onSelect: goToThreadStep,
        onClose: () => layers.toggle('agent'),
        closeTitle: 'Hide the places the answer cites'
      });
    }
    if (focus.path.length >= 2) {
      sequences.push({
        id: 'path',
        label: 'Path',
        steps: pathSteps,
        index: focus.pathIndex,
        onSelect: goToStep,
        onClose: () => focus.clearPath(),
        closeTitle: 'Close the dataflow path'
      });
    }
    return sequences;
  });

  // Goes to the next or previous step of the sequence shown in the navigator
  function stepSequence(delta: number) {
    if (sequence === 'thread') {
      const index =
        threadStepIndex < 0
          ? delta > 0
            ? 0
            : conversation.threadSteps.length - 1
          : threadStepIndex + delta;
      if (index >= 0 && index < conversation.threadSteps.length) goToThreadStep(index);
    } else if (sequence === 'path') {
      stepPath(delta);
    }
  }

  function handleKeydown(event: KeyboardEvent) {
    // The palette is also opened from an input, e.g. the question to the agent. It is a shortcut
    // with a modifier, so it does not get in the way of typing
    if (hasModifier(event) && !event.altKey && event.key.toLowerCase() === 'p') {
      // Replaces printing the page
      event.preventDefault();
      paletteQuery = event.shiftKey ? '>' : '';
      return;
    }
    if (isTyping(event)) return;
    // The column over the graph closes first, then the graph
    if (event.key === 'Escape' && columnOverGraph && !contextCollapsed) {
      event.preventDefault();
      contextCollapsed = true;
      return;
    }
    if (event.key === 'Escape' && !graph.open) {
      // Deselects, unless something else used the key (e.g. closing a popup). That is only known
      // once all listeners have run
      setTimeout(() => {
        if (!event.defaultPrevented) focus.clear();
      });
      return;
    }
    if (event.key === 'F8' && !hasModifier(event) && !event.altKey && sequence) {
      event.preventDefault();
      stepSequence(event.shiftKey ? -1 : 1);
      return;
    }
    if (event.altKey && !hasModifier(event) && event.key === 'ArrowLeft') {
      event.preventDefault();
      goBack();
    } else if (event.altKey && !hasModifier(event) && event.key === 'ArrowRight') {
      event.preventDefault();
      goForward();
    }
  }

  function handleComponentSelect(name: string) {
    const unit = analysisResult?.components.find((c) => c.name === name)?.translationUnits[0];
    if (unit) handleFileSelect(unit);
  }

  function findComponentForTu(tuId: string): ComponentJSON | null {
    if (!analysisResult) return null;
    return (
      analysisResult.components.find((c) => c.translationUnits.some((tu) => tu.id === tuId)) ?? null
    );
  }

  interface Props {
    messages: ChatMessage[];
    currentMessage: string;
    isLoading: boolean;
    streamingContent: string;
    /** How full the context window of the model was in its latest request */
    contextUsage?: ContextUsageJSON | null;
    /** The tool call the agent is running, until its result arrives */
    activity?: ToolActivity | null;
    models?: Model[];
    selectedModel?: Model | null;
    analysisResult?: AnalysisResultJSON | null;
    suggestions?: ConceptSuggestionItem[];
    onApplySuggestions?: (accepted: ConceptSuggestionItem[]) => Promise<void> | void;
    /**
     * Sends the current message, with a description of the selected node as context, if any, and
     * a short name of it to show with the question
     */
    onSendMessage: (context?: string, contextLabel?: string) => void;
    /** Stops the agent, keeping what it found so far */
    onStop?: () => void;
    onReset: () => void;
    onMessageChange: (message: string) => void;
    onModelSelect?: (model: Model) => void;
    onPromptSelect?: (name: string, args: Record<string, string>) => void;
  }

  let {
    messages,
    currentMessage,
    isLoading,
    streamingContent,
    contextUsage = null,
    activity = null,
    models = [],
    selectedModel = null,
    analysisResult,
    suggestions = $bindable([]),
    onApplySuggestions,
    onSendMessage,
    onStop,
    onReset,
    onMessageChange,
    onModelSelect,
    onPromptSelect
  }: Props = $props();

  // The evidence trail of the conversation: its steps, the nodes they return and the diagnostics
  const conversation = new ConversationEvidence(() => ({
    messages,
    streamingContent,
    isLoading,
    agentVisible: layers.visible.agent
  }));

  // The component of the open file, or of the last open file if all tabs were closed
  const selectedComponent: ComponentJSON | null = $derived(
    analysisResult?.components.find((c) => c.name === selectedComponentName) ?? null
  );

  // The query of the quick open and command palette, null while it is closed
  let paletteQuery = $state<string | null>(null);

  // The files of the open component for the quick open, with their relative paths
  const paletteFiles = $derived(
    (selectedComponent?.translationUnits ?? []).map((unit) => ({
      unit,
      path: relativePath(selectedComponent, unit)
    }))
  );

  // The files of the history, most recent first, which the quick open lists first
  const recentUnitIds = $derived([...new Set(focus.history.map((l) => l.unitId).reverse())]);

  // Inspects the selected node again, revealing a section of the inspector, e.g. its callers
  function showSection(section: InspectorSection) {
    const node = focus.details?.node;
    if (!node) return;
    showInspector();
    focus.inspect(() => getNodeDetails(node.id), true, section, false);
  }

  // All actions of the page, for the command palette
  const paletteCommands = $derived.by((): PaletteCommand[] => {
    const mod = modifierLabel();
    const details = focus.details;
    const noSelection = details ? undefined : 'No node is selected';
    return [
      {
        id: 'code-theme',
        category: 'Settings',
        label: 'Choose the code theme…',
        run: () => (settings.open = true)
      },
      {
        id: 'open-file',
        category: 'Go',
        label: 'Open file…',
        shortcut: `${mod}P`,
        run: () => (paletteQuery = '')
      },
      {
        id: 'ask',
        category: 'Selection',
        label: 'Ask the agent about the selected code',
        shortcut: `${mod}K`,
        disabledReason: openedUnit ? undefined : 'No file is open',
        run: () => askRequest++
      },
      {
        id: 'back',
        category: 'Go',
        label: 'Back',
        shortcut: 'Alt+←',
        disabledReason: focus.canGoBack ? undefined : 'Nothing to go back to',
        run: goBack
      },
      {
        id: 'forward',
        category: 'Go',
        label: 'Forward',
        shortcut: 'Alt+→',
        disabledReason: focus.canGoForward ? undefined : 'Nothing to go forward to',
        run: goForward
      },
      ...layerInfos.map((layer) => ({
        id: `layer-${layer.id}`,
        category: 'Layers',
        label: `${layers.visible[layer.id] ? 'Hide' : 'Show'} ${layer.icon} ${layer.label}`,
        run: () => layers.toggle(layer.id)
      })),
      {
        id: 'graph-backward',
        category: 'Graph',
        label: `PDG: What affects this?${slicePreview(sliceCounts?.backward)}`,
        disabledReason: noSelection ?? graphDisabledReason(sliceCounts?.backward),
        run: () => details && graph.show(details.node.id, 'BACKWARD', undefined, undefined, 'PDG')
      },
      {
        id: 'graph-forward',
        category: 'Graph',
        label: `PDG: What does this affect?${slicePreview(sliceCounts?.forward)}`,
        disabledReason: noSelection ?? graphDisabledReason(sliceCounts?.forward),
        run: () => details && graph.show(details.node.id, 'FORWARD', undefined, undefined, 'PDG')
      },
      {
        id: 'graph-close',
        category: 'Graph',
        label: 'Close the dependence graph',
        disabledReason: graph.open ? undefined : 'No graph is shown',
        run: () => graph.close()
      },
      {
        id: 'step-next',
        category: sequence === 'path' ? 'Path' : 'Answer',
        label: 'Next step',
        shortcut: 'F8',
        disabledReason: sequence ? undefined : 'No steps are shown',
        run: () => stepSequence(1)
      },
      {
        id: 'step-previous',
        category: sequence === 'path' ? 'Path' : 'Answer',
        label: 'Previous step',
        shortcut: 'Shift+F8',
        disabledReason: sequence ? undefined : 'No steps are shown',
        run: () => stepSequence(-1)
      },
      {
        id: 'path-clear',
        category: 'Path',
        label: 'Close the dataflow path',
        disabledReason: focus.path.length > 0 ? undefined : 'No path is shown',
        run: () => focus.clearPath()
      },
      {
        id: 'callers',
        category: 'Selection',
        label: 'Show callers',
        disabledReason:
          noSelection ?? (details!.callers.length > 0 ? undefined : 'The selection has no callers'),
        run: () => showSection('callers')
      },
      {
        id: 'callees',
        category: 'Selection',
        label: 'Show callees',
        disabledReason:
          noSelection ??
          (details!.callTargets.length > 0 || details!.callees.length > 0
            ? undefined
            : 'The selection calls nothing'),
        run: () => showSection(details!.callTargets.length > 0 ? 'callTargets' : 'callees')
      },
      {
        id: 'ask-node',
        category: 'Selection',
        label: 'Ask the agent about it',
        disabledReason:
          noSelection ?? (selectedModel ? undefined : 'No LLM provider is configured'),
        run: () => {
          showAgent();
          askAboutNode(details!, nodeQuestions[0].question);
        }
      },
      {
        id: 'reveal',
        category: 'Selection',
        label: 'Reveal the file in the file tree',
        disabledReason: openedUnit ? undefined : 'No file is open',
        run: () => openedUnit && revealInTree(openedUnit.id)
      },
      {
        id: 'sidebar',
        category: 'View',
        label: sidebarOpen ? 'Hide the sidebar' : 'Show the sidebar',
        run: () => (sidebarOpen = !sidebarOpen)
      },
      {
        id: 'files',
        category: 'View',
        label: 'Show the files',
        run: () => {
          sidebarView = 'files';
          sidebarOpen = true;
        }
      },
      {
        id: 'outline',
        category: 'View',
        label: 'Show the outline',
        run: () => {
          sidebarView = 'outline';
          sidebarOpen = true;
        }
      },
      {
        id: 'context',
        category: 'View',
        label: contextCollapsed ? 'Show the right column' : 'Hide the right column',
        run: () => (contextCollapsed ? openTab(contextTab) : (contextCollapsed = true))
      },
      {
        id: 'inspector',
        category: 'View',
        label: 'Show the inspector',
        run: () => openTab('inspector')
      },
      { id: 'agent', category: 'View', label: 'Show the agent', run: showAgent },
      {
        id: 'commands',
        category: 'View',
        label: 'Show all commands',
        shortcut: `${mod}Shift+P`,
        run: () => (paletteQuery = '>')
      }
    ];
  });

  // Changes whenever concepts may have been added to the CPG: when suggestions are applied and
  // after every turn of the agent, whose tools can add concepts as well
  let conceptsRevision = $state(0);

  async function handleApplyAndReload(accepted: ConceptSuggestionItem[]) {
    await onApplySuggestions?.(accepted);
    conceptsRevision += 1;
    // The applied concepts change the details of the nodes they are attached to, the annotations
    // and the counts in the file tree
    clearNodeDetailsCache();
    clearGraphCache();
    focus.invalidate();
  }

  // The dependence graph of a statement, shown next to the code
  const graph = new GraphPanel();
  const graphWidthKey = 'codyze-agent-graph-width';
  let graphWidth = $state(storedWidth(graphWidthKey, 360, 540));

  // How many statements are in the slices of the inspected node, to preview them in the commands
  let sliceCounts = $state.raw<SliceCounts | null>(null);
  $effect(() => {
    const id = focus.details?.node.id;
    void focus.revision;
    const hops = graph.hops;
    sliceCounts = null;
    if (!id) return;
    getSliceCounts(id, hops)
      .then((counts) => {
        if (id === focus.details?.node.id) sliceCounts = counts;
      })
      .catch(() => {});
  });

  function slicePreview(count: number | undefined): string {
    return count === undefined
      ? ''
      : count > 0
        ? ` · ${count} ${count === 1 ? 'statement' : 'statements'}`
        : '';
  }

  function graphDisabledReason(count: number | undefined): string | undefined {
    return count === 0 ? 'None in this function' : undefined;
  }

  // The statement of the slice a node belongs to: the statement itself, or the innermost one that
  // contains the start of the node
  function sliceNodeFor(node: NodeJSON): GraphNode | null {
    const nodes = graph.slice?.nodes ?? [];
    const exact = nodes.find((n) => n.id === node.id);
    if (exact || node.startLine < 1) return exact ?? null;
    return (
      nodes
        .filter(
          (n) =>
            n.kind !== 'STUB' &&
            n.kind !== 'OVERLAY' &&
            n.node.translationUnitId === node.translationUnitId &&
            n.startLine <= node.startLine &&
            node.startLine <= n.endLine
        )
        .sort((a, b) => a.endLine - a.startLine - (b.endLine - b.startLine))[0] ?? null
    );
  }

  // The graph needs the width: while it is open, the navigation and the sidebar are collapsed. When
  // it closes, what it collapsed is opened again, unless it was toggled in between
  // A graph opened from the code also folds the column of the inspector and the agent into its
  // strip; opened from there, it lies over the graph, so that the code keeps its width. A graph the
  // agent opened, e.g. the evidence of an answer, keeps the column, which shows the answer
  let graphByAgent = $state(false);
  const columnOverGraph = $derived(graph.open && !graphByAgent);
  let collapsedForGraph = { navigation: false, sidebar: false, context: false };
  $effect(() => {
    const open = graph.open;
    untrack(() => {
      if (open) {
        collapsedForGraph = {
          navigation: !navigation.collapsed,
          sidebar: sidebarOpen,
          context: !graphByAgent && !contextCollapsed
        };
        navigation.collapsed = true;
        sidebarOpen = false;
        if (!graphByAgent) contextCollapsed = true;
      } else {
        graphByAgent = false;
        if (collapsedForGraph.navigation && navigation.collapsed) navigation.collapsed = false;
        if (collapsedForGraph.sidebar && !sidebarOpen) sidebarOpen = true;
        if (collapsedForGraph.context && contextCollapsed) contextCollapsed = false;
        collapsedForGraph = { navigation: false, sidebar: false, context: false };
      }
    });
  });

  // The graph follows what is inspected: inside the slice it selects the statement, outside of it
  // the slice is re-rooted at the node, unless the graph is pinned
  $effect(() => {
    const details = focus.details;
    untrack(() => {
      if (!graph.open || !details) return;
      const hit = sliceNodeFor(details.node);
      if (hit) {
        if (graph.selectedId !== hit.id) graph.select(hit.id);
        return;
      }
      // Functions and nodes outside of functions have no slice of their own
      const fn = details.enclosingFunction;
      // Paths stay as they are, like a pinned slice
      if (graph.pinned || graph.paths || !fn || fn.id === details.node.id) return;
      graph.show(details.node.id, graph.direction, graph.hops);
    });
  });

  // Clicking a statement in the graph inspects it, which shows it in the code
  function selectGraphNode(node: GraphNode) {
    if (node.kind === 'STUB') return;
    if (contextTab !== 'inspector' || contextCollapsed) markInspectorUnseen();
    focus.inspect(() => getNodeDetails(node.id), true);
  }

  // The statements of the slice in the open file, shown as tinted lines in the code
  const graphSlice = $derived.by(() => {
    const slice = graph.open ? graph.slice : null;
    const unit = openedUnit;
    if (!slice || !unit) return undefined;
    return {
      ranges: slice.nodes
        .filter(
          (n) => n.kind !== 'STUB' && n.node.translationUnitId === unit.id && n.startLine >= 1
        )
        .map((n) => ({
          id: n.id,
          first: n.startLine,
          last: n.endLine,
          label: `Dependence graph: ${n.code}`
        })),
      selectedId: graph.selectedId,
      hoveredId: graph.hoveredId,
      onHover: (id: string | null) => (graph.hoveredId = id)
    };
  });

  // The menu of a right click in the code, with the size of the slices for its entries
  let codeMenu = $state.raw<{
    details: NodeDetailsJSON;
    x: number;
    y: number;
    counts: SliceCounts | null;
  } | null>(null);

  function openCodeMenu(target: { details: NodeDetailsJSON; x: number; y: number }) {
    codeMenu = { ...target, counts: null };
    getSliceCounts(target.details.node.id, graph.hops)
      .then((counts) => {
        if (codeMenu?.details === target.details) codeMenu = { ...codeMenu, counts };
      })
      .catch(() => {});
  }

  // Shows a list of the inspector for a node, e.g. its callers
  function showSectionOf(details: NodeDetailsJSON, section: InspectorSection) {
    showInspector();
    focus.inspect(() => Promise.resolve(details), true, section);
  }

  const codeMenuItems = $derived.by((): ContextMenuItem[] => {
    if (!codeMenu) return [];
    const { details, counts } = codeMenu;
    const size = (count: number | undefined) =>
      count === undefined
        ? undefined
        : count > 0
          ? `${count} ${count === 1 ? 'statement' : 'statements'}`
          : undefined;
    const hasCallees = details.callTargets.length > 0 || details.callees.length > 0;
    return [
      {
        label: 'PDG: What affects this?',
        hint: size(counts?.backward),
        disabledReason: graphDisabledReason(counts?.backward),
        run: () => graph.show(details.node.id, 'BACKWARD', undefined, undefined, 'PDG')
      },
      {
        label: 'PDG: What does this affect?',
        hint: size(counts?.forward),
        disabledReason: graphDisabledReason(counts?.forward),
        run: () => graph.show(details.node.id, 'FORWARD', undefined, undefined, 'PDG')
      },
      {
        label: 'Show callers',
        separator: true,
        hint: details.callers.length > 0 ? `${details.callers.length}` : undefined,
        disabledReason: details.callers.length > 0 ? undefined : 'none',
        run: () => showSectionOf(details, 'callers')
      },
      {
        label: 'Show callees',
        hint: hasCallees ? `${details.callTargets.length + details.callees.length}` : undefined,
        disabledReason: hasCallees ? undefined : 'none',
        run: () =>
          showSectionOf(details, details.callTargets.length > 0 ? 'callTargets' : 'callees')
      },
      {
        label: 'Ask agent about this…',
        separator: true,
        run: () => {
          showAgent();
          askAboutNode(details, nodeQuestions[0].question);
        }
      }
    ];
  });

  // The findings of the requirements: the file of each, and showing it in the code
  function findingFile(finding: FindingsJSON): string {
    const unit = finding.translationUnit ? findUnitById(finding.translationUnit) : null;
    const component = unit ? findComponentForTu(unit.id) : null;
    return unit && component
      ? relativePath(component, unit)
      : (finding.path.split('/').pop() ?? finding.path);
  }

  function openFinding(finding: FindingsJSON) {
    const unit = finding.translationUnit ? findUnitById(finding.translationUnit) : null;
    const component = unit ? findComponentForTu(unit.id) : null;
    if (!unit || !component) return;
    if (unit.id !== selectedTranslationUnit?.id) handleFileSelect(unit);
    // The findings are not drawn in the code until one is asked for
    layers.reveal('findings');
    showInspector();
    // The node at the place of the finding, which shows it in the code
    focus.inspect(
      () =>
        getNodeDetailsAt(component.name, unit.id, finding.startLine, finding.startColumn, {
          line: finding.endLine,
          column: finding.endColumn
        }),
      true
    );
  }

  function askAboutRequirement(requirement: RequirementJSON, finding?: FindingsJSON) {
    showAgent();
    onMessageChange(
      finding
        ? `The requirement "${requirement.name}" (${requirement.id}: ${requirement.description}) is violated at ${findingFile(finding)}:${finding.startLine}. Why? Follow the evidence in the code and explain what would have to change for the requirement to hold.`
        : `Why is the requirement "${requirement.name}" (${requirement.id}: ${requirement.description}) not fulfilled? Find the places in the code that violate it and explain why.`
    );
  }

  // The places in the open file that violate a requirement, for the findings layer
  const openFindings = $derived(
    (analysisResult?.findings ?? [])
      .filter((f) => f.translationUnit === openedUnit?.id && f.kind.toLowerCase() === 'fail')
      .map((f) => ({
        startLine: f.startLine,
        endLine: f.endLine,
        label: `Violates ${f.rule ?? 'a requirement'}`
      }))
  );

  // The concepts and operations of the selected component, counted per file in the file tree
  let componentOverlays = $state.raw<OverlayJSON[]>([]);
  const conceptCounts = $derived(countByTranslationUnit(componentOverlays));

  async function loadComponentOverlays(component: string) {
    const overlays = await getComponentOverlays(component);
    if (component === selectedComponentName) componentOverlays = overlays;
  }

  $effect(() => {
    void focus.revision;
    if (selectedComponentName) loadComponentOverlays(selectedComponentName);
  });

  // Selects and reveals a node the agent refers to (a citation, a node a tool returned, a
  // suggestion, ...), opening its file if needed. The agent tab stays open, so the answer stays in
  // view; the inspector tab is only marked. The location is resolved by the backend, since tool
  // results only name the file
  async function revealFromAgent(nodeId: string | null | undefined) {
    if (!nodeId) return;
    const details = await getNodeDetails(nodeId).catch(() => null);
    if (!details) return;
    const unitId = details.node.translationUnitId;
    const unit = unitId ? findUnitById(unitId) : null;
    if (unit && unit.id !== selectedTranslationUnit?.id) handleFileSelect(unit);
    if (contextTab !== 'inspector' || contextCollapsed) markInspectorUnseen();
    // The user did not select the node, so it is not sent as the context of the next question
    dismissedContextId = details.node.id;
    focus.inspect(() => Promise.resolve(details), true);
  }

  // Inspects a node cited by the agent and shows it in the code
  function openCitation(nodeId: string) {
    citeHover = null;
    followCited(nodeId);
  }

  // The lines of the citation that was followed last, which light up once in the code
  let citedFlash = $state.raw<{
    first: number;
    last: number;
    key: number;
    unitId: string;
  } | null>(null);
  let flashTimer: ReturnType<typeof setTimeout> | undefined;

  // Shows a node the answer cites in the code and lights up its lines, so that the eye finds it
  // after the jump. The light is gone after a moment, so that it does not light up again when the
  // file is opened later
  async function followCited(nodeId: string) {
    await revealFromAgent(nodeId);
    const ref = conversation.citedRefs.get(nodeId) ?? conversation.evidenceRefs.get(nodeId);
    if (!ref?.translationUnitId || ref.startLine < 1) return;
    citedFlash = {
      ...citedRange(ref),
      key: (citedFlash?.key ?? 0) + 1,
      unitId: ref.translationUnitId
    };
    clearTimeout(flashTimer);
    flashTimer = setTimeout(() => (citedFlash = null), 2000);
  }

  // The citation under the mouse in an answer: its node is shown in a preview next to it, its
  // lines are tinted in the code and its statement stands out in the graph, without changing what
  // is selected. A citation is the only way the answer marks the code
  let citeHover = $state.raw<{ ref: NodeJSON; chip: DOMRect } | null>(null);
  let citeGraphHover = false;

  function hoverCitation(nodeId: string | null, chip: HTMLElement | null) {
    const ref = nodeId
      ? (conversation.citedRefs.get(nodeId) ?? conversation.evidenceRefs.get(nodeId))
      : undefined;
    citeHover = ref && chip ? { ref, chip: chip.getBoundingClientRect() } : null;
    const statement = nodeId ? graph.evidence?.statementOf[nodeId] : undefined;
    if (statement && graph.slice?.nodes.some((n) => n.id === statement)) {
      graph.hoveredId = statement;
      citeGraphHover = true;
    } else if (citeGraphHover) {
      graph.hoveredId = null;
      citeGraphHover = false;
    }
  }

  // The lines of the hovered citation in the open file
  const citedLines = $derived(
    citeHover && openedUnit && citeHover.ref.translationUnitId === openedUnit.id
      ? citedRange(citeHover.ref)
      : null
  );

  // The code of the files cited in answers, for the previews of their citations
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const previewCode = new Map<string, Promise<string[] | null>>();

  function codeOf(ref: NodeJSON): Promise<string[] | null> {
    const unitId = ref.translationUnitId;
    const componentName = ref.componentName;
    if (!unitId || !componentName) return Promise.resolve(null);
    let code = previewCode.get(unitId);
    if (!code) {
      code = getJsonOrNull<TranslationUnitJSON>(
        endpoints.translationUnit(componentName, unitId)
      ).then((unit) => unit?.code?.split('\n') ?? null);
      previewCode.set(unitId, code);
    }
    return code;
  }

  // The lines of the preview: the cited lines with one line around them, at most five
  let previewLines = $state.raw<{ number: number; text: string; cited: boolean }[]>([]);
  $effect(() => {
    const ref = citeHover?.ref;
    previewLines = [];
    if (!ref || ref.startLine < 1) return;
    codeOf(ref).then((lines) => {
      if (!lines || citeHover?.ref !== ref) return;
      const { last } = citedRange(ref);
      const first = Math.max(1, ref.startLine - 1);
      const end = Math.min(lines.length, last + 1, first + 4);
      previewLines = lines.slice(first - 1, end).map((text, i) => ({
        number: first + i,
        text,
        cited: first + i >= ref.startLine && first + i <= last
      }));
    });
  });

  // Shows paths a tool returned: a single path as the path in the code, several ones as a graph next
  // to the code
  async function showToolPaths(toolPaths: NodePathsJSON) {
    if (toolPaths.paths.length === 1) {
      const ids = pathNodeIds(toolPaths)[0];
      const refs = await resolveNodes(ids);
      const path = ids.flatMap((id) => refs.get(id) ?? []);
      if (path.length < 2) return;
      focus.setPath(path);
      revealFromAgent(path[0].id);
      return;
    }
    const pathsGraph = await getPathsGraph(toolPaths).catch(() => null);
    if (!pathsGraph || pathsGraph.nodes.length === 0) return;
    if (!graph.open) graphByAgent = true;
    graph.showPaths(
      { description: toolPaths.description, kind: toolPaths.kind, count: toolPaths.paths.length },
      pathsGraph
    );
    // The pathsGraph is shown next to the code, at the end of the paths
    const end = pathsGraph.nodes.find((n) => n.id === pathsGraph.root);
    if (end) revealFromAgent(end.node.id);
  }

  // Shows a slice a tool computed in the graph panel, like a slice asked for in the code
  function showToolSlice(toolSlice: NodeSliceJSON) {
    if (!graph.open) graphByAgent = true;
    graph.show(
      toolSlice.start.nodeId,
      toolSlice.direction,
      toolSlice.hops,
      undefined,
      toolSlice.graph,
      toolSlice.interprocedural ? 'interprocedural' : 'intraprocedural'
    );
    revealFromAgent(toolSlice.start.nodeId);
  }

  // Shows what a tool call found as a path or a graph, if it found paths or a slice. Returns
  // whether it did
  function showToolGraph(result: ToolStepResult): boolean {
    if (result.slice) {
      showToolSlice(result.slice);
      return true;
    }
    if (result.paths) showToolPaths(result.paths);
    return !!result.paths;
  }

  // The steps of a block that found paths or a slice, which make up its evidence graph
  function graphSteps(block: TimelineBlock): EvidenceStep[] {
    return block.entries.flatMap((e): EvidenceStep[] => {
      if (!e.step) return [];
      const { slice, paths } = toolStepResult(e.message.toolResult);
      if (slice) return [{ step: e.step, slice }];
      return paths ? [{ step: e.step, paths }] : [];
    });
  }

  // Shows the evidence of a question as one graph next to the code: the paths and slices of all of
  // its steps, with the statements its answer cites marked
  async function showEvidence(b: number, reveal = true) {
    const block = conversation.timeline[b];
    if (!block) return;
    const steps = graphSteps(block);
    if (steps.length === 0) return;
    const citations = [
      ...new Set(
        block.entries.flatMap((e) =>
          e.message.contentType === 'text' ? extractCitations(e.message.content) : []
        )
      )
    ];
    const evidence = await getEvidenceGraph(steps, citations).catch(() => null);
    if (!evidence || evidence.graph.nodes.length === 0) return;
    // Do not auto-open the graph panel after an answer when there are no dependence edges to show
    // (manual clicks via reveal=true still open it).
    if (!reveal && evidence.graph.edges.length === 0) {
      if (graph.open && graph.evidence) graph.close();
      return;
    }
    if (!graph.open) graphByAgent = true;
    graph.showPaths(
      { description: 'the evidence of the answer', kind: 'evidence', count: steps.length },
      evidence.graph,
      {
        all: evidence.graph,
        path: evidencePath(evidence.graph, new Set(evidence.cited)),
        statementOf: evidence.statementOf
      }
    );
    const first = evidence.graph.nodes.find((n) => evidence.cited.includes(n.id));
    if (reveal && first) revealFromAgent(first.node.id);
  }

  // Once the agent has answered, the paths and slices its steps found are shown as one graph next
  // to the answer, without switching the file. A graph of an earlier answer closes if the new one
  // has none, so that it does not show something else than the answer. Without an open file, the
  // first place the answer cites is opened
  let wasLoading = false;
  $effect(() => {
    const loading = isLoading;
    if (wasLoading && !loading) {
      untrack(() => {
        conceptsRevision += 1;
        afterAnswer();
      });
    }
    wasLoading = loading;
  });

  function afterAnswer() {
    const last = conversation.timeline.length - 1;
    const block = conversation.timeline[last];
    if (!block) return;
    if (graphSteps(block).length > 0) showEvidence(last, false);
    else if (graph.open && graph.evidence) graph.close();
    if (!openedUnit) {
      const first = block.entries
        .flatMap((e) =>
          e.message.contentType === 'text' ? extractCitations(e.message.content) : []
        )
        .at(0);
      if (first) followCited(first);
    }
  }

  // The steps shown in the code and in the bar above it: the path or the agent's thread
  const sequence = $derived(focus.sequence(layers.visible.agent));

  // A new question with evidence, or choosing another one, turns to the agent's thread
  $effect(() => {
    void conversation.activeBlock;
    untrack(() => (focus.showing = 'thread'));
  });

  // Steps through the places the answer of a block cites, in the code and the bar above it
  function stepThrough(b: number) {
    conversation.chosenBlock = b;
    focus.showing = 'thread';
    if (!layers.visible.agent) layers.toggle('agent');
    goToThreadStep(0);
  }

  // The files with evidence of the active thread, marked in the file tree
  const threadUnits = $derived(
    new Set(
      layers.visible.agent
        ? focus.thread.flatMap((n) => (n.ref.translationUnitId ? [n.ref.translationUnitId] : []))
        : []
    )
  );

  // The step of the inspected node, if it belongs to the active thread
  const threadStepIndex = $derived(
    conversation.threadSteps.findIndex((s) => s.nodes.some((n) => n.id === focus.details?.node.id))
  );

  function goToThreadStep(index: number) {
    const step = conversation.threadSteps[index];
    if (step) followCited(step.nodes[0].id);
  }

  // The evidence of the active block, shown as numbered markers in the code
  $effect(() => {
    const evidence = conversation.blockEvidence[conversation.activeBlock];
    const nodes: ThreadNode[] = [];
    if (evidence) {
      for (const { step, ids } of evidence.steps) {
        for (const ref of conversation.stepNodes(ids)) nodes.push({ ref, step, claimed: false });
      }
      const answerStep = evidence.steps.length + 1;
      for (const ref of conversation.stepNodes(evidence.claimed)) {
        nodes.push({ ref, step: answerStep, claimed: true });
      }
    }
    focus.thread = nodes;
  });

  // The context column next to the code, with the inspector and the agent
  type ContextTab = 'inspector' | 'agent';
  const contextTabs: { id: ContextTab; label: string }[] = [
    { id: 'inspector', label: 'Inspector' },
    { id: 'agent', label: 'Agent' }
  ];
  let contextTab = $state<ContextTab>('agent');
  let contextCollapsed = $state(false);

  // Whether the questions to the agent below the inspector are collapsed, remembered per browser
  const askCollapsedKey = 'codyze-inspector-ask-collapsed';
  let askCollapsed = $state(readAskCollapsed());

  function readAskCollapsed(): boolean {
    try {
      return localStorage.getItem(askCollapsedKey) === 'true';
    } catch {
      return false;
    }
  }

  function setAskCollapsed(collapsed: boolean) {
    askCollapsed = collapsed;
    try {
      localStorage.setItem(askCollapsedKey, String(collapsed));
    } catch {
      // Storage is not available, e.g. in a private window
    }
  }
  // Whether the inspector shows a node that has not been seen because the agent tab stayed open
  let inspectorUnseen = $state(false);
  // The same while the column is collapsed. This is only shown on the collapsed strip and does not
  // mark the inspector tab after the column was opened again
  let collapsedUnseen = $state(false);
  let sidebarOpen = $state(true);

  // On a small display the navigation, the sidebar and the column next to the code make room for
  // the code, and can be opened again when needed
  collapseWhenNarrow(1400, () => (navigation.collapsed = true));
  collapseWhenNarrow(1200, () => (sidebarOpen = false));
  collapseWhenNarrow(1000, () => (contextCollapsed = true));

  // The views of the sidebar, switched in the activity bar
  type SidebarView = 'files' | 'outline' | 'findings';
  let sidebarView = $state<SidebarView>('files');
  const sidebarViews: { id: SidebarView; label: string; icon: string }[] = [
    {
      id: 'files',
      label: 'Files',
      icon: 'M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z'
    },
    {
      id: 'outline',
      label: 'Outline',
      icon: 'M8 6h12M8 12h12M8 18h12M4 6h.01M4 12h.01M4 18h.01'
    },
    {
      id: 'findings',
      label: 'Findings',
      icon: 'M12 3l9 16H3zM12 10v4M12 17h.01'
    }
  ];

  // Clicking the active view hides the sidebar
  function toggleSidebar(view: SidebarView) {
    if (sidebarOpen && sidebarView === view) {
      sidebarOpen = false;
    } else {
      sidebarView = view;
      sidebarOpen = true;
    }
  }

  // A file to reveal in the file tree, e.g. after clicking its path in the breadcrumb
  let treeReveal = $state<{ unitId: string; request: number } | null>(null);

  function revealInTree(unitId: string) {
    sidebarView = 'files';
    sidebarOpen = true;
    treeReveal = { unitId, request: (treeReveal?.request ?? 0) + 1 };
  }

  // The segments of the breadcrumb above the code: the folders and the file of the open unit
  const breadcrumbPath = $derived(
    openedUnit ? relativePath(selectedComponent, openedUnit).split('/') : []
  );

  // The first visible line of the open file
  let topLine = $state(1);

  // The function containing the inspected node in the open file, or the node if it is a function.
  // Without a selection in the file, it is the function at the top of what is visible
  const breadcrumbFunction = $derived.by((): NodeJSON | null => {
    const details = focus.details;
    if (details && details.node.translationUnitId === openedUnit?.id) {
      return (
        details.enclosingFunction ?? (details.node.type.includes('Function') ? details.node : null)
      );
    }
    const containing = (fileAnnotations?.functions ?? [])
      .map((f) => f.function)
      .filter((f) => f.startLine <= topLine && topLine <= f.endLine);
    return (
      containing.sort((a, b) => a.endLine - a.startLine - (b.endLine - b.startLine))[0] ?? null
    );
  });

  // The annotations of the open file, loaded by the code viewer and shown in the outline
  let fileAnnotations = $state.raw<FileOverview | null>(null);

  // The status of the calls of the open file by their node ID
  const callStatus = $derived(
    fileAnnotations ? new Map(fileAnnotations.calls.map((c) => [c.call.id, c.status])) : undefined
  );

  // Switches to the inspector after the user inspected a node, unless the agent is working: then
  // its tab stays open and the inspector tab is only marked
  function showInspector() {
    // A node the user inspects is the context of the next question again, also if the agent
    // revealed it before
    dismissedContextId = null;
    // While the graph is shown, the inspector does not open over it by itself
    if ((isLoading && contextTab === 'agent') || (columnOverGraph && contextCollapsed)) {
      markInspectorUnseen();
      return;
    }
    openTab('inspector');
  }

  function markInspectorUnseen() {
    if (contextCollapsed) collapsedUnseen = true;
    else inspectorUnseen = true;
  }

  function showAgent() {
    openTab('agent');
  }

  function openTab(tab: ContextTab) {
    contextTab = tab;
    contextCollapsed = false;
    collapsedUnseen = false;
  }

  $effect(() => {
    if (contextTab === 'inspector' && !contextCollapsed) inspectorUnseen = false;
  });

  // The width of the context column in px, resizable and remembered
  const contextWidthKey = 'codyze-agent-context-width';
  let contextWidth = $state(storedWidth(contextWidthKey, 280, 360));

  // Why the agent cannot be asked right now
  const askDisabledReason = $derived(
    isLoading ? 'The agent is still working' : !selectedModel ? 'No LLM provider configured' : null
  );
  // Incremented to open the input for the selected code, e.g. from the command palette
  let askRequest = $state(0);

  // The selected node is attached to questions as context, unless the user removed it
  let dismissedContextId = $state<string | null>(null);
  const contextNode = $derived(
    focus.details && focus.details.node.id !== dismissedContextId ? focus.details.node : null
  );

  function send() {
    showAgent();
    // The new question becomes the active thread
    conversation.chosenBlock = null;
    onSendMessage(
      contextNode ? describeNode(contextNode) : undefined,
      contextNode ? nodeLabel(contextNode) : undefined
    );
  }

  // The file tree shows the first component from the start, but no file is opened for the user
  $effect(() => {
    if (selectedComponentName || !analysisResult) return;
    selectedComponentName = analysisResult.components[0]?.name ?? null;
  });

  function ask(question: string) {
    onMessageChange(question);
    send();
  }
  // The nodes referenced by the suggestions, by ID. They can be nested anywhere in a translation
  // unit, so they are not necessarily part of astNodes
  let suggestionNodes = $state.raw<Map<string, NodeJSON>>(new Map());
  const tusWithSuggestions = $derived(
    new Set(
      [...suggestionNodes.values()].flatMap((n) =>
        n.translationUnitId ? [n.translationUnitId] : []
      )
    )
  );

  // The node IDs referenced by the suggestions. As a string, this only changes when the IDs change,
  // and not when a suggestion is accepted or rejected (which replaces the suggestion objects)
  const suggestionNodeIdsKey = $derived(
    [
      ...new Set(
        suggestions.flatMap((s) => [
          s.suggestion.nodeId,
          ...s.operations.map((o) => o.operation.nodeId)
        ])
      )
    ]
      .sort()
      .join(',')
  );

  // When suggestions arrive, load the referenced nodes to know their files and lines
  $effect(() => {
    const key = suggestionNodeIdsKey;
    if (!key || !analysisResult) {
      suggestionNodes = new Map();
      return;
    }
    loadSuggestionNodes(key);
  });

  async function loadSuggestionNodes(key: string) {
    const nodes = await resolveNodes(key.split(','));

    // Ignore the response if the suggestions changed in the meantime
    if (key !== suggestionNodeIdsKey) return;
    suggestionNodes = nodes;
  }

  // Show the first translation unit with suggestions when they arrive, unless the open one has some
  $effect(() => {
    if (tusWithSuggestions.size === 0 || !analysisResult) return;
    // Only react to new suggestions, not to the user opening another file
    const current = untrack(() => selectedTranslationUnit);
    if (current && tusWithSuggestions.has(current.id)) return;
    {
      for (const comp of analysisResult.components) {
        const tu = comp.translationUnits.find((tu) => tusWithSuggestions.has(tu.id));
        if (tu) {
          handleFileSelect(tu);
          return;
        }
      }
    }
  });
</script>

<!-- Questions about the inspected node, which put the question into the agent's input -->
{#snippet nodeActions(details: NodeDetailsJSON)}
  {#each nodeQuestions as q (q.label)}
    <Button
      variant="outline"
      disabled={isLoading || !selectedModel}
      title="Put this question into the agent's input"
      onclick={() => {
        showAgent();
        askAboutNode(details, q.question);
      }}
    >
      {q.label}
    </Button>
  {/each}
{/snippet}

{#snippet workingDot()}
  <span class="h-1.5 w-1.5 animate-pulse rounded-full bg-brand" title="The agent is working"></span>
{/snippet}

{#snippet unseenDot()}
  <span class="h-1.5 w-1.5 rounded-full bg-brand" title="A new node was inspected"></span>
{/snippet}

<svelte:window onkeydown={handleKeydown} />

<CommandPalette
  bind:query={paletteQuery}
  files={paletteFiles}
  recentIds={recentUnitIds}
  commands={paletteCommands}
  onOpenFile={(unit) => handleFileSelect(unit)}
/>

<div class="relative flex h-full min-h-0 bg-surface">
  <ActivityBar
    views={sidebarViews}
    active={sidebarOpen ? sidebarView : null}
    onToggle={toggleSidebar}
    onSettings={() => (settings.open = true)}
  />

  <!-- Sidebar -->
  {#if sidebarOpen && selectedComponent}
    <div class="flex min-h-0 w-56 shrink-0 flex-col border-r border-line">
      {#if sidebarView === 'files'}
        <FileTree
          component={selectedComponent}
          allComponents={analysisResult?.components}
          currentUnitId={selectedTranslationUnit?.id}
          onFileSelect={handleFileSelect}
          onComponentSelect={handleComponentSelect}
          conceptSuggestions={tusWithSuggestions}
          {conceptCounts}
          agentUnits={threadUnits}
          revealUnit={treeReveal}
          embedded
        />
      {:else if sidebarView === 'findings'}
        <FindingsView
          categories={analysisResult?.requirementCategories ?? []}
          findings={analysisResult?.findings ?? []}
          fileOf={findingFile}
          onOpen={openFinding}
          onAsk={askAboutRequirement}
        />
      {:else}
        <Outline
          annotations={openedUnit?.id === selectedTranslationUnit?.id ? fileAnnotations : null}
          fileName={selectedTranslationUnit?.name}
          selectionLine={focus.details?.node.translationUnitId === selectedTranslationUnit?.id
            ? focus.details?.node.startLine
            : undefined}
          onSelect={selectRef}
        />
      {/if}
    </div>
  {/if}

  <!-- Code: the main view -->
  <div class="flex min-h-0 min-w-[20rem] flex-1 flex-col">
    {#if tabs.tabs.length > 0}
      <EditorTabBar
        units={tabs.tabs}
        activeId={selectedTranslationUnit?.id}
        label={(unit) => tabLabel(unit, tabs.tabs)}
        onSelect={(unit) => handleFileSelect(unit)}
        onClose={closeTab}
      />
    {/if}
    <div class="flex min-h-0 flex-1">
      {#if !analysisResult}
        <div class="flex flex-1 flex-col items-center justify-center gap-2 text-sm text-ink-muted">
          <p>No project has been analysed yet.</p>
          <a href="/new-analysis" class="text-brand hover:underline">Start a new analysis</a>
        </div>
      {:else if selectedTranslationUnit && openedUnit?.id === selectedTranslationUnit.id}
        <CodeViewer
          translationUnit={openedUnit}
          componentName={selectedComponentName ?? undefined}
          selectedNodeId={selectedNode?.id}
          onNavigateToNode={handleNavigateToNode}
          {focus}
          bind:annotations={fileAnnotations}
          bind:topLine
          {scrollPositions}
          externalInspector
          lanes
          onInspect={showInspector}
          onAsk={askAboutSelection}
          {askDisabledReason}
          {askRequest}
          slice={graphSlice}
          {citedLines}
          citedFlash={citedFlash?.unitId === openedUnit.id ? citedFlash : null}
          findings={openFindings}
          onCodeContextMenu={openCodeMenu}
        >
          {#snippet layerActions()}
            {@const details = focus.details}
            <Button
              variant="outline"
              pressed={graph.open}
              disabled={!graph.open && !details}
              title={graph.open
                ? 'Close the dependence graph (Esc)'
                : details
                  ? `Show what affects the selected node in the dependence graph (${graph.graph})`
                  : 'Select a node first'}
              onclick={() =>
                graph.open ? graph.close() : details && graph.show(details.node.id, 'BACKWARD')}
            >
              Graph
            </Button>
          {/snippet}
          {#snippet codeOverlay()}
            {#if sequence && stepSequences.length > 0}
              <StepNavigator
                sequences={stepSequences}
                active={sequence}
                onSwitch={(id) => (focus.showing = id as 'path' | 'thread')}
              />
            {/if}
          {/snippet}
          {#snippet headerStart()}
            <CodeNavigation
              back={focus.history[focus.historyIndex - 1]}
              forward={focus.history[focus.historyIndex + 1]}
              onBack={goBack}
              onForward={goForward}
              componentName={selectedComponent?.name}
              path={breadcrumbPath}
              fn={breadcrumbFunction}
              onReveal={() => openedUnit && revealInTree(openedUnit.id)}
              onSelectFunction={selectRef}
            />
          {/snippet}
        </CodeViewer>
      {:else if selectedTranslationUnit}
        <div class="flex flex-1 items-center justify-center">
          <LoadingSpinner message="Loading {selectedTranslationUnit.name}..." />
        </div>
      {:else}
        <div class="flex flex-1 items-center justify-center text-ui text-ink-muted">
          No file is open. Open one in the file tree or with {modifierLabel()}P.
        </div>
      {/if}
    </div>
  </div>

  <!-- The dependence graph, which narrows the code -->
  {#if graph.open && openedUnit}
    <ResizeHandle
      bind:width={graphWidth}
      min={360}
      maxAtLeast={400}
      storageKey={graphWidthKey}
      label="Width of the dependence graph"
    />
    <div class="min-h-0 min-w-[18.75rem]" style:flex="0 1 {graphWidth}px">
      <GraphPanelView
        panel={graph}
        inspectedId={focus.details?.node.id ?? null}
        onInspect={selectRef}
        onSelectNode={selectGraphNode}
      />
    </div>
  {/if}

  <!-- Context column: inspector and agent. While the graph is shown, it is a strip, and opened from
  there it lies over the graph -->
  {#if contextCollapsed || columnOverGraph}
    <ContextStrip
      tabs={contextTabs}
      shown={columnOverGraph && !contextCollapsed ? contextTab : null}
      onOpen={openTab}
      onHide={() => (contextCollapsed = true)}
    >
      {#snippet badge(id)}
        {#if id === 'agent' && isLoading}
          {@render workingDot()}
        {:else if id === 'inspector' && (collapsedUnseen || inspectorUnseen)}
          {@render unseenDot()}
        {/if}
      {/snippet}
    </ContextStrip>
  {/if}
  {#if !contextCollapsed}
    {#if !columnOverGraph}
      <ResizeHandle
        bind:width={contextWidth}
        min={280}
        storageKey={contextWidthKey}
        label="Width of the inspector and the agent"
      />
    {/if}
    <div
      class="flex min-h-0 shrink-0 flex-col {columnOverGraph
        ? 'absolute top-0 right-9 bottom-0 z-30 border-l border-line bg-surface shadow-xl'
        : ''}"
      style:width="{contextWidth}px"
      transition:fly={{ x: 24, duration: columnOverGraph ? motion(150) : 0 }}
    >
      <PanelTabs
        label="Context"
        tabs={contextTabs}
        value={contextTab}
        onchange={(id) => openTab(id as ContextTab)}
      >
        {#snippet badge(id)}
          {#if id === 'agent' && isLoading}
            {@render workingDot()}
          {:else if id === 'inspector' && inspectorUnseen}
            {@render unseenDot()}
          {/if}
        {/snippet}
        {#snippet actions()}
          <IconButton label="Hide panel" onclick={() => (contextCollapsed = true)}>
            <Icon name="chevrons-right" />
          </IconButton>
        {/snippet}
      </PanelTabs>

      {#if contextTab === 'inspector'}
        <div
          class="min-h-0 flex-1 overflow-y-auto"
          role="tabpanel"
          id="panel-inspector"
          aria-labelledby="tab-inspector"
        >
          <NodeInspector
            details={focus.details}
            loading={focus.loading}
            error={focus.error}
            revealSection={focus.revealSection}
            callFilter={focus.callFilter}
            {callStatus}
            onClearCallFilter={() => (focus.callFilter = null)}
            onFollow={(chain, direction) => focus.follow(chain, direction)}
            onSelect={selectRef}
          />
        </div>
        {#if focus.details}
          <!-- The questions to the agent about the inspected node, always at hand below its details.
          They collapse to their title when the details need the room -->
          <div class="shrink-0 border-t border-line bg-surface px-3 py-2">
            <button
              type="button"
              class="flex w-full items-center gap-1.5 text-label font-semibold tracking-wider text-ink-muted uppercase hover:text-ink"
              aria-expanded={!askCollapsed}
              onclick={() => setAskCollapsed(!askCollapsed)}
            >
              <span class="text-brand" aria-hidden="true">✦</span>
              Ask the agent
              <Icon
                name="chevron-down"
                size={12}
                class="ml-auto transition-transform {askCollapsed ? '-rotate-90' : ''}"
              />
            </button>
            {#if !askCollapsed}
              <div class="mt-2 flex flex-wrap gap-1.5">{@render nodeActions(focus.details)}</div>
            {/if}
          </div>
        {/if}
      {:else if agentSession.mcpCapabilities === null}
        <!-- Without a configuration of the agent, its panel says what is missing -->
        <div
          class="min-h-0 flex-1 overflow-y-auto"
          role="tabpanel"
          id="panel-agent"
          aria-labelledby="tab-agent"
        >
          <NotConfigured />
        </div>
      {:else}
        <div
          class="flex min-h-0 flex-1 flex-col"
          role="tabpanel"
          id="panel-agent"
          aria-labelledby="tab-agent"
        >
          <AgentThread
            {conversation}
            {messages}
            {isLoading}
            {streamingContent}
            {activity}
            canAsk={!!selectedModel}
            bind:suggestions
            selectedId={focus.details?.node.id}
            onAsk={ask}
            onAskAgain={(question) => {
              conversation.chosenBlock = null;
              onMessageChange(question.content);
              onSendMessage(question.context, question.contextLabel);
            }}
            onReveal={revealFromAgent}
            onCite={openCitation}
            onCiteHover={hoverCitation}
            onApplySuggestions={handleApplyAndReload}
            onStepActivate={(b, result, nodes) => {
              conversation.chosenBlock = b;
              focus.showing = 'thread';
              if (!showToolGraph(result) && nodes[0]) revealFromAgent(nodes[0].id);
            }}
            onHighlightStep={(step) => (focus.highlightedStep = step)}
            hasGraph={(b) => graphSteps(conversation.timeline[b]).length > 0}
            onStepThrough={stepThrough}
            onShowGraph={(b) => {
              conversation.chosenBlock = b;
              focus.showing = 'thread';
              showEvidence(b);
            }}
            onShowQueryGraph={(slice, pathCount) => {
              if (!graph.open) graphByAgent = true;
              graph.showPaths(
                {
                  kind: 'dataflow',
                  description: 'CPG query result',
                  count: pathCount || 1
                },
                slice
              );
            }}
          />
        </div>

        <!-- Input -->
        <div class="shrink-0 border-t border-line px-3 pt-2 pb-2">
          {#if contextNode}
            <!-- The selected node, which is sent along with the question -->
            <div class="mb-1.5 flex">
              <Chip
                title="Sent as context: {describeNode(contextNode)}"
                removeLabel="Do not send the selected node as context"
                onremove={() => (dismissedContextId = contextNode.id)}
              >
                <Icon name="code" size={12} class="text-ink-muted" />
                <span class="min-w-0 truncate font-mono font-medium"
                  >{contextNode.name || contextNode.code}</span
                >
                {#if contextNode.fileName}
                  <span class="shrink-0 text-ink-muted"
                    >{fileName(contextNode.fileName)}:{contextNode.startLine}</span
                  >
                {/if}
              </Chip>
            </div>
          {/if}
          <!-- System 1 is experimental: an error in its bar must not take down the workspace -->
          <svelte:boundary onerror={(error) => console.error('System 1 action bar failed', error)}>
            <SystemOneActionBar
              query={currentMessage}
              disabled={!selectedModel || isLoading}
              agentRunning={isLoading}
              {conceptsRevision}
              onConceptsApplied={() => {
                conceptsRevision += 1;
                clearNodeDetailsCache();
                clearGraphCache();
                focus.invalidate();
              }}
              onRunPrompt={(prompt) => {
                if (isLoading || !selectedModel) return;
                onMessageChange(prompt);
                showAgent();
                send();
              }}
              onRevealNode={(nodeId) => revealFromAgent(nodeId)}
            />
            {#snippet failed(error, reset)}
              <p
                class="mb-2 flex items-center gap-2 rounded-md border border-bad-line bg-bad-soft px-2.5 py-1.5 text-label text-bad"
              >
                <span class="min-w-0 flex-1 truncate">
                  System 1 failed: {error instanceof Error ? error.message : String(error)}
                </span>
                <Button variant="ghost" onclick={reset}>Retry</Button>
              </p>
            {/snippet}
          </svelte:boundary>
          <MessageInput
            value={currentMessage}
            onSend={send}
            onValueChange={onMessageChange}
            placeholder={!selectedModel
              ? 'No LLM provider configured — check application.conf'
              : agentSession.mcpCapabilities?.prompts.length
                ? 'Ask about the code, or type / for a prompt'
                : 'Ask about the code'}
            disabled={!selectedModel}
            running={isLoading}
            {onStop}
            prompts={agentSession.mcpCapabilities?.prompts}
            onPromptSelect={(name, args) => {
              if (isLoading) return;
              showAgent();
              onPromptSelect?.(name, args);
            }}
            onNewChat={onReset}
          >
            {#snippet toolbar()}
              <SessionBar {models} {selectedModel} {onModelSelect} {contextUsage} />
            {/snippet}
          </MessageInput>
        </div>
      {/if}
    </div>
  {/if}
</div>

{#if codeMenu}
  <CodeContextMenu
    x={codeMenu.x}
    y={codeMenu.y}
    items={codeMenuItems}
    title="{codeMenu.details.node.type} {codeMenu.details.node.code}"
    onClose={() => (codeMenu = null)}
  />
{/if}

{#if citeHover}
  <CitationPreview ref={citeHover.ref} chip={citeHover.chip} lines={previewLines} />
{/if}
