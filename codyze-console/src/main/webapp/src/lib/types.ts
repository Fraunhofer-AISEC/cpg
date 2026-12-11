import type { ConfidenceType } from '$lib/components/ui/ConfidencePill.svelte';
import type { GraphSlice } from './graph';

export interface AnalysisResultJSON {
  components: ComponentJSON[];
  totalNodes: number;
  sourceDir: string;
  includeDir: string;
  findings: FindingsJSON[];
  requirementCategories: RequirementsCategoryJSON[];
}

export interface AnalysisProjectJSON {
  name: string;
  sourceDir: string;
  includeDir: string | null;
  topLevel: string | null;
  projectCreatedAt: string;
  lastAnalyzedAt: string | null;
  requirementCategories: RequirementsCategoryJSON[];
}

export interface ComponentJSON {
  name: string;
  translationUnits: TranslationUnitJSON[];
  topLevel?: string;
}

export interface FindingsJSON {
  kind: string;
  path: string;
  component: string | null;
  translationUnit: string | null;
  rule: string | null;
  startLine: number;
  startColumn: number;
  endLine: number;
  endColumn: number;
}

export interface TranslationUnitJSON {
  id: string;
  name: string;
  path: string;
  /** Only set when a single translation unit is fetched, not in listings (e.g., `/api/result`) */
  code?: string;
  findings: FindingsJSON[];
}

/** A range of code: 1-based lines and columns, the end column is exclusive. */
export interface CodeRangeJSON {
  startLine: number;
  startColumn: number;
  endLine: number;
  endColumn: number;
}

export interface NodeJSON extends CodeRangeJSON {
  id: string;
  type: string;
  name: string;
  code: string;
  fileName?: string;
  astChildren: NodeJSON[];
  prevDFG: EdgeJSON[];
  nextDFG: EdgeJSON[];
  translationUnitId?: string;
  componentName?: string;
  /** Whether the node was inferred by the analysis instead of being parsed from source code */
  isInferred?: boolean;
  /** Whether the node is not written in the source code, e.g. an implicit cast */
  isImplicit?: boolean;
  /** For a node with a type: the name of its type */
  typeName?: string | null;
  /** `Concept` or `Operation` if the node is one of them, which it is named after its class */
  overlayKind?: 'Concept' | 'Operation' | null;
}

export interface EdgeJSON {
  id: string;
  label: string;
  start: string;
  end: string;
}

/** A node that is related to the node it was listed for, e.g. a neighbour in the dataflow. */
export interface RelatedNodeJSON {
  node: NodeJSON;
  /** How the node relates to the listed node, e.g. the granularity of a dataflow */
  label: string | null;
}

/** A range of code selected by the user, e.g. to ask the agent about it. */
export interface CodeSelection extends CodeRangeJSON {
  unitId: string;
  /** The name of the file */
  fileName: string;
  text: string;
  /** The innermost node containing the whole selection, if there is one */
  node: NodeJSON | null;
}

/** How much a diagnostic matters, see `DiagnosticSeverity`. */
export type DiagnosticSeverity = 'WARNING' | 'INFO';

/** What a diagnostic is about. */
export type DiagnosticKind = 'UNRESOLVED_CALL' | 'ANALYSIS_PROBLEM' | 'EXTERNAL_CODE';

/**
 * A place where the analysis is incomplete or uncertain, or where it ends, that some evidence of
 * the agent relies on.
 */
export interface EvidenceDiagnosticJSON {
  kind: DiagnosticKind;
  severity: DiagnosticSeverity;
  /** The node with the diagnostic, e.g. the unresolved call */
  location: NodeJSON;
  /** What the evidence relies on, phrased to follow "relies on" */
  reason: string;
  /** The IDs of the evidence nodes that rely on [location] */
  evidence: string[];
}

/** A function together with its key figures, see `.../translation-unit/{id}/functions`. */
export interface FunctionCallStatsJSON {
  function: NodeJSON;
  callers: number;
  callees: number;
  externalCalls: number;
  unresolvedCalls: number;
}

/** How well the analysis knows the target of a call. */
export type CallStatus = 'RESOLVED' | 'EXTERNAL' | 'UNRESOLVED';

/** A call and how well the analysis knows its target, see `.../translation-unit/{id}/calls`. */
export interface CallSiteJSON {
  call: NodeJSON;
  /** The expression naming the target (e.g. `fopen` in `fopen(path, "r")`), if it has a location */
  callee?: NodeJSON;
  status: CallStatus;
}

