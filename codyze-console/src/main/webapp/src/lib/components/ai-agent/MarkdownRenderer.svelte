<script lang="ts">
  import { Marked } from 'marked';
  import type { Token, Tokens, TokenizerAndRendererExtension } from 'marked';
  import type { NodeJSON } from '$lib/types';
  import { citationName, citationPattern, malformedCitationPattern } from '$lib/agentEvidence';

  interface Props {
    content: string;
    /** The cited nodes by ID, to label the citations `[[node:<id>]]` in the content */
    citations?: Map<string, NodeJSON>;
    /** Called when a citation is clicked; without it, citations are shown as plain text */
    onCite?: (nodeId: string) => void;
    /** Called when the mouse enters a citation, with its chip, and with `null` when it leaves it */
    onCiteHover?: (nodeId: string | null, chip: HTMLElement | null) => void;
  }

  let { content, citations, onCite, onCiteHover }: Props = $props();

  const escapeHtml = (text: string) => text.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

  // The icon of a citation: angle brackets, for a place in the code
  const codeIcon =
    '<svg class="node-cite-icon" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M5.5 4.5 2 8l3.5 3.5M10.5 4.5 14 8l-3.5 3.5"/></svg>';

  // Whether the code an answer writes is the code of the node it cites. Only then may the chip be
  // labeled with it: a citation of another node must stay visible as such
  function namesNode(code: string, ref: NodeJSON): boolean {
    const normalize = (text: string) => text.replace(/\s+/g, ' ').replace(/;$/, '').trim();
    const written = normalize(code);
    const own = normalize(ref.code);
    // A function is also named with its parentheses, e.g. `net_open()`
    const name = written.replace(/\(\)$/, '');
    return !!written && (own.includes(written) || name === ref.name);
  }

  // The chip of a cited node, which is labeled once the node is resolved. The code the answer
  // writes right before a citation becomes the label of its chip if it is the code of the cited
  // node, instead of naming the same place twice
  function renderCitation(id: string, code?: string): string {
    const ref = citations?.get(id);
    const merged = !!code && !!ref && namesNode(code, ref);
    const before = code && !merged ? `<code>${escapeHtml(code)}</code> ` : '';
    const name = merged ? code!.trim() : ref ? citationName(ref) : `node …${id.slice(-6)}`;
    const where = ref && ref.startLine >= 1 ? `${ref.fileName ?? ''}:${ref.startLine}` : '';
    const title = ref ? `${ref.type} ${ref.code}` : 'Cited node';
    return (
      before +
      `<button type="button" class="node-cite" data-node-id="${id}" title="${escapeHtml(title)}">` +
      codeIcon +
      `<span class="node-cite-name">${escapeHtml(name)}</span>` +
      (where ? `<span class="node-cite-where">${escapeHtml(where)}</span>` : '') +
      `</button>`
    );
  }

  // Citations are tokens of their own, instead of being replaced in the text before it is parsed.
  // This way a citation in a code span or block stays what it is: code
  const citationStart = new RegExp(`^${citationPattern.source}`, 'i');
  const nodeCitation: TokenizerAndRendererExtension = {
    name: 'nodeCitation',
    level: 'inline',
    start: (src) => src.indexOf('[[node:'),
    tokenizer(src) {
      const match = citationStart.exec(src);
      return match
        ? { type: 'nodeCitation', raw: match[0], id: match[1].toLowerCase() }
        : undefined;
    },
    renderer(token) {
      // Without a handler for the clicks, a citation is shown as the text it is
      return onCite
        ? renderCitation(token.id as string, token.code as string | undefined)
        : escapeHtml(token.raw);
    }
  };

  // A citation whose ID is no node ID, e.g. one the model miscopied. It cannot be followed, so it
  // is a chip that says so instead of the raw marker in the text
  const malformedStart = new RegExp(`^${malformedCitationPattern.source}`, 'i');
  const malformedCitation: TokenizerAndRendererExtension = {
    name: 'malformedCitation',
    level: 'inline',
    start: (src) => src.indexOf('[[node:'),
    tokenizer(src) {
      if (citationStart.test(src)) return undefined;
      const match = malformedStart.exec(src);
      return match ? { type: 'malformedCitation', raw: match[0], id: match[1] } : undefined;
    },
    renderer(token) {
      return (
        `<span class="node-cite node-cite-malformed" title="${escapeHtml(
          `The answer cites a node with an invalid ID: ${token.id as string}`
        )}">` +
        codeIcon +
        `<span class="node-cite-name">invalid citation</span></span>`
      );
    }
  };

  // Moves the code span right before a citation, e.g. `report_key(key);` [[node:<id>]], into the
  // citation, which decides whether it labels the chip
  function codeIntoCitations(tokens: Token[]): Token[] {
    const result: Token[] = [];
    for (let i = 0; i < tokens.length; i++) {
      const token = tokens[i];
      const next = tokens[i + 1];
      const spaced = next?.type === 'text' && /^[ \t]*$/.test(next.raw);
      const citation = spaced ? tokens[i + 2] : next;
      if (token.type === 'codespan' && citation?.type === 'nodeCitation') {
        (citation as Token & { code?: string }).code = (token as Tokens.Codespan).text;
        i += spaced ? 1 : 0;
        continue;
      }
      result.push(token);
    }
    return result;
  }

  // The citation under the mouse, so that leaving it is reported once
  let hoveredCite: HTMLElement | null = null;

  function handleMouseOver(event: MouseEvent) {
    const cite = (event.target as HTMLElement).closest<HTMLElement>('[data-node-id]');
    if (cite === hoveredCite) return;
    hoveredCite = cite;
    onCiteHover?.(cite?.dataset.nodeId ?? null, cite);
  }

  function handleMouseLeave() {
    if (!hoveredCite) return;
    hoveredCite = null;
    onCiteHover?.(null, null);
  }

  function handleClick(event: MouseEvent) {
    const cite = (event.target as HTMLElement).closest<HTMLElement>('[data-node-id]');
    if (cite?.dataset.nodeId) onCite?.(cite.dataset.nodeId);
  }

  // Only links to web pages, mail addresses and the page itself are kept: a link like
  // `javascript:...` in an answer would run code when it is clicked
  const safeUrl = /^(https?:|mailto:|#|\/|\.\.?\/)/i;

  // The answers contain text of the model and of tool results, which can be influenced by the
  // analysed code. So no HTML in them is rendered as such: marked turns everything else into HTML
  const marked = new Marked({
    gfm: true, // GitHub Flavored Markdown
    breaks: true, // Convert \n to <br>
    extensions: [nodeCitation, malformedCitation],
    walkTokens(token) {
      if ('tokens' in token && Array.isArray(token.tokens)) {
        token.tokens = codeIntoCitations(token.tokens);
      }
      if ((token.type === 'link' || token.type === 'image') && !safeUrl.test(token.href)) {
        token.href = '#';
      }
    },
    renderer: {
      html: ({ text }) => escapeHtml(text),
      code({ text, lang }: Tokens.Code): string {
        const language = escapeHtml(lang || 'plaintext');
        return `<pre><code class="hljs language-${language}">${escapeHtml(text)}</code></pre>`;
      }
    }
  });

  let html = $derived(marked.parse(content) as string);
</script>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions, a11y_mouse_events_have_key_events -->
<div
  class="markdown prose prose-sm max-w-none min-w-0"
  onclick={handleClick}
  onmouseover={handleMouseOver}
  onmouseleave={handleMouseLeave}
>
  <!-- eslint-disable-next-line svelte/no-at-html-tags -- the HTML is made safe by the renderer -->
  {@html html}
</div>

<style>
  /* Long words (identifiers, paths, JSON) wrap instead of widening the column */
  .markdown {
    font-size: 0.8125rem;
    line-height: 1.55;
    color: var(--cz-ink-soft);
    overflow-wrap: anywhere;
  }

  .markdown :global(p) {
    margin-bottom: 0.75rem;
    line-height: 1.6;
  }

  /* The answer has the size of the text of the workspace, and headings structure it by their
  weight, not their size */

  /* What stands out of the answer is darker, but not heavier than the text of the workspace */
  .markdown :global(:is(h1, h2, h3, h4, strong)) {
    color: var(--cz-ink);
  }

  .markdown :global(strong) {
    font-weight: 600;
  }

  .markdown :global(:is(h1, h2, h3, h4)) {
    font-size: 1em;
    font-weight: 600;
    line-height: 1.4;
    margin-top: 0.875rem;
    margin-bottom: 0.25rem;
  }

  .markdown > :global(:first-child) {
    margin-top: 0;
  }

  .markdown :global(:is(ul, ol)) {
    margin-top: 0.5rem;
    margin-bottom: 0.75rem;
    padding-left: 1.5rem;
  }

  .markdown :global(li) {
    margin-bottom: 0.25rem;
  }

  /* Code in the text is only set apart by its font, so that a text with much code stays calm and
  the citations, the chips, stand out as what can be clicked */
  .markdown :global(code) {
    font-size: 0.9em;
    font-weight: 500;
    font-family: 'Noto Sans Mono', monospace;
    color: var(--cz-ink);
  }

  /* The typography plugin wraps code in backticks, which the background already sets apart */
  .markdown :global(code)::before,
  .markdown :global(code)::after {
    content: none;
  }

  .markdown :global(pre) {
    background-color: var(--cz-surface);
    border: 1px solid var(--cz-line);
    color: var(--cz-ink);
    padding: 0.5rem 0.75rem;
    border-radius: 0.25rem;
    overflow-x: auto;
    margin-top: 0.75rem;
    margin-bottom: 0.75rem;
  }

  .markdown :global(pre code) {
    background-color: transparent;
    padding: 0;
    color: inherit;
    font-size: 1em;
  }

  .markdown :global(blockquote) {
    border-left: 2px solid var(--cz-line-strong);
    padding-left: 0.75rem;
    margin: 0.75rem 0;
    color: var(--cz-ink-soft);
    font-style: italic;
  }

  .markdown :global(a) {
    color: var(--cz-brand);
    text-decoration: underline;
  }

  .markdown :global(a:hover) {
    color: var(--cz-brand-strong);
  }

  /* A wide table scrolls by itself, not the column it is in */
  .markdown :global(table) {
    display: block;
    max-width: 100%;
    overflow-x: auto;
    border-collapse: collapse;
    margin: 0.75rem 0;
    overflow-wrap: normal;
  }

  .markdown :global(:is(th, td)) {
    border: 1px solid var(--cz-line);
    padding: 0.5rem;
    text-align: left;
  }

  .markdown :global(th) {
    background-color: var(--cz-sunken);
    font-weight: 600;
  }

  .markdown :global(hr) {
    border: none;
    border-top: 1px solid var(--cz-line);
    margin: 1.5rem 0;
  }

  .markdown :global(strong) {
    font-weight: 600;
  }

  .markdown :global(em) {
    font-style: italic;
  }

  /* A cited node, see renderCitations. Like the marks of the agent's evidence it is drawn in ink */
  .markdown :global(.node-cite) {
    display: inline-flex;
    align-items: center;
    gap: 0.3rem;
    max-width: 100%;
    margin: 0 0.125rem;
    padding: 0 0.5rem 0 0.375rem;
    height: 1.25rem;
    border-radius: 9999px;
    background-color: var(--cz-sunken);
    box-shadow: inset 0 0 0 1px var(--cz-line);
    color: var(--cz-ink);
    font-size: 0.6875rem;
    line-height: 1;
    white-space: nowrap;
    vertical-align: -0.2rem;
    cursor: pointer;
    transition: background-color 120ms;
  }

  /* A citation that cannot be followed: dashed and muted, like the claims in the evidence row */
  .markdown :global(.node-cite-malformed) {
    cursor: default;
    background-color: transparent;
    box-shadow: none;
    outline: 1px dashed var(--cz-line-strong);
    outline-offset: -1px;
    color: var(--cz-ink-muted);
  }

  .markdown :global(.node-cite:not(.node-cite-malformed):hover) {
    background-color: var(--cz-muted);
  }

  .markdown :global(.node-cite-icon) {
    width: 0.75rem;
    height: 0.75rem;
    flex-shrink: 0;
    color: var(--cz-ink-soft);
  }

  /* The name needs the full height of its line, or the descenders of letters like g and y are cut */
  .markdown :global(.node-cite-name) {
    max-width: 16rem;
    line-height: 1.25rem;
    overflow: hidden;
    text-overflow: ellipsis;
    font-family: 'Noto Sans Mono', monospace;
    font-weight: 500;
  }

  .markdown :global(.node-cite-where) {
    flex-shrink: 0;
    color: var(--cz-ink-muted);
  }
</style>
