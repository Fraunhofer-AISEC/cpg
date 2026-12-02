/**
 * The endpoints of the backend of the console (see Router.kt). Paths are built here, with their
 * parameters encoded, so that no component writes a URL of its own.
 */

const enc = encodeURIComponent;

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

const node = (id: string) => `/api/nodes/${enc(id)}`;

export const endpoints = {
  nodesBatch: '/api/nodes/batch',
  graphFromPaths: '/api/graph/from-paths',
  diagnostics: '/api/diagnostics',
  node,
  translationUnit: (componentName: string, unitId: string) =>
    `/api/component/${enc(componentName)}/translation-unit/${enc(unitId)}`,
  slice: (id: string, graph: 'pdg' | 'dfg' | 'cdg', params: SliceParams = {}) =>
    withQuery(`${node(id)}/${graph}`, { ...params }),
  sliceCounts: (id: string, params: Omit<SliceParams, 'direction'> = {}) =>
    withQuery(`${node(id)}/slice-counts`, { ...params })
};
