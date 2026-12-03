import { describe, expect, it } from 'vitest';
import type { ChatMessage, CodeSelection, NodeJSON, TranslationUnitJSON } from '$lib/types';
import type { TimelineBlock } from '$lib/stores/conversationEvidence.svelte';
import {
  citedRange,
  describeSelection,
  formatDuration,
  nodeLabel,
  segmentsOf,
  stepsSummary,
  tabLabel
} from './agentThread';

const message = (contentType: ChatMessage['contentType'], round?: number): ChatMessage => ({
  id: String(Math.random()),
  role: 'assistant',
  content: '',
  contentType,
  toolResult: contentType === 'tool-result' ? { toolName: 't', content: '', round } : undefined,
  timestamp: new Date()
});

describe('segmentsOf', () => {
  it('groups the tool calls of one response and parts them by what the model wrote', () => {
    const block = {
      entries: [
        message('tool-result', 1),
        message('tool-result', 1),
        message('narration'),
        message('tool-result', 2),
        message('tool-result', 3)
      ].map((m, index) => ({ message: m, index }))
    } as unknown as TimelineBlock;
    expect(
      segmentsOf(block).map((s) => [s.kind, s.kind === 'tools' ? s.entries.length : 1])
    ).toEqual([
      ['tools', 2],
      ['narration', 1],
      ['tools', 1],
      ['tools', 1]
    ]);
  });
});

describe('durations', () => {
  it('formats durations in seconds and minutes', () => {
    expect(formatDuration(52_400)).toBe('52 s');
    expect(formatDuration(125_000)).toBe('2 min 5 s');
    expect(formatDuration(-10)).toBe('0 s');
  });

  it('summarizes the steps of a block', () => {
    expect(stepsSummary(1, '3 s', 0)).toBe('1 step in 3 s');
    expect(stepsSummary(15, '48 s', 6)).toBe('15 steps in 48 s, 6 used in the answer');
  });
});

describe('code references', () => {
  const node = {
    id: 'n1',
    type: 'Call',
    name: 'log_debug',
    code: 'log_debug(key)',
    fileName: 'src/main.c',
    startLine: 10,
    endLine: 30
  } as NodeJSON;

  it('labels a node with its file and line', () => {
    expect(nodeLabel(node)).toBe('log_debug main.c:10');
  });

  it('cites a function only by its head and anything else by at most three lines', () => {
    expect(citedRange({ ...node, type: 'Function' })).toEqual({ first: 10, last: 10 });
    expect(citedRange(node)).toEqual({ first: 10, last: 12 });
    expect(citedRange({ ...node, endLine: 0 })).toEqual({ first: 10, last: 10 });
  });

  it('shortens long selections in the context of a question', () => {
    const selection = {
      fileName: 'main.c',
      startLine: 3,
      endLine: 5,
      text: 'x'.repeat(10)
    } as CodeSelection;
    expect(describeSelection(selection, 4)).toBe('main.c:3-5, selected code `xxxx…`');
  });

  it('names a tab by its folder only if another open file has the same name', () => {
    const a = { id: 'a', name: 'util.c', path: '/p/net/util.c' } as TranslationUnitJSON;
    const b = { id: 'b', name: 'util.c', path: '/p/crypto/util.c' } as TranslationUnitJSON;
    expect(tabLabel(a, [a])).toEqual({ name: 'util.c' });
    expect(tabLabel(a, [a, b])).toEqual({ name: 'util.c', folder: 'net' });
  });
});
