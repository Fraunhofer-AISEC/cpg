import { describe, expect, it } from 'vitest';
import { toolCallLabel, toolNodeIds } from './toolLabels';

const names = new Map([['abc', 'encrypt']]);
const nodeName = (id: string) => names.get(id);

describe('toolCallLabel', () => {
  it('names the node of a slice and its graph and direction', () => {
    expect(
      toolCallLabel('cpg_slice', { id: 'ABC', graph: 'dfg', direction: 'Forward' }, nodeName)
    ).toEqual({ tool: 'cpg_slice', argument: 'encrypt', detail: 'DFG forward' });
  });

  it('shortens node IDs it cannot name yet', () => {
    expect(toolCallLabel('cpg_get_node', { id: '0123456789abcdef' }, nodeName).argument).toBe(
      '…89abcdef'
    );
  });

  it('shows the source and sink of a dataflow', () => {
    expect(toolCallLabel('cpg_dataflow', { from: 'get_key', to: 'send' }, nodeName).argument).toBe(
      'get_key → send'
    );
  });

  it('collects the node IDs among the arguments', () => {
    expect(toolNodeIds({ id: 'A', nodeId: 'B', name: 'C' })).toEqual(['a', 'b']);
  });
});
