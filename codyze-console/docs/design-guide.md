# Design guide of the console

This guide explains how the web interface of the console (`src/main/webapp`) looks and how it is built. It is for
contributors, human or AI. The short rules that always apply are in [AGENTS.md](../../AGENTS.md).

The console is a workspace for experts, close to an IDE: dense, calm, and operated with mouse and keyboard. Its
look is its own; it shares the approach of the Confirmate UI (tokens, building blocks, a guide), not its appearance.

## Colors

All colors come from the tokens in `src/lib/theme/theme.css`. Components use the semantic utilities they generate
(`bg-surface`, `text-ink-muted`, `border-line`, `bg-brand`, `text-concept`, ...), never raw palette classes such as
`text-gray-500` or hex values. Where a concrete color is needed, e.g. on a canvas, `token()` from
`src/lib/theme/tokens.ts` reads it.

Colors carry meaning, so there are few of them:

| Token | Meaning |
|-------|---------|
| `canvas`, `surface`, `sunken`, `muted`, `line*` | Grounds and borders |
| `ink`, `ink-soft`, `ink-muted` | Text and icons. `ink-faint` only for decoration and disabled controls |
| `brand` | Interaction: selection, focus, links, the active tab, the main button |
| `concept` | Concepts and operations |
| `warn` | Where the analysis reaches its limits, e.g. code it could not resolve |
| `bad` | Findings and errors |
| `ok` | Fulfilled requirements |

The agent uses `brand` as its only accent: its mark ✦, the question, the summary of its steps, the steps its answer
relies on and the buttons to send. Its answers are in `ink-soft`, with what stands out in `ink`. In the code and in
the graph, what its answer relies on stays neutral, so that it does not compete with the selection. Code outside of
the analysis is neutral (↗ and a dashed line): it is a fact, not a problem.

## Marks over the code

The syntax highlighting uses the color of the text. The marks of the analysis use everything else, so that they stay
apart in every code theme:

| Mark | Shape |
|------|-------|
| Selection | `brand` tint of the lines |
| Concept | ◆ in the gutter |
| Call to external code | ↗, dashed underline |
| Finding | `bad` tint of the lines, when its layer is shown |
| Evidence of the agent | ✦, step numbers in the gutter, `ink` tint while hovered |

A new mark gets a shape first and a color second, and never changes the color of the code itself.

## Code themes

The code themes are the stylesheets of highlight.js as `svelte-highlight` ships them (IntelliJ Light, the default,
Visual Studio, GitHub, Xcode, Atom One Light). The settings of the workspace (`src/lib/stores/settings.svelte.ts`)
load the chosen one. To offer another theme, add it to `codeThemes`. The query editor (Monaco) keeps its own theme.

## Type and shape

- Three sizes: `text-label` (11 px) for headers and small labels, `text-ui` (12 px) for the interface, `text-body`
  (13 px) for text to read and code.
- Headers of panels and sections: `text-label font-semibold tracking-wider uppercase text-ink-muted`.
- Two radii: `rounded` for controls, `rounded-md` for popovers, menus and dialogs. `rounded-full` only for dots and
  chips.
- Panels are flat: separated by lines, not by cards on a gray ground.

## Building blocks

The workspace uses the components in `src/lib/components/ide` before it writes new markup:

| Component | Use it for |
|-----------|------------|
| `Button` | `ghost` in a row of text, `outline` for actions on their own, `primary` for the one main action. `pressed` for toggles |
| `IconButton` | A control that only shows an icon. Always with a label |
| `Icon` | The icons of the workspace. Add new ones to its set instead of using characters such as ◀ or × |
| `PanelHeader` | The header of a panel (Files, Findings, Outline) |
| `PanelTabs` | Tabs that switch a panel, with keyboard support |
| `Chip` | A short label in text, e.g. the code a question refers to, optionally removable |
| `Dialog` | A modal dialog with a title and a close button, on the native `<dialog>`: focus stays inside, Escape and a click next to it close it |

The marks ✦, ◆, ↗ and ⚠ stay characters, since they stand in text like letters.

## Accessibility

- Real `<button>`, `<a>` and `<input>` elements, a visible focus (`focus-visible:outline-brand`).
- Status is never only a color: every mark has a shape or a word.
- Text has a contrast of at least 4.5:1; `ink-faint` is not used for text that has to be read.
- Motion respects `prefers-reduced-motion`.
