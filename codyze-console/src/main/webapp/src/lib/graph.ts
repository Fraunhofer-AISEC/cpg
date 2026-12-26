import type {
  DependenceType,
  StatementDependenceJSON,
  StatementJSON,
  StatementGraphJSON,
  SliceCountsJSON,
  SliceDirection,
  DependenceGraph,
  SliceScope,
  NodePathsJSON
} from '$lib/types';
import { endpoints } from '$lib/api';

/**
 * Slices of the program dependence graph (PDG) of a function: the statements that affect a
 * statement, or that it affects, with their data and control dependences.
 */

/** The hop counts offered by the graph panel (matches the backend clamp `1..3`). */
export const HOP_OPTIONS = [1, 2, 3] as const;
export const MAX_HOPS = HOP_OPTIONS[HOP_OPTIONS.length - 1];

// Slices do not change during a session, except for added concepts, so requests are shared
const sliceCache = new Map<string, Promise<StatementGraphJSON | null>>();
const countsCache = new Map<string, Promise<SliceCountsJSON | null>>();

async function fetchJson<T>(url: string): Promise<T | null> {
  const res = await fetch(url);
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`Failed to load the dependence graph: ${res.statusText}`);
  return res.json();
}

/** The slice around the statement of a node in the given graph. */
export function getSlice(
  nodeId: string,
  graph: DependenceGraph,
  direction: SliceDirection,
  hops: number,
  scope: SliceScope = 'interprocedural'
): Promise<StatementGraphJSON | null> {
  const key = `${nodeId}/${graph}/${direction}/${hops}/${scope}`;
  let request = sliceCache.get(key);
  if (!request) {
    request = fetchJson<StatementGraphJSON>(
      endpoints.slice(nodeId, graph.toLowerCase() as 'pdg' | 'dfg' | 'cdg', {
        direction: direction === 'BACKWARD' ? 'backward' : 'forward',
        hops,
        scope
      })
    );
    request.catch(() => sliceCache.delete(key));
    sliceCache.set(key, request);
  }
  return request;
}

/** How many statements are in the slice of a node in each direction. */
export function getSliceCounts(nodeId: string, hops: number): Promise<SliceCountsJSON | null> {
  const key = `${nodeId}/${hops}`;
  let request = countsCache.get(key);
  if (!request) {
    request = fetchJson<SliceCountsJSON>(endpoints.sliceCounts(nodeId, { hops }));
    request.catch(() => countsCache.delete(key));
    countsCache.set(key, request);
  }
  return request;
}

export function clearGraphCache() {
  sliceCache.clear();
  countsCache.clear();
}

/** Identifies an edge of a slice. */
export function edgeKey(e: StatementDependenceJSON): string {
  return `${e.from}>${e.to}:${e.kind}:${e.label ?? ''}`;
}

/**
 * Adds the slice of one hop around a statement to the slice, e.g. to expand it at the border. The
 * statement has no further statements then, the new ones carry their own.
 */
export function mergeSlice(
  slice: StatementGraphJSON,
  extra: StatementGraphJSON,
  at: string
): StatementGraphJSON {
  const known = new Set(slice.nodes.map((n) => n.node.id));
  const depth = slice.nodes.find((n) => n.node.id === at)?.depth ?? 0;
  const edges = new Set(slice.edges.map(edgeKey));
  const addedNodes = extra.nodes
    .filter((n) => !known.has(n.node.id))
    .map((n) => ({ ...n, depth: depth + 1 }));
  const revealedStatements = addedNodes.filter((n) => n.kind !== 'STUB').length;
  return {
    ...slice,
    nodes: [
      ...slice.nodes.map((n) => (n.node.id === at ? { ...n, hiddenStatements: 0 } : n)),
      ...addedNodes
    ],
    edges: [...slice.edges, ...extra.edges.filter((e) => !edges.has(edgeKey(e)))],
    hiddenStatements:
      Math.max(0, slice.hiddenStatements - revealedStatements) + extra.hiddenStatements
  };
}

/** The place of a statement, e.g. `main.c:16`. */
export function locationOf(node: StatementJSON): string {
  if (node.node.startLine < 1) return 'outside the analysed code';
  return `${node.node.fileName ?? ''}:${node.node.startLine}`;
}

/**
 * The dependences of a statement in words, e.g. `Data ← lines 10, 12 (buf) · line 14 (len)`.
 * Lines of the file of the root are given by their number, others by their file.
 */
export function describeDependences(slice: StatementGraphJSON, id: string): string {
  const byId = new Map(slice.nodes.map((n) => [n.node.id, n]));
  const rootFile = byId.get(slice.root)?.node.fileName;
  const where = (n: StatementJSON) =>
    n.kind === 'STUB' || n.node.fileName !== rootFile
      ? locationOf(n)
      : n.node.startLine > 0
        ? `${n.node.startLine}`
        : '?';

  // Groups the statements by what the dependence is on, e.g. the variable
  const group = (edges: StatementDependenceJSON[], end: 'from' | 'to') => {
    const groups = new Map<string, string[]>();
    for (const edge of edges) {
      const node = byId.get(edge[end]);
      if (!node) continue;
      const label = edge.label ?? '';
      const lines = groups.get(label) ?? [];
      if (!lines.includes(where(node))) lines.push(where(node));
      groups.set(label, lines);
    }
    return [...groups].map(([label, lines]) => {
      const numbers = lines.every((l) => /^\d+$/.test(l));
      const text = `${numbers ? (lines.length === 1 ? 'line' : 'lines') : ''} ${lines.join(', ')}`;
      return `${text.trim()}${label ? ` (${label})` : ''}`;
    });
  };

  const parts: string[] = [];
  const kindLabels: Record<DependenceType, string> = {
    DATA: 'Data',
    CONTROL: 'Control'
  };
  for (const [kind, name] of Object.entries(kindLabels) as [DependenceType, string][]) {
    const incoming = group(
      slice.edges.filter((e) => e.kind === kind && e.to === id),
      'from'
    );
    const outgoing = group(
      slice.edges.filter((e) => e.kind === kind && e.from === id),
      'to'
    );
    if (incoming.length) parts.push(`${name} ← ${incoming.join(' · ')}`);
    if (outgoing.length) parts.push(`${name} → ${outgoing.join(' · ')}`);
  }
  return parts.join(' · ') || 'No dependences in this slice';
}

/**
 * The statements of the paths a tool found and the steps between them, in the format of a slice.
 * [paths] is the result of the tool as it returned it.
 */
export async function getPathsGraph(paths: NodePathsJSON): Promise<StatementGraphJSON> {
  const res = await fetch(endpoints.graphFromPaths, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(paths)
  });
  if (!res.ok) throw new Error(`Failed to load the paths: ${res.statusText}`);
  return res.json();
}
