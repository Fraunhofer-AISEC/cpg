import { getSlice, mergeSlice, onPath } from '$lib/graph';
import type {
  DependenceGraph,
  SliceScope,
  SliceDirection,
  StatementJSON,
  StatementGraphJSON
} from '$lib/types';
import type { NodePathsJSON } from '$lib/types';

/** A view of the panel that can be returned to, e.g. before the slice was re-rooted. */
interface GraphView {
  nodeId: string;
  graph: DependenceGraph;
  scope: SliceScope;
  direction: SliceDirection;
  hops: number;
  selectedId: string | null;
}

/**
 * Paths a tool found that the panel shows instead of a slice: what they follow and show, as the
 * tool returned it, and how many there are.
 */
export interface GraphPaths extends Pick<NodePathsJSON, 'kind' | 'description'> {
  count: number;
}

/** The statements of the agent's evidence and the path its answer leads along. */
export interface GraphEvidence {
  /** All statements the steps of the agent found */
  all: StatementGraphJSON;
  /** The statements the answer leads along (see [evidencePath]), if it cites enough of them */
  path: Set<string> | null;
  /** The statement of each node the answer cites, by the ID of the node */
  statementOf: Record<string, string>;
}

/**
 * The state of the graph panel: which slice is shown, what is selected in it and where to go back
 * to. The slice is loaded from the backend whenever its root, graph, direction or hops change. Instead of
 * a slice, the panel can show the statements of paths (see [showPaths]), which do not change with
 * the hops or the inspected node.
 */
export class GraphPanel {
  open = $state(false);
  /** The paths shown instead of a slice, or null while a slice is shown */
  paths = $state.raw<GraphPaths | null>(null);
  /** The agent's evidence about the statements of the paths, if they are its evidence graph */
  evidence = $state.raw<GraphEvidence | null>(null);
  /** Whether all statements of the evidence are shown, not only the path of the answer */
  evidenceAll = $state(false);
  /** Which dependences the slice follows */
  graph = $state<DependenceGraph>('PDG');
  /** Whether the slice follows dependences into other functions */
  scope = $state<SliceScope>('interprocedural');
  direction = $state<SliceDirection>('BACKWARD');
  hops = $state(2);
  slice = $state.raw<StatementGraphJSON | null>(null);
  selectedId = $state<string | null>(null);
  /** The statement under the mouse, in the graph or in the code */
  hoveredId = $state<string | null>(null);
  loading = $state(false);
  error = $state<string | null>(null);
  /** Whether the slice stays when another node is inspected, instead of following it */
  pinned = $state(false);
  /** Whether the concepts and operations of the statements are nodes of their own */
  showOverlays = $state(false);
  history = $state.raw<GraphView[]>([]);

  /** The slice as the graph shows it, without the overlays if they are hidden */
  shown = $derived.by((): StatementGraphJSON | null => {
    const slice = this.slice;
    if (!slice || this.showOverlays) return slice;
    const hidden = new Set(slice.nodes.filter((n) => n.kind === 'OVERLAY').map((n) => n.node.id));
    if (hidden.size === 0) return slice;
    return {
      ...slice,
      nodes: slice.nodes.filter((n) => !hidden.has(n.node.id)),
      edges: slice.edges.filter((e) => !hidden.has(e.from) && !hidden.has(e.to))
    };
  });

  // The node the slice was asked for, and a counter to discard answers that arrived too late
  private nodeId: string | null = null;
  private request = 0;

  get root(): StatementJSON | null {
    return this.slice?.nodes.find((n) => n.node.id === this.slice?.root) ?? null;
  }

  get selected(): StatementJSON | null {
    return this.slice?.nodes.find((n) => n.node.id === this.selectedId) ?? null;
  }

  /** The number of distinct statements outside of the slice, to offer showing more of them. */
  get hiddenStatements(): number {
    return this.slice?.hiddenStatements ?? 0;
  }

  /**
   * Shows the slice around a node, in [graph] and [scope] or else those shown before. A slice shown
   * before can be returned to with [back].
   */
  async show(
    nodeId: string,
    direction: SliceDirection,
    hops = this.hops,
    selectedId?: string,
    graph = this.graph,
    scope = this.scope
  ) {
    if (this.open && this.slice && this.nodeId !== nodeId) this.remember();
    await this.load(nodeId, graph, scope, direction, hops, selectedId ?? null);
  }

