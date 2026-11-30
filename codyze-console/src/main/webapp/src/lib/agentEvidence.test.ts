import { describe, expect, it } from 'vitest';
import type { NodeJSON } from '$lib/types';
import {
  answerAsText,
  citationLabel,
  citationName,
  citationPattern,
  extractCitations,
  extractNodeIds,
  extractToolPaths,
  extractToolSlice,
  malformedCitationPattern,
  toolStepResult
} from './agentEvidence';

const a = '0b1c2d3e-0000-4000-8000-00000000000a';
const b = '0b1c2d3e-0000-4000-8000-00000000000b';

describe('citations', () => {
  it('extracts the cited IDs in the order of their first citation, without duplicates', () => {
    const text = `see [[node:${b}]], then [[node:${a.toUpperCase()}]] and again [[node:${b}]]`;
    expect(extractCitations(text)).toEqual([b, a]);
  });

  it('does not take a miscopied ID for a citation', () => {
    const miscopied = '[[node:ffffffff-81f4-fabc-0000-0000942acd6]]';
    expect(extractCitations(miscopied)).toEqual([]);
    expect(new RegExp(citationPattern.source, 'i').test(miscopied)).toBe(false);
    expect(malformedCitationPattern.exec(miscopied)?.[1]).toBe(
      'ffffffff-81f4-fabc-0000-0000942acd6'
    );
  });

  it('names a cited node by its name, or else by its shortened code', () => {
    const ref = { name: '', code: 'buf[i] = buf[i] ^ key[i % 8];', startLine: 5 } as NodeJSON;
    expect(citationName(ref)).toBe('buf[i] = buf[i] ^ key[i…');
    expect(citationName({ ...ref, name: 'encrypt' })).toBe('encrypt');
    expect(citationLabel({ ...ref, name: 'encrypt', fileName: 'crypto.c' })).toBe(
      'encrypt · crypto.c:5'
    );
    expect(citationLabel({ ...ref, name: 'printf', startLine: -1 })).toBe('printf');
  });

  it('replaces the citations of a copied answer by the names of the nodes and where they are', () => {
    const refs = new Map([
      [a, { name: 'net_send', code: '', fileName: 'src/net.c', startLine: 12 } as NodeJSON],
      [b, { name: 'printf', code: '', startLine: -1 } as NodeJSON]
    ]);
    const unknown = '0b1c2d3e-0000-4000-8000-00000000000c';
    expect(
      answerAsText(`[[node:${a.toUpperCase()}]] calls [[node:${b}]], not [[node:${unknown}]]`, refs)
    ).toBe('`net_send` (net.c:12) calls `printf`, not `node`');
  });
});

describe('tool results', () => {
  const paths = { kind: 'dataflow', description: 'd', paths: [[{ nodeId: a }, { nodeId: b }]] };

  it('finds paths in the result of a tool, also as text contents', () => {
    expect(extractToolPaths(paths)).toEqual(paths);
    expect(extractToolPaths(JSON.stringify(paths))).toEqual(paths);
    expect(extractToolPaths([{ type: 'text', text: JSON.stringify(paths) }])).toEqual(paths);
    expect(extractToolPaths({ paths: [] })).toBeNull();
    expect(extractToolPaths('no json')).toBeNull();
  });

  it('finds a slice only with its start and statements', () => {
    const slice = { kind: 'slice', start: { nodeId: a }, statements: [] };
    expect(extractToolSlice(slice)).toEqual(slice);
    expect(extractToolSlice({ kind: 'slice', statements: [] })).toBeNull();
  });

  it('collects the node IDs of a result, at most the given number', () => {
    expect(extractNodeIds({ x: a, y: [b, a.toUpperCase()] })).toEqual([a, b]);
    expect(extractNodeIds(`${a} ${b}`, 1)).toEqual([a]);
  });
});

describe('toolStepResult', () => {
  it('reads a result once and keeps what it found', () => {
    const paths = { kind: 'dataflow', description: 'd', paths: [[{ nodeId: a }, { nodeId: b }]] };
    const result = { toolName: 'cpg_dfg_forward', content: JSON.stringify(paths) };
    const read = toolStepResult(result);
    expect(read.ids).toEqual([a, b]);
    expect(read.paths?.paths).toHaveLength(1);
    expect(read.slice).toBeNull();
    expect(toolStepResult(result)).toBe(read);
  });

  it('has nothing for a missing result', () => {
    expect(toolStepResult(undefined)).toEqual({ ids: [], paths: null, slice: null });
  });
});