/** A concept or operation, see `.../translation-unit/{id}/overlays`. */
export interface OverlayJSON {
  overlay: NodeJSON;
  underlyingNode?: NodeJSON;
  /** For an operation: the concept it belongs to */
  concept?: NodeJSON;
}

/** Everything the backend knows about a single node, see `GET /api/nodes/{id}`. */
export interface NodeDetailsJSON {
  node: NodeJSON;
  enclosingFunction?: NodeJSON;
  overlays: OverlayJSON[];
  callTargets: NodeJSON[];
  callers: NodeJSON[];
  callees: NodeJSON[];
  dataflowFrom: RelatedNodeJSON[];
  dataflowTo: RelatedNodeJSON[];
  warnings: string[];
  /** The number of nodes of each list before the backend limited it */
  callTargetCount: number;
  callerCount: number;
  calleeCount: number;
  dataflowFromCount: number;
  dataflowToCount: number;
}

/** A compact reference to a node in the results of the MCP tools (`NodeInfo` in the backend). */
export interface NodeInfoJSON {
  nodeId: string;
  name: string;
  code?: string | null;
  type?: string | null;
  fileName?: string | null;
  startLine?: number | null;
  endLine?: number | null;
}

/**
 * Paths through the graph that a tool found (`NodePaths` in the backend), each in the direction of
 * the flow, e.g. the dataflows to a node.
 */
export interface NodePathsJSON {
  /** What the paths follow, e.g. `dataflow` */
  kind: string;
  /** What the paths show, e.g. "where the value of `key` comes from" */
  description: string;
  start: NodeInfoJSON;
  paths: NodeInfoJSON[][];
  /** Whether paths are missing because of the limits of the search */
  truncated: boolean;
}

/**
 * A slice of the program dependence graph a tool computed (see NodeSlice in the backend), with the
 * parameters to show it in the graph panel
 */
export interface NodeSliceJSON {
  kind: 'slice';
  /** What the slice shows, e.g. "what affects `x`" */
  description: string;
  start: NodeInfoJSON;
  graph: 'PDG' | 'DFG' | 'CDG';
  direction: 'BACKWARD' | 'FORWARD';
  hops: number;
  interprocedural: boolean;
  statements: { nodeId: string }[];
  truncated: boolean;
}

// MCP capabilities
export interface McpToolInfo {
  name: string;
  description?: string;
  inputSchema?: {
    properties?: Record<string, unknown>;
    required?: string[];
  };
}

export interface McpPromptArgument {
  name: string;
  description?: string;
  required?: boolean;
}

export interface McpPromptInfo {
  name: string;
  description?: string;
  arguments?: McpPromptArgument[];
}

export interface McpResourceInfo {
  uri: string;
  name?: string;
  description?: string;
  mimeType?: string;
}

export interface McpCapabilities {
  serverName: string;
  serverVersion: string;
  tools: McpToolInfo[];
  prompts: McpPromptInfo[];
  resources: McpResourceInfo[];
}

export interface SkillInfo {
  name: string;
  description: string;
  location: string;
  license?: string | null;
  compatibility?: string | null;
  metadata?: Record<string, string>;
  allowedTools?: string | null;
}

// AI Agent / Chat interfaces
export interface LlmProviderWithModels {
  name: string;
  models: string[];
}

export interface Model {
  client: string;
  model: string;
}

export interface LLMMessage {
  role: 'user' | 'assistant' | 'system';
  content: string;
}

export interface ToolResult {
  toolName?: string;
  /** The arguments the model called the tool with */
  args?: Record<string, unknown>;
  content: unknown;
  isError?: boolean;
  /** The response of the model that called the tool, counted from 1, if it is known */
  round?: number;
}

/** A part of the context window of the model, e.g. the tool definitions, with its tokens. */
export interface ContextCategoryJSON {
  name: string;
  tokens: number;
}

/**
 * How full the context window of the model was in its latest request, split into its parts. The
 * split is estimated; the total is the one the provider reported, unless `estimated`.
 */
export interface ContextUsageJSON {
  usedTokens: number;
  windowTokens: number;
  estimated: boolean;
  categories: ContextCategoryJSON[];
}

/** A tool call of the agent that is running, before its result is known. */
export interface ToolActivity {
  toolName: string;
  args: Record<string, unknown>;
  round?: number;
}

