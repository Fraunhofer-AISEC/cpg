import { describe, expect, it } from 'vitest';
import type { ComponentJSON, TranslationUnitJSON } from '$lib/types';
import { relativePath } from './paths';

const unit = (path: string) => ({ path, name: path.split('/').pop() }) as TranslationUnitJSON;
const component = (paths: string[], topLevel?: string) =>
  ({ name: 'app', topLevel, translationUnits: paths.map(unit) }) as unknown as ComponentJSON;

describe('relativePath', () => {
  it('is relative to the top level directory of the component', () => {
    const app = component(['/home/user/app/src/main.c'], '/home/user/app/');
    expect(relativePath(app, unit('/home/user/app/src/main.c'))).toBe('src/main.c');
  });

  it('is relative to the common directory without a top level directory', () => {
    const app = component(['/home/user/app/src/main.c', '/home/user/app/include/net.h']);
    expect(relativePath(app, unit('/home/user/app/include/net.h'))).toBe('include/net.h');
  });

  it('keeps the path without a component', () => {
    expect(relativePath(null, unit('/x/main.c'))).toBe('/x/main.c');
  });
});
