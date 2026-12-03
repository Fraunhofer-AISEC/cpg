import type { CodeSelection, NodeJSON, TranslationUnitJSON } from '$lib/types';
import type { TimelineBlock, TimelineEntry } from '$lib/stores/conversationEvidence.svelte';

/**
 * How the questions to the agent, its steps and the code they refer to are shown and described.
 * Everything here is a pure function of its arguments.
 */

/**
 * The steps of a block in their order: the tool calls of one response of the model are a group,
 * and what the model wrote before its next calls stands between the groups.
 */
export type Segment =
  | { kind: 'tools'; key: string; round?: number; entries: TimelineEntry[] }
  | { kind: 'narration'; key: string; entry: TimelineEntry };

export function segmentsOf(block: TimelineBlock): Segment[] {
  const segments: Segment[] = [];
  for (const entry of block.entries) {
    const message = entry.message;
    if (message.contentType === 'narration') {
      segments.push({ kind: 'narration', key: `n${entry.index}`, entry });
    } else if (message.contentType === 'tool-result') {
      const last = segments.at(-1);
      // Calls without a known response, e.g. from an older server, are only parted by text
      if (last?.kind === 'tools' && last.round === message.toolResult?.round) {
        last.entries.push(entry);
      } else {
        segments.push({
          kind: 'tools',
          key: `t${entry.index}`,
          round: message.toolResult?.round,
          entries: [entry]
        });
      }
    }
  }
  return segments;
}

/** A duration in ms as it is read, e.g. "52 s" or "2 min 5 s". */
export function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / 1000));
  return seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min ${seconds % 60} s`;
}

/** What the steps of a finished block were, e.g. "15 steps in 48 s, 6 used in the answer". */
export function stepsSummary(count: number, duration: string, used: number): string {
  const steps = `${count} ${count === 1 ? 'step' : 'steps'} in ${duration}`;
  return used > 0 ? `${steps}, ${used} used in the answer` : steps;
}

/** The name of a file without its folders. */
export function fileName(path?: string): string {
  return path?.split('/').pop() ?? '';
}

/** How a node is referred to in questions to the agent, with its ID so that tools can use it. */
export function describeNode(n: NodeJSON): string {
  return `the ${n.type} \`${n.code || n.name}\` (node ID ${n.id}, ${n.fileName}:${n.startLine})`;
}

/** How the context of a question is shown with it, e.g. `log_debug main.c:10`. */
export function nodeLabel(n: NodeJSON): string {
  const where = n.fileName ? ` ${fileName(n.fileName)}:${n.startLine}` : '';
  return `${n.name || n.code}${where}`;
}

/** The lines of a selection, e.g. `12` or `12-15`. */
export function selectionLines(s: CodeSelection): string {
  return s.startLine === s.endLine ? `${s.startLine}` : `${s.startLine}-${s.endLine}`;
}

/** The selected code as context of a question, shortened to [maxLength] characters. */
export function describeSelection(s: CodeSelection, maxLength = 2000): string {
  const text = s.text.length > maxLength ? `${s.text.slice(0, maxLength)}…` : s.text;
  const node = s.node ? `; the innermost node containing it is ${describeNode(s.node)}` : '';
  return `${s.fileName}:${selectionLines(s)}, selected code \`${text}\`${node}`;
}

/**
 * The lines a citation refers to: a function only by its head, anything else by at most three
 * lines, so that a citation never tints a whole body.
 */
export function citedRange(ref: NodeJSON): { first: number; last: number } {
  const last = ref.type === 'Function' ? ref.startLine : Math.max(ref.endLine, ref.startLine);
  return { first: ref.startLine, last: Math.min(last, ref.startLine + 2) };
}

/** The name shown in a tab, with the folder if another open file has the same name. */
export function tabLabel(
  unit: TranslationUnitJSON,
  open: TranslationUnitJSON[]
): { name: string; folder?: string } {
  const duplicate = open.some((t) => t.id !== unit.id && t.name === unit.name);
  if (!duplicate) return { name: unit.name };
  const parts = unit.path.split('/');
  return { name: unit.name, folder: parts[parts.length - 2] };
}