export interface ChatMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  /**
   * What an assistant message is: its answer, the result of a tool call, what the model wrote
   * before a tool call (e.g. what it is about to do), or an error that ended the run
   */
  contentType?: 'text' | 'tool-result' | 'narration' | 'error';
  toolResult?: ToolResult;
  reasoning?: string;
  /** For user messages: the selected code the question refers to, which is sent along with it */
  context?: string;
  /** A short name of the context, e.g. `log_debug main.c:10`, shown with the question */
  contextLabel?: string;
  timestamp: Date;
}

export interface ConceptInfo {
  conceptName: string;
  constructorInfo: ConstructorInfo[];
}

// LLM Concept
export interface LLMProperty {
  name: string;
  type: string;
  description?: string;
  value: string;
}

export interface LLMOperation {
  name: string;
  description: string;
  nodeId: string;
  properties: LLMProperty[];
  /** Free-text notes of the model about this operation, e.g. its reasoning */
  notes?: string | null;
}

export interface LLMConcept {
  name: string;
  description: string;
  nodeId: string;
  properties: LLMProperty[];
  operations: LLMOperation[];
  /** Free-text notes of the model about this concept, e.g. its reasoning */
  notes?: string | null;
}

export type SuggestionItemStatus = 'pending' | 'accepted' | 'rejected';

export interface OperationSuggestionItem {
  operation: LLMOperation;
  status: SuggestionItemStatus;
}

export interface ConceptSuggestionItem {
  suggestion: LLMConcept;
  status: SuggestionItemStatus;
  operations: OperationSuggestionItem[];
}

export interface RequirementsCategoryJSON {
  id: string;
  name: string;
  description: string;
  requirements: RequirementJSON[];
}

export interface RequirementJSON {
  id: string;
  name: string;
  description: string;
  status: string;
  categoryId: string;
  queryTree?: QueryTreeJSON;
}

export interface CallerInfoJSON {
  className: string;
  methodName: string;
  fileName: string;
  lineNumber: number;
}

export interface AssumptionJSON {
  id: string;
  assumptionType: string;
  message: string;
  status: string;
  nodeId?: string;
  node?: NodeJSON; // Full node information when available
  edgeLabel?: string;
  assumptionScopeId?: string;
}

export interface QueryTreeJSON {
  id: string;
  value?: string;
  nodeValues?: NodeJSON[];
  confidence: ConfidenceType;
  stringRepresentation: string;
  operator: string;
  queryTreeType: string;
  childrenIds: string[];
  childrenWithAssumptionIds: Record<string, string[]>;
  hasChildren: boolean;
  nodeId?: string;
  node?: NodeJSON;
  callerInfo?: CallerInfoJSON;
  assumptions: AssumptionJSON[];
}

export interface QueryTreeWithParentsJSON {
  queryTree: QueryTreeJSON;
  parentIds: string[];
}

export interface ConstructorInfo {
  argumentName: string;
  argumentType: string;
  isOptional: boolean;
}

// QueryTree status determination and styling
export type QueryTreeStatus =
  'FULFILLED' | 'NOT_FULFILLED' | 'REJECTED' | 'UNDECIDED' | 'NOT_YET_EVALUATED' | 'NON_BOOLEAN';

export interface QueryTreeStatusConfig {
  bgColor: string;
  textColor: string;
  badgeColor: string;
  borderColor: string;
  icon: string;
}

export const queryTreeStatusConfigs: Record<QueryTreeStatus, QueryTreeStatusConfig> = {
  FULFILLED: {
    bgColor: 'bg-ok-soft',
    textColor: 'text-ok',
    badgeColor: 'bg-ok-soft text-ok',
    borderColor: 'border-ok-line',
    icon: '✓'
  },
  NOT_FULFILLED: {
    bgColor: 'bg-bad-soft',
    textColor: 'text-bad',
    badgeColor: 'bg-bad-soft text-bad-strong',
    borderColor: 'border-bad-line',
    icon: '✕'
  },
  REJECTED: {
    bgColor: 'bg-sunken',
    textColor: 'text-ink-muted',
    badgeColor: 'bg-sunken text-ink-muted',
    borderColor: 'border-line-strong',
    icon: '⚠'
  },
  UNDECIDED: {
    bgColor: 'bg-warn-soft',
    textColor: 'text-warn',
    badgeColor: 'bg-warn-soft text-warn',
    borderColor: 'border-warn-line',
    icon: '?'
  },
  NOT_YET_EVALUATED: {
    bgColor: 'bg-canvas',
    textColor: 'text-ink-soft',
    badgeColor: 'bg-sunken text-ink',
    borderColor: 'border-line',
    icon: '⏳'
  },
  NON_BOOLEAN: {
    bgColor: 'bg-canvas',
    textColor: 'text-ink-soft',
    badgeColor: 'bg-sunken text-ink',
    borderColor: 'border-line',
    icon: '•'
  }
};

