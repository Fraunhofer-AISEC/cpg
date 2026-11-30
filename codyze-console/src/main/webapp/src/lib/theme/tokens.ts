/**
 * Reads the value of a design token (a `--cz-*` variable of theme.css), for places that need a
 * concrete color instead of a class, e.g. the canvas of a chart.
 *
 * @param name The name of the token without the `--cz-` prefix, e.g. `ok`.
 * @returns The color, or an empty string outside of the browser.
 */
export function token(name: string): string {
  if (typeof document === 'undefined') return '';
  return getComputedStyle(document.documentElement).getPropertyValue(`--cz-${name}`).trim();
}

/** The colors of the requirement states in charts, in the order of their labels. */
export function requirementStateColors(): string[] {
  return ['ok', 'bad', 'ink-muted', 'warn-line', 'line-strong'].map(token);
}
