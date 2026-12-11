import type { LLMConcept, OverlaySuggestionJSON } from '$lib/types';

/**
 * The endpoints of the backend of the console (see Router.kt) and the requests to them. Every path
 * is built here, with its parameters encoded, so that no component writes a URL of its own.
 */

const enc = encodeURIComponent;

/** The parts of a translation unit that have an endpoint of their own. */
export type TranslationUnitPart =
  'ast-nodes' | 'overlay-nodes' | 'functions' | 'calls' | 'overlays';

/** The query parameters of a slice of the program dependence graph. */
export interface SliceParams {
  direction?: 'backward' | 'forward';
  hops?: number;
  scope?: 'interprocedural' | 'intraprocedural';
}

function withQuery(path: string, params: Record<string, string | number | undefined>): string {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined) query.set(key, String(value));
  }
  const text = query.toString();
  return text ? `${path}?${text}` : path;
}

const component = (name: string) => `/api/components/${enc(name)}`;
const translationUnit = (componentName: string, unitId: string) =>
  `${component(componentName)}/translation-units/${enc(unitId)}`;
const node = (id: string) => `/api/nodes/${enc(id)}`;

export const endpoints = {
  analyses: '/api/analyses',
  rerunAnalysis: '/api/analyses/rerun',
  result: '/api/result',
  project: '/api/project',

  component,
  componentOverlays: (name: string) => `${component(name)}/overlays`,
  translationUnit,
  translationUnitPart: (componentName: string, unitId: string, part: TranslationUnitPart) =>
    `${translationUnit(componentName, unitId)}/${part}`,
  nodeAt: (
    componentName: string,
    unitId: string,
    position: { line: number; column: number; endLine?: number; endColumn?: number }
  ) => withQuery(`${translationUnit(componentName, unitId)}/node-at`, { ...position }),

  nodesBatch: '/api/nodes/batch',
  node,
  slice: (id: string, graph: 'pdg' | 'dfg' | 'cdg', params: SliceParams = {}) =>
    withQuery(`${node(id)}/${graph}`, { ...params }),
  sliceCounts: (id: string, params: Omit<SliceParams, 'direction'> = {}) =>
    withQuery(`${node(id)}/slice-counts`, { ...params }),
  diagnostics: '/api/diagnostics',
  evidenceGraph: '/api/graphs/evidence',
  pathsGraph: '/api/graphs/paths',

  concepts: '/api/concepts',
  conceptClasses: '/api/concepts/classes',
  conceptExport: '/api/concepts/export',

  requirement: (id: string) => `/api/requirements/${enc(id)}`,
  queryTree: (id: string) => `/api/query-trees/${enc(id)}`,
  queryTreesBatch: '/api/query-trees/batch',
  queryTreeParents: (id: string) => `/api/query-trees/${enc(id)}/parents`,
  queries: '/api/queries',

  chatSessions: '/api/chat/sessions',
  chatSession: (id: string) => `/api/chat/sessions/${enc(id)}`,
  chatMessages: (sessionId: string) => `/api/chat/sessions/${enc(sessionId)}/messages`,
  chatProviders: '/api/chat/providers',
  mcpCapabilities: '/api/chat/mcp/capabilities',
  mcpPrompt: (name: string) => `/api/chat/mcp/prompts/${enc(name)}`,
  mcpTool: (name: string) => `/api/chat/mcp/tools/${enc(name)}`,
  skills: '/api/chat/skills',

  systemOneStatus: '/api/system1/status',
  systemOneIntent: '/api/system1/intent',
  systemOneClasses: '/api/system1/classes',
  systemOneCatalog: '/api/system1/catalog',
  systemOneSuggest: '/api/system1/suggest'
};

/** An answer of the backend outside of 2xx, with the message of its `{"error": ...}` body. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

type Fetch = typeof fetch;

async function errorOf(response: Response): Promise<ApiError> {
  const body = await response.json().catch(() => null);
  const message =
    body && typeof body.error === 'string'
      ? body.error
      : `${response.status} ${response.statusText}`.trim();
  return new ApiError(response.status, message);
}

/**
 * Sends a request and reads its JSON answer.
 *
 * @param fetchFn The fetch to use, e.g. the one SvelteKit passes to a load function.
 * @throws ApiError if the backend answers with a status outside of 2xx.
 */
export async function requestJson<T>(
  url: string,
  init: RequestInit = {},
  fetchFn: Fetch = fetch
): Promise<T> {
  const response = await fetchFn(url, init);
  if (!response.ok) throw await errorOf(response);
  return (await response.json()) as T;
}

/** GETs the JSON at [url]. @throws ApiError if the backend answers with an error. */
export function getJson<T>(url: string, fetchFn: Fetch = fetch): Promise<T> {
  return requestJson<T>(url, {}, fetchFn);
}

/** POSTs [body] as JSON to [url] and reads the JSON answer. @throws ApiError on an error. */
export function postJson<T>(url: string, body: unknown, fetchFn: Fetch = fetch): Promise<T> {
  return requestJson<T>(
    url,
    { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) },
    fetchFn
  );
}

/** GETs the JSON at [url], or null if the backend answers with an error or cannot be reached. */
export async function getJsonOrNull<T>(url: string, fetchFn: Fetch = fetch): Promise<T | null> {
  try {
    return await getJson<T>(url, fetchFn);
  } catch {
    return null;
  }
}

/** The MCP tool that applies concept and operation classes of the ontology to nodes. */
export const APPLY_CONCEPTS_TOOL = 'cpg_apply_concepts';

/**
 * Applies the System One [suggestions] with [APPLY_CONCEPTS_TOOL], concepts before operations so
 * that every operation finds its concept. Returns the lines of the tool's report that are not a
 * success, e.g. an operation whose concept was not selected.
 */
export async function applyOverlays(
  suggestions: OverlaySuggestionJSON[],
  fetchFn: Fetch = fetch
): Promise<string[]> {
  const ordered = [
    ...suggestions.filter((s) => s.kind === 'concept'),
    ...suggestions.filter((s) => s.kind === 'operation')
  ];
  const assignments = ordered.map((s) => ({
    nodeId: s.nodeId,
    overlay: s.fqn,
    overlayType: s.kind,
    conceptNodeId: s.conceptNodeId ?? null,
    arguments: s.arguments.map((a) => ({ key: a.name, value: a.value }))
  }));
  const result = await postJson<unknown>(
    endpoints.mcpTool(APPLY_CONCEPTS_TOOL),
    { assignments },
    fetchFn
  );
  const report = typeof result === 'string' ? result : JSON.stringify(result);
  return report
    .split('\n')
    .slice(1)
    .filter((line) => line.trim() && !line.startsWith('Applied '));
}

export const ADD_LLM_CONCEPTS_TOOL = 'cpg_add_llm_concept_and_operations';

/**
 * Adds [concepts] (with their operations) to the CPG with [ADD_LLM_CONCEPTS_TOOL] and returns the
 * result of the tool. Used by the concept suggestions of the agent and of System One.
 */
export function applyConcepts(concepts: LLMConcept[], fetchFn: Fetch = fetch): Promise<unknown> {
  return postJson<unknown>(endpoints.mcpTool(ADD_LLM_CONCEPTS_TOOL), { concepts }, fetchFn);
}
