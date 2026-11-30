export function getFindingStyle(kind: string | null | undefined): {
  backgroundColor: string;
  borderColor: string;
  color: string;
} {
  switch (kind?.toLowerCase()) {
    case 'fail':
    case 'error':
      return {
        backgroundColor: 'var(--cz-bad-soft)',
        borderColor: 'var(--cz-bad)',
        color: 'var(--cz-bad)'
      };
    case 'pass':
    case 'success':
      return {
        backgroundColor: 'var(--cz-ok-soft)',
        borderColor: 'var(--cz-ok)',
        color: 'var(--cz-ok)'
      };
    default:
      return {
        backgroundColor: 'var(--cz-sunken)',
        borderColor: 'var(--cz-ink-muted)',
        color: 'var(--cz-ink-soft)'
      };
  }
}

/**
 * The tint of a node in the code: declarations in the brand color, the operations of concepts in
 * their color, everything else neutral.
 */
export function getColorForNodeType(type: string): string {
  const concepts = /File|Configuration/;
  if (concepts.test(type)) return 'color-mix(in srgb, var(--cz-concept) 18%, transparent)';
  if (type.endsWith('Declaration')) return 'color-mix(in srgb, var(--cz-brand) 16%, transparent)';
  return 'color-mix(in srgb, var(--cz-ink) 10%, transparent)';
}
