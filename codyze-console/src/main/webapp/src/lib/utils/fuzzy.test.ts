import { describe, expect, it } from 'vitest';
import { fuzzyMatch } from './fuzzy';

describe('fuzzyMatch', () => {
  it('matches a subsequence, ignoring case', () => {
    expect(fuzzyMatch('cvw', 'CodeViewer')?.indices).toEqual([0, 4, 7]);
    expect(fuzzyMatch('xyz', 'CodeViewer')).toBeNull();
  });

  it('scores the start of words higher than the middle of a word', () => {
    const wordStarts = fuzzyMatch('mc', 'main.c')!.score;
    const middle = fuzzyMatch('mc', 'comic')!.score;
    expect(wordStarts).toBeGreaterThan(middle);
  });

  it('matches everything with an empty query', () => {
    expect(fuzzyMatch('  ', 'anything')).toEqual({ score: 0, indices: [] });
  });
});