/**
 * Determines the status of a QueryTree based on its value and confidence.
 * Uses the same logic as backend RequirementBuilder.toJSON()
 */
export function getQueryTreeStatus(queryTree: QueryTreeJSON): QueryTreeStatus {
  // First check confidence - this takes priority over value/nodeValues
  if (queryTree.confidence === 'RejectedResult') {
    return 'REJECTED';
  }

  if (queryTree.confidence === 'UndecidedResult') {
    return 'UNDECIDED';
  }

  // Handle cases where we have nodeValues instead of a string value
  if (queryTree.nodeValues) {
    return 'NON_BOOLEAN';
  }

  // Handle non-boolean values
  if (queryTree.value !== 'true' && queryTree.value !== 'false') {
    return 'NON_BOOLEAN';
  }

  // For AcceptedResult, check the actual boolean value
  if (queryTree.confidence === 'AcceptedResult') {
    return queryTree.value === 'true' ? 'FULFILLED' : 'NOT_FULFILLED';
  }

  return 'UNDECIDED';
}

/**
 * Gets the styling configuration for a QueryTree based on its status
 */
export function getQueryTreeStatusConfig(queryTree: QueryTreeJSON): QueryTreeStatusConfig {
  const status = getQueryTreeStatus(queryTree);
  return queryTreeStatusConfigs[status];
}

/**
 * Generates a navigation URL to jump to a specific node location in the source code viewer.
 */
export function getNodeLocation(
  node: NodeJSON,
  referrer?: string,
  queryTreeNodeId?: string
): string | null {
  if (!node.componentName || !node.translationUnitId || node.startLine < 0) {
    return null;
  }

  let baseUrl = `/components/${encodeURIComponent(node.componentName)}/translation-unit/${node.translationUnitId}?line=${node.startLine}`;

  if (referrer) {
    baseUrl += `&referrer=${encodeURIComponent(referrer)}`;
  }

  if (queryTreeNodeId) {
    baseUrl += `&queryTreeNodeId=${encodeURIComponent(queryTreeNodeId)}`;
  }

  return baseUrl;
}

/** In which direction the program dependence graph is followed from a node (`SliceDirection`). */
export type SliceDirection = 'BACKWARD' | 'FORWARD';

/** The kind of a dependence (`DependenceType` of the CPG). */
export type DependenceType = 'DATA' | 'CONTROL';

export type StatementKind = 'STATEMENT' | 'BRANCH' | 'STUB';

/**
 * A statement of a graph of statements (`StatementJSON`): the nodes of a slice grouped by the
 * statement that contains them. Its ID, code and start line are those of `node`.
 */
export interface StatementJSON {
  kind: StatementKind;
  node: NodeJSON;
  /** The last line of the statement; for an if or a loop the last line of its header */
  endLine: number;
  /** The hops from the root of the slice */
  depth: number;
  /** The statements further away that are not part of the slice, to offer expanding it */
  more: number;
  concept: boolean;
  unresolved: boolean;
  /** A call to code that is not analysed; for a stub: the code is not part of the analysis */
  external: boolean;
  warning: boolean;
}

/** A dependence between two statements, by the IDs of their nodes (`StatementDependenceJSON`). */
export interface StatementDependenceJSON {
  from: string;
  to: string;
  kind: DependenceType;
  /** The variable of a data dependence, or `true`/`false` for a control dependence */
  label: string | null;
  /** The node of the `from` statement the dependence starts at, if it is not the statement itself */
  fromPart?: NodeJSON | null;
  /** The node of the `to` statement the dependence ends at, if it is not the statement itself */
  toPart?: NodeJSON | null;
}

/** The graph of statements of a slice (`StatementGraphJSON`). */
export interface StatementGraphJSON {
  /** The ID of the node of the statement the slice starts from */
  root: string;
  direction: SliceDirection;
  hops: number;
  function: NodeJSON | null;
  nodes: StatementJSON[];
  edges: StatementDependenceJSON[];
  /** The number of distinct statements one hop further away that are not shown */
  more: number;
  truncated: boolean;
}

