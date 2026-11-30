/**
 * The duration of a transition in ms, or 0 if the user asked for less motion. Transitions answer
 * what the user did, so they are left out then.
 */
export function motion(ms: number): number {
  const reduced =
    typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  return reduced ? 0 : ms;
}
