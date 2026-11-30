import { describe, expect, it, vi } from 'vitest';
import { ApiError, endpoints, getJson, getJsonOrNull, postJson } from './api';

describe('endpoints', () => {
  it('encodes the parameters of a path', () => {
    expect(endpoints.component('my lib/core')).toBe('/api/components/my%20lib%2Fcore');
    expect(endpoints.translationUnit('a#b', 'u?1')).toBe(
      '/api/components/a%23b/translation-units/u%3F1'
    );
  });

  it('builds the parts of a translation unit below it', () => {
    expect(endpoints.translationUnitPart('app', 'u1', 'ast-nodes')).toBe(
      '/api/components/app/translation-units/u1/ast-nodes'
    );
  });

  it('leaves out query parameters that are not given', () => {
    expect(endpoints.nodeAt('app', 'u1', { line: 3, column: 7 })).toBe(
      '/api/components/app/translation-units/u1/node-at?line=3&column=7'
    );
    expect(endpoints.nodeAt('app', 'u1', { line: 3, column: 7, endLine: 4, endColumn: 2 })).toBe(
      '/api/components/app/translation-units/u1/node-at?line=3&column=7&endLine=4&endColumn=2'
    );
  });

  it('builds slices and their counts below the node', () => {
    expect(endpoints.slice('n1', 'dfg', { direction: 'forward', hops: 2 })).toBe(
      '/api/nodes/n1/dfg?direction=forward&hops=2'
    );
    expect(endpoints.sliceCounts('n1', { hops: 1, scope: 'intraprocedural' })).toBe(
      '/api/nodes/n1/slice-counts?hops=1&scope=intraprocedural'
    );
  });
});

describe('requests', () => {
  const respond = (status: number, body: unknown) =>
    vi.fn().mockResolvedValue(
      new Response(JSON.stringify(body), {
        status,
        headers: { 'Content-Type': 'application/json' }
      })
    );

  it('reads the JSON of a successful answer', async () => {
    expect(await getJson('/api/result', respond(200, { ok: 1 }))).toEqual({ ok: 1 });
  });

  it('throws the error message of the backend with its status', async () => {
    const request = getJson('/api/nodes/x', respond(404, { error: 'Node not found' }));
    await expect(request).rejects.toEqual(new ApiError(404, 'Node not found'));
    await expect(request).rejects.toMatchObject({ status: 404 });
  });

  it('returns null instead of throwing for getJsonOrNull', async () => {
    expect(await getJsonOrNull('/api/nodes/x', respond(500, {}))).toBeNull();
    const unreachable = vi.fn().mockRejectedValue(new TypeError('Failed to fetch'));
    expect(await getJsonOrNull('/api/nodes/x', unreachable)).toBeNull();
  });

  it('sends the body of a POST as JSON', async () => {
    const fetchFn = respond(200, []);
    await postJson(endpoints.nodesBatch, ['a', 'b'], fetchFn);
    expect(fetchFn).toHaveBeenCalledWith('/api/nodes/batch', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: '["a","b"]'
    });
  });
});