/** How many statements around a statement are affected by it or affect it. */
export interface SliceCountsJSON {
  backward: number;
  forward: number;
}

// System One decision model (see `SystemOneService` in cpg-ai)
export interface SystemOneStatusJSON {
  configured: boolean;
  model?: string | null;
}

/** What a question wants, decided while the user types (see `SystemOneIntentResponseJSON`). */
export interface SystemOneIntentResponseJSON {
  model: string;
  latencyMs: number;
  intent?: 'QUERY_OR_CHECK' | 'TAG_CONCEPTS' | 'EXPLAIN_CODE' | null;
  intentProbability: number;
  /** Whether to offer actions at all (not for a plain explanation of code). */
  offerActions: boolean;
  /** Whether the question asks about code by its meaning, so the classes are ranked right away. */
  rankClasses: boolean;
  /** The prompt for the agent to generate a query. */
  queryPrompt: string;
}

/** A concept or operation class of the ontology (see `OntologyClassJSON`). */
export interface OntologyClassJSON {
  name: string;
  fqn: string;
  kind: 'concept' | 'operation';
  domain: string;
  description?: string | null;
}

/** A class a question needs according to System One (see `RankedClassJSON`). */
export interface RankedClassJSON {
  ontologyClass: OntologyClassJSON;
  /** The probability System One gave the class among all classes of the ontology. */
  probability: number;
  /** How many concepts or operations of this class are already in the CPG. */
  inCpg: number;
  preselected: boolean;
}

export interface SystemOneClassesResponseJSON {
  model: string;
  latencyMs: number;
  classes: RankedClassJSON[];
}

/** A constructor argument of a suggested concept or operation (see `SuggestedArgumentJSON`). */
export interface SuggestedArgumentJSON {
  name: string;
  /** The value as `cpg_apply_concepts` expects it: a node ID, comma-separated IDs or a name. */
  value: string;
  /** The value for the user, e.g. the code of the node. */
  label: string;
}

/** An ontology concept or operation System One suggests for a node (see `OverlaySuggestionJSON`). */
export interface OverlaySuggestionJSON {
  id: string;
  kind: 'concept' | 'operation';
  className: string;
  fqn: string;
  domain: string;
  description?: string | null;
  nodeId: string;
  fileName?: string | null;
  startLine?: number | null;
  code?: string | null;
  /** The probability System One gave the class, `null` if the graph derived it. */
  confidence?: number | null;
  source: 'system1' | 'auto';
  /** Whether the suggestion is selected from the start. */
  preselected?: boolean;
  /** For operations: the node ID of the concept it belongs to. */
  conceptNodeId?: string | null;
  /** For operations: the id of the suggested concept it belongs to, if it is a new one. */
  conceptSuggestionId?: string | null;
  arguments: SuggestedArgumentJSON[];
  reason?: string | null;
}

export interface SystemOneSuggestResponseJSON {
  model: string;
  latencyMs: number;
  /** The number of questions System One answered. */
  questions: number;
  /** The number of nodes System One classified. */
  classifiedNodes: number;
  /** The number of nodes that were not classified because of the limit of questions. */
  skippedNodes: number;
  /** The simple names of the classes the nodes were classified into. */
  classes: string[];
  suggestions: OverlaySuggestionJSON[];
}

/** The outcome of `cpg_validate_query` (see `QueryValidationStatus` in cpg-ai). */
export type QueryValidationStatus =
  'passed' | 'empty' | 'no_value' | 'compiled' | 'compile_error' | 'runtime_error' | 'timeout';

/** The result of `cpg_validate_query`. */
export interface QueryValidationJSON {
  status: QueryValidationStatus;
  message: string;
  preview?: string | null;
}

/** A CPG node surfaced by an executed query, with file/line metadata for direct navigation. */
export interface QueryResultNodeJSON {
  nodeId: string;
  name: string;
  type: string;
  fileName?: string | null;
  startLine?: number | null;
  code?: string | null;
  passed?: boolean | null;
  detail?: string | null;
}

/** Structured result of `POST /api/queries`. */
export interface ExecuteQueryResponseJSON {
  result: string;
  verdict?: 'pass' | 'fail' | 'findings' | 'info' | 'error' | string;
  summary?: string;
  nodes?: QueryResultNodeJSON[];
  graph?: GraphSlice | null;
  pathCount?: number;
}
