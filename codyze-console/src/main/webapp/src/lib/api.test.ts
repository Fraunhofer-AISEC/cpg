import { describe, expect, it } from 'vitest';
import { endpoints } from './api';

describe('endpoints', () => {
  it('builds the paths of nodes', () => {
    expect(endpoints.node('n1')).toBe('/api/nodes/n1');
    expect(endpoints.nodesBatch).toBe('/api/nodes/batch');
  });

  it('builds slices and their counts below the node', () => {
    expect(endpoints.slice('n1', 'pdg', { direction: 'forward', hops: 2 })).toBe(
      '/api/nodes/n1/pdg?direction=forward&hops=2'
    );
    expect(endpoints.sliceCounts('n1', { hops: 1 })).toBe('/api/nodes/n1/slice-counts?hops=1');
  });

  it('encodes the ID of the node', () => {
    expect(endpoints.sliceCounts('a/b?c')).toBe('/api/nodes/a%2Fb%3Fc/slice-counts');
  });

  it('leaves out query parameters that are not given', () => {
    expect(endpoints.slice('n1', 'pdg', { hops: 3 })).toBe('/api/nodes/n1/pdg?hops=3');
  });
});