  private remember() {
    if (!this.nodeId || this.paths) return;
    const view = {
      nodeId: this.nodeId,
      graph: this.graph,
      scope: this.scope,
      direction: this.direction,
      hops: this.hops,
      selectedId: this.selectedId
    };
    this.history = [...this.history.slice(-19), view];
  }

  /**
   * Shows the statements of paths, given as a graph in the format of a slice, with the agent's
   * evidence about them if they are its evidence graph.
   */
  showPaths(paths: GraphPaths, graph: StatementGraphJSON, evidence: GraphEvidence | null = null) {
    if (this.open && this.slice && !this.paths) this.remember();
    this.request++;
    this.open = true;
    this.loading = false;
    this.error = null;
    this.paths = paths;
    this.evidence = evidence;
    this.evidenceAll = false;
    this.slice = evidence?.path ? onPath(graph, evidence.path) : graph;
    // Selecting the root would fade the evidence that is not connected to it
    this.selectedId = evidence ? null : graph.root || null;
  }

  private async load(
    nodeId: string,
    graph: DependenceGraph,
    scope: SliceScope,
    direction: SliceDirection,
    hops: number,
    selectedId: string | null
  ) {
    const request = ++this.request;
    this.open = true;
    this.paths = null;
    this.evidence = null;
    this.loading = true;
    this.error = null;
    try {
      const slice = await getSlice(nodeId, graph, direction, hops, scope);
      if (request !== this.request) return;
      if (!slice) {
        this.error = 'The node is not part of the analysis any more';
        return;
      }
      this.nodeId = nodeId;
      this.graph = graph;
      this.scope = scope;
      this.direction = direction;
      this.hops = hops;
      this.slice = slice;
      this.selectedId =
        selectedId && slice.nodes.some((n) => n.node.id === selectedId) ? selectedId : slice.root;
    } catch (e) {
      if (request === this.request) this.error = e instanceof Error ? e.message : String(e);
    } finally {
      if (request === this.request) this.loading = false;
    }
  }

  /** Shows all statements of the evidence, or only the path of the answer. */
  setEvidenceAll(all: boolean) {
    const evidence = this.evidence;
    if (!evidence) return;
    this.evidenceAll = all;
    this.slice = all || !evidence.path ? evidence.all : onPath(evidence.all, evidence.path);
  }

  /** Changes how far the slice reaches, keeping what is selected. */
  setHops(hops: number) {
    if (!this.nodeId || this.paths || hops === this.hops) return;
    this.load(this.nodeId, this.graph, this.scope, this.direction, hops, this.selectedId);
  }

  /** Changes which dependences the slice follows, keeping what is selected. */
  setGraph(graph: DependenceGraph) {
    if (!this.nodeId || this.paths || graph === this.graph) return;
    this.load(this.nodeId, graph, this.scope, this.direction, this.hops, this.selectedId);
  }

  /** Changes whether the slice follows dependences into other functions. */
  setScope(scope: SliceScope) {
    if (!this.nodeId || this.paths || scope === this.scope) return;
    this.load(this.nodeId, this.graph, scope, this.direction, this.hops, this.selectedId);
  }

  /** Shows the slice around a statement of the slice in the given direction. */
  reroot(nodeId: string, direction: SliceDirection) {
    this.show(nodeId, direction, this.hops, nodeId);
  }

  select(id: string | null) {
    this.selectedId = id;
  }

  /** Adds the statements around one at the border of the slice. */
  async expand(id: string) {
    const slice = this.slice;
    if (!slice) return;
    const extra = await getSlice(id, this.graph, slice.direction, 1, this.scope).catch(() => null);
    // The slice may have changed meanwhile
    if (extra && this.slice === slice) this.slice = mergeSlice(slice, extra, id);
  }

  back() {
    const view = this.history.at(-1);
    if (!view) return;
    this.history = this.history.slice(0, -1);
    this.load(view.nodeId, view.graph, view.scope, view.direction, view.hops, view.selectedId);
  }

  close() {
    this.request++;
    this.open = false;
    this.loading = false;
    this.hoveredId = null;
    this.history = [];
    this.paths = null;
    this.evidence = null;
  }
}
