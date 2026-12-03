import { describe, expect, it } from 'vitest';
import { maskUnparsableNames, restoreText, splitHighlightedLines } from './highlight';

describe('splitHighlightedLines', () => {
  it('closes and reopens a span that wraps a line break', () => {
    const html = 'a <span class="c">/* x\ny */</span> b';
    expect(splitHighlightedLines(html)).toEqual([
      'a <span class="c">/* x</span>',
      '<span class="c">y */</span> b'
    ]);
  });

  it('keeps lines without tags as they are', () => {
    expect(splitHighlightedLines('one\ntwo')).toEqual(['one', 'two']);
  });
});

describe('names of decompiled string constants', () => {
  it('masks the names of string constants and puts them back afterwards', () => {
    const lines = ['int x;', 'string s_(a<=b)_ram_4081;'];
    const { code, plain } = maskUnparsableNames(lines);
    const masked = code.split('\n')[1];
    expect(masked).toHaveLength(lines[1].length);
    expect(masked).not.toContain('(');
    expect(plain.get(1)).toBe(lines[1]);
    expect(restoreText(`<span>${masked}</span>`, lines[1])).toBe(
      '<span>string s_(a&lt;=b)_ram_4081;</span>'
    );
  });

  it('leaves code without such names untouched', () => {
    expect(maskUnparsableNames(['int x;']).plain.size).toBe(0);
  });
});
