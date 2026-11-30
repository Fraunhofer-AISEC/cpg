import intellijLight from 'svelte-highlight/styles/intellij-light.css?url';
import visualStudio from 'svelte-highlight/styles/vs.css?url';
import github from 'svelte-highlight/styles/github.css?url';
import xcode from 'svelte-highlight/styles/xcode.css?url';
import atomOneLight from 'svelte-highlight/styles/atom-one-light.css?url';

const browser = typeof window !== 'undefined';

/**
 * The code themes, the stylesheets of highlight.js as they come with svelte-highlight. The first
 * one is the default.
 */
export const codeThemes = [
  { id: 'intellij-light', label: 'IntelliJ Light', url: intellijLight },
  { id: 'vs', label: 'Visual Studio', url: visualStudio },
  { id: 'github', label: 'GitHub', url: github },
  { id: 'xcode', label: 'Xcode', url: xcode },
  { id: 'atom-one-light', label: 'Atom One Light', url: atomOneLight }
] as const;

export type CodeThemeId = (typeof codeThemes)[number]['id'];

const codeThemeKey = 'codyze-code-theme';
const linkId = 'codyze-code-theme';

function loadCodeTheme(): CodeThemeId {
  if (!browser) return codeThemes[0].id;
  try {
    const stored = localStorage.getItem(codeThemeKey);
    if (codeThemes.some((t) => t.id === stored)) return stored as CodeThemeId;
  } catch {
    // Without storage, the default theme is used
  }
  return codeThemes[0].id;
}

/** The settings of the workspace that the user chooses, remembered in the browser. */
class Settings {
  codeTheme = $state<CodeThemeId>(loadCodeTheme());
  /** Whether the settings dialog is open */
  open = $state(false);

  constructor() {
    this.apply();
  }

  setCodeTheme(id: CodeThemeId) {
    this.codeTheme = id;
    this.apply();
    try {
      localStorage.setItem(codeThemeKey, id);
    } catch {
      // Not remembering the choice is acceptable
    }
  }

  /** Points the stylesheet of the code theme at the chosen one. */
  private apply() {
    if (!browser) return;
    const theme = codeThemes.find((t) => t.id === this.codeTheme) ?? codeThemes[0];
    let link = document.getElementById(linkId) as HTMLLinkElement | null;
    if (!link) {
      link = document.createElement('link');
      link.id = linkId;
      link.rel = 'stylesheet';
      document.head.appendChild(link);
    }
    link.href = theme.url;
  }
}

export const settings = new Settings();
