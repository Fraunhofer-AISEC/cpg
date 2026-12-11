import type { ChatMessage, QueryValidationJSON, QueryValidationStatus } from '$lib/types';

const VALIDATE_QUERY_TOOL = 'cpg_validate_query';

/** Trims line endings and surrounding whitespace for display/execution. */
function normalize(code: string): string {
  return code.replace(/\r\n/g, '\n').trim();
}

/**
 * Canonical key for matching a validated `queryCode` against the final Kotlin block: ignores
 * formatting differences (indentation, blank lines, trailing comments) that LLMs often introduce
 * when presenting the validated query in Markdown.
 */
function canonicalize(code: string): string {
  return code
    .replace(/\r\n/g, '\n')
    .replace(/\/\/[^\n]*/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function parseValidation(content: unknown): QueryValidationJSON | null {
  if (typeof content === 'string') {
    try {
      const parsed: unknown = JSON.parse(content);
      return parseValidation(parsed);
    } catch {
      return null;
    }
  }
  if (typeof content === 'object' && content !== null && 'status' in content) {
    return content as QueryValidationJSON;
  }
  return null;
}

/**
 * The outcome of every `cpg_validate_query` call among [messages], keyed by the canonicalized query
 * code it was called with. A later call with the same code replaces an earlier one.
 */
export function queryValidations(messages: ChatMessage[]): Map<string, QueryValidationStatus> {
  const validations = new Map<string, QueryValidationStatus>();
  for (const message of messages) {
    const toolResult = message.toolResult;
    if (message.contentType !== 'tool-result' || toolResult?.toolName !== VALIDATE_QUERY_TOOL) {
      continue;
    }
    const code = toolResult.args?.queryCode;
    const validation = parseValidation(toolResult.content);
    if (typeof code === 'string' && validation) {
      validations.set(canonicalize(code), validation.status);
    }
  }
  return validations;
}

/** A CPG query in an answer and the outcome of its validation, if this code was validated. */
export interface AnswerQuery {
  code: string;
  validation: QueryValidationStatus | null;
}

/**
 * The CPG query of an answer: the last fenced Kotlin block whose code was validated by
 * `cpg_validate_query`, or else the last one that uses `result`, which is then not validated.
 */
export function answerQuery(
  content: string,
  validations: Map<string, QueryValidationStatus>
): AnswerQuery | null {
  const blocks = [...content.matchAll(/```(?:kotlin|kts)\s*\n([\s\S]*?)```/gi)]
    .map((match) => normalize(match[1]))
    .filter((code) => code.length > 0)
    .reverse();
  const validated = blocks.find((code) => validations.has(canonicalize(code)));
  if (validated) {
    return { code: validated, validation: validations.get(canonicalize(validated)) ?? null };
  }
  const unvalidated = blocks.find((code) => /\bresult\b/.test(code));
  return unvalidated ? { code: unvalidated, validation: null } : null;
}
