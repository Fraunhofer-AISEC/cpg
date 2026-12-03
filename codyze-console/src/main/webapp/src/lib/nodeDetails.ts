import type { NodeDetailsJSON, NodeJSON } from '$lib/types';
import { ApiError, endpoints, getJson } from '$lib/api';

// Node details do not change during a session (except for added concepts), so requests are shared
const cache = new Map<string, Promise<NodeDetailsJSON | null>>();
// The same for the lookups by position, e.g. while hovering over the code
const positionCache = new Map<string, Promise<NodeDetailsJSON | null>>();

// A node that does not exist has no details; other errors are thrown
async function fetchDetails(url: string): Promise<NodeDetailsJSON | null> {
  try {
    return await getJson<NodeDetailsJSON>(url);
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) return null;
    throw e;
  }
}

/** Returns the details of the node with the given ID, or null if it does not exist. */
export function getNodeDetails(nodeId: string): Promise<NodeDetailsJSON | null> {
  let request = cache.get(nodeId);
  if (!request) {
    request = fetchDetails(endpoints.node(nodeId));
    request.catch(() => cache.delete(nodeId));
    cache.set(nodeId, request);
  }
  return request;
}

/**
 * Returns the details of the innermost node at a (1-based) line and column of a translation unit.
 * With an end position (whose column is exclusive), it is the innermost node containing the whole
 * range, e.g. a selection.
 */
export function getNodeDetailsAt(
  componentName: string,
  unitId: string,
  line: number,
  column: number,
  end?: { line: number; column: number }
): Promise<NodeDetailsJSON | null> {
  const key = `${componentName}/${unitId}/${line}/${column}${end ? `-${end.line}/${end.column}` : ''}`;
  let request = positionCache.get(key);
  if (!request) {
    request = fetchDetails(
      endpoints.nodeAt(componentName, unitId, {
        line,
        column,
        endLine: end?.line,
        endColumn: end?.column
      })
    ).then((details) => {
      if (details) cache.set(details.node.id, Promise.resolve(details));
      return details;
    });
    request.catch(() => positionCache.delete(key));
    positionCache.set(key, request);
  }
  return request;
}

/** Drops all cached details, e.g. after concepts have been added. */
export function clearNodeDetailsCache() {
  cache.clear();
  positionCache.clear();
}

/** The URL of the code viewer showing (and selecting) the referenced node. */
export function nodeHref(ref: NodeJSON, fallbackComponent: string): string | undefined {
  if (!ref.translationUnitId) return undefined;
  const component = ref.componentName ?? fallbackComponent;
  return `/components/${encodeURIComponent(component)}/translation-unit/${ref.translationUnitId}?line=${ref.startLine}&node=${ref.id}`;
}
