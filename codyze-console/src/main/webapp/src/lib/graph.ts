import type {
  StatementDependenceJSON,
  StatementJSON,
  StatementGraphJSON,
  SliceCountsJSON,
  SliceDirection,
  DependenceGraph,
  SliceScope,
  NodePathsJSON,
  NodeSliceJSON
} from '$lib/types';
import { ApiError, endpoints, getJson, postJson } from '$lib/api';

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

// A node that does not exist has no slice; other errors are thrown
async function fetchJson<T>(url: string): Promise<T | null> {
  try {
    return await getJson<T>(url);
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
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
        direction: direction.toLowerCase() as 'backward' | 'forward',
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
export function getSliceCounts(
  nodeId: string,
  hops: number,
  scope: SliceScope = 'interprocedural'
): Promise<SliceCountsJSON | null> {
  const key = `${nodeId}/${hops}/${scope}`;
  let request = countsCache.get(key);
  if (!request) {
    request = fetchJson<SliceCountsJSON>(endpoints.sliceCounts(nodeId, { hops, scope }));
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
  const revealedStatements = addedNodes.filter(
    (n) => n.kind !== 'STUB' && n.kind !== 'OVERLAY'
  ).length;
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

/** A dependence of a statement, grouped by what it is on, e.g. the variable `buf`. */
export interface DependenceGroup {
  kind: 'DATA' | 'CONTROL';
  /** The variable of data dependences, or `true`/`false` of control dependences */
  label: string | null;
  /** The statements at the other end, with where they are, e.g. `L12` or `crypto.c:3` */
  statements: { node: StatementJSON; place: string }[];
}

/**
 * The dependences of a statement in the slice: where it comes from (`from`) and what depends on it
 * (`to`), each grouped by what it is on. Lines of the file of the root are given by their number,
 * others with their file.
 */
export function dependencesOf(
  slice: StatementGraphJSON,
  id: string
): { from: DependenceGroup[]; to: DependenceGroup[] } {
  const byId = new Map(slice.nodes.map((n) => [n.node.id, n]));
  const rootFile = byId.get(slice.root)?.node.fileName;
  const place = (n: StatementJSON) =>
    n.kind === 'STUB' || n.node.fileName !== rootFile
      ? locationOf(n)
      : n.node.startLine > 0
        ? `L${n.node.startLine}`
        : '?';

  const group = (edges: StatementDependenceJSON[], end: 'from' | 'to') => {
    const groups = new Map<string, DependenceGroup>();
    for (const edge of edges) {
      if (edge.kind === 'OVERLAY') continue;
      const node = byId.get(edge[end]);
      if (!node) continue;
      const key = `${edge.kind}:${edge.label ?? ''}`;
      const entry = groups.get(key) ?? { kind: edge.kind, label: edge.label, statements: [] };
      if (!entry.statements.some((s) => s.node.node.id === node.node.id)) {
        entry.statements.push({ node, place: place(node) });
      }
      groups.set(key, entry);
    }
    // Data before control
    return [...groups.values()].sort((a, b) =>
      a.kind === b.kind ? 0 : a.kind === 'DATA' ? -1 : 1
    );
  };

  return {
    from: group(
      slice.edges.filter((e) => e.to === id),
      'from'
    ),
    to: group(
      slice.edges.filter((e) => e.from === id),
      'to'
    )
  };
}

/**
 * The evidence of a question to the agent as one graph: the paths and slices of its steps, which
 * steps found each statement, and the statements of the nodes its answer cites.
 */
export interface EvidenceGraph {
  graph: StatementGraphJSON;
  /** The steps that found each statement, by the ID of the statement */
  steps: Record<string, number[]>;
  /** The statements of the nodes the answer cites */
  cited: string[];
  /** The statement of each node the answer cites, by the ID of the node */
  statementOf: Record<string, string>;
}

/**
 * The statements of a graph the agent's answer leads along: the cited statements and those between
 * them, i.e. that a cited statement leads to and that lead to a cited statement. `null` if fewer
 * than two cited statements are part of the graph.
 */
export function evidencePath(graph: StatementGraphJSON, cited: Set<string>): Set<string> | null {
  const start = [...cited].filter((id) => graph.nodes.some((n) => n.node.id === id));
  if (start.length < 2) return null;
  const dependences = graph.edges.filter((e) => e.kind !== 'OVERLAY');
  const reach = (forward: boolean) => {
    const reached = new Set(start);
    const queue = [...start];
    while (queue.length > 0) {
      const id = queue.pop()!;
      for (const e of dependences) {
        const [from, to] = forward ? [e.from, e.to] : [e.to, e.from];
        if (from === id && !reached.has(to)) {
          reached.add(to);
          queue.push(to);
        }
      }
    }
    return reached;
  };
  const after = reach(true);
  const before = reach(false);
  return new Set([...after].filter((id) => before.has(id)));
}

/**
 * The part of a graph on the path of the agent's answer (see [evidencePath]), with the overlays of
 * its statements.
 */
export function onPath(graph: StatementGraphJSON, path: Set<string>): StatementGraphJSON {
  const keep = new Set(path);
  for (const e of graph.edges) {
    if (e.kind === 'OVERLAY' && keep.has(e.from)) keep.add(e.to);
  }
  return {
    ...graph,
    root: keep.has(graph.root) ? graph.root : [...path][0],
    nodes: graph.nodes.filter((n) => keep.has(n.node.id)),
    edges: graph.edges.filter((e) => keep.has(e.from) && keep.has(e.to))
  };
}

/** A step of the agent that found paths or a slice, with the result as the tool returned it. */
export interface EvidenceStep {
  step: number;
  paths?: NodePathsJSON;
  slice?: NodeSliceJSON;
}

/** The evidence graph of the steps of a question and the nodes cited in its answer. */
export async function getEvidenceGraph(
  steps: EvidenceStep[],
  cited: string[]
): Promise<EvidenceGraph> {
  return postJson<EvidenceGraph>(endpoints.evidenceGraph, { steps, cited });
}

/**
 * The statements of the paths a tool found and the steps between them, in the format of a slice.
 * [paths] is the result of the tool as it returned it.
 */
export async function getPathsGraph(paths: NodePathsJSON): Promise<StatementGraphJSON> {
  return postJson<StatementGraphJSON>(endpoints.pathsGraph, paths);
}
