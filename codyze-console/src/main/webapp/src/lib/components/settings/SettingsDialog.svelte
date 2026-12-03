<script lang="ts">
  import { codeThemes, settings } from '$lib/stores/settings.svelte';
  import { Dialog } from '$lib/components/ide';

  // A few lines of Kotlin as tokens of the highlighter: [class, text], without a class for plain text
  const sample: [string, string][][] = [
    [['comment', '// Reads the configuration of the device']],
    [
      ['meta', '@Throws'],
      ['', '(IOException::'],
      ['keyword', 'class'],
      ['', ')']
    ],
    [
      ['keyword', 'fun'],
      ['', ' '],
      ['title function_', 'load'],
      ['', '(path: '],
      ['type', 'String'],
      ['', ', retries: '],
      ['type', 'Int'],
      ['', ' = '],
      ['number', '3'],
      ['', '): '],
      ['type', 'Config'],
      ['', ' {']
    ],
    [
      ['', '  '],
      ['keyword', 'val'],
      ['', ' text = File(path).readText()']
    ],
    [
      ['', '  '],
      ['keyword', 'return'],
      ['', ' Config('],
      ['attr', 'name'],
      ['', ' = '],
      ['string', '"codyze"'],
      ['', ', '],
      ['attr', 'size'],
      ['', ' = text.length)']
    ],
    [['', '}']]
  ];
</script>

<!-- A sample in the classes of the syntax highlighter, so that it shows the chosen theme -->
{#snippet preview()}
  <!-- The line breaks of the sample are expressions, since the formatter would move literal ones -->
  <!-- eslint-disable svelte/no-useless-mustaches -->
  <pre
    class="hljs m-0 overflow-x-auto rounded border border-line bg-surface px-3 py-2 font-mono text-ui leading-5">{#each sample as line, i (i)}{#each line as [kind, text], j (j)}{#if kind}<span
            class="hljs-{kind}">{text}</span
          >{:else}{text}{/if}{/each}{'\n'}{/each}</pre>
  <!-- eslint-enable svelte/no-useless-mustaches -->
{/snippet}

<Dialog open={settings.open} title="Settings" onclose={() => (settings.open = false)}>
  <div class="min-h-0 space-y-3 overflow-y-auto p-4">
    <fieldset>
      <legend class="mb-1 text-label font-semibold tracking-wider text-ink-muted uppercase">
        Code theme
      </legend>
      <p class="mb-2 text-ui text-ink-muted">
        The colors of the code, from the themes of highlight.js. The marks of the analysis keep
        their look in every theme.
      </p>
      <div class="grid grid-cols-2 gap-1.5">
        {#each codeThemes as theme (theme.id)}
          {@const chosen = settings.codeTheme === theme.id}
          <label
            class="flex cursor-pointer flex-col rounded border px-2.5 py-1.5 has-focus-visible:outline-2 has-focus-visible:outline-brand {chosen
              ? 'border-brand bg-brand-soft'
              : 'border-line-strong hover:border-ink-faint'}"
          >
            <input
              type="radio"
              name="code-theme"
              class="sr-only"
              value={theme.id}
              checked={chosen}
              onchange={() => settings.setCodeTheme(theme.id)}
            />
            <span class="text-ui font-medium {chosen ? 'text-brand' : 'text-ink'}"
              >{theme.label}</span
            >
          </label>
        {/each}
      </div>
    </fieldset>

    {@render preview()}
  </div>
</Dialog>
