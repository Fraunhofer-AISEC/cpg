<script lang="ts">
  import type { Snippet } from 'svelte';
  import { Button, Icon, IconButton } from '$lib/components/ide';
  import type { McpPromptInfo } from '$lib/types';

  interface Props {
    value: string;
    onSend: () => void;
    onValueChange: (value: string) => void;
    placeholder?: string;
    disabled?: boolean;
    /** MCP prompts available for slash-command completion (e.g. typing "/suggest") */
    prompts?: McpPromptInfo[];
    onPromptSelect?: (name: string, args: Record<string, string>) => void;
    onNewChat?: () => void;
    /** Whether the agent is answering: the text can be written, but not sent, and the agent stopped */
    running?: boolean;
    onStop?: () => void;
    /** Controls in the row under the text, e.g. to choose the model */
    toolbar?: Snippet;
  }

  let {
    value,
    onSend,
    onValueChange,
    placeholder = 'Ask me anything about your codebase...',
    disabled = false,
    prompts,
    onPromptSelect,
    onNewChat,
    running = false,
    onStop,
    toolbar
  }: Props = $props();

  let textareaElement: HTMLTextAreaElement;
  /** Index of the currently highlighted prompt in the slash-command picker */
  let pickerIndex = $state(0);

  /**
   * Returns the text after the leading slash when the input matches "/word" exactly.
   */
  const slashQuery = $derived.by(() => {
    if (!prompts || prompts.length === 0) return null;
    const match = value.match(/^\/(\S*)$/);
    return match ? match[1] : null;
  });

  /** Prompts whose names contain the current slash query (case-insensitive) */
  const filteredPrompts = $derived.by(() => {
    if (slashQuery === null) return [];
    const lower = slashQuery.toLowerCase();
    return prompts!.filter((p) => p.name.toLowerCase().includes(lower));
  });

  const showPicker = $derived(filteredPrompts.length > 0);

  // The text grows the input up to this height in px, then it scrolls
  const maxHeight = 200;

  function fitHeight() {
    if (!textareaElement) return;
    textareaElement.style.height = 'auto';
    textareaElement.style.height = Math.min(textareaElement.scrollHeight, maxHeight) + 'px';
  }

  // Handles keyboard navigation for the slash-command prompt picker,
  // and sends the message on Enter.
  function handleKeyDown(e: KeyboardEvent) {
    if (showPicker) {
      if (e.key === 'ArrowDown') {
        e.preventDefault();
        pickerIndex = (pickerIndex + 1) % filteredPrompts.length;
        return;
      }
      if (e.key === 'ArrowUp') {
        e.preventDefault();
        pickerIndex = (pickerIndex - 1 + filteredPrompts.length) % filteredPrompts.length;
        return;
      }
      if (e.key === 'Enter') {
        e.preventDefault();
        selectPrompt(filteredPrompts[pickerIndex]);
        return;
      }
      if (e.key === 'Escape') {
        e.preventDefault();
        onValueChange('');
        return;
      }
    }

    // Enter while an input method composes a word confirms the word, it does not send
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      handleSend();
    }
  }

  function handleInput(e: Event) {
    const target = e.target as HTMLTextAreaElement;
    onValueChange(target.value);
    pickerIndex = 0; // reset picker selection on every keystroke
  }

  function selectPrompt(prompt: McpPromptInfo) {
    onValueChange('');
    onPromptSelect?.(prompt.name, {});
  }

  function handleSend() {
    if (value.trim() && !disabled && !running) {
      onSend();
    }
  }

  // The height follows the text, also when it is set from outside (e.g. a question about a node)
  // or cleared after sending
  $effect(() => {
    void value;
    fitHeight();
  });
</script>

<div class="relative">
  <!-- Slash-command picker: shown when user types "/..." to filter MCP prompts -->
  {#if showPicker}
    <div
      class="absolute right-0 bottom-full left-0 mb-1 overflow-hidden rounded-md border border-line bg-surface shadow-lg"
    >
      <div class="border-b border-line-soft px-2.5 py-1.5">
        <p class="text-label font-semibold tracking-wider text-ink-muted uppercase">Prompts</p>
      </div>
      <ul>
        {#each filteredPrompts as prompt, i (prompt.name)}
          <li>
            <button
              type="button"
              class="flex w-full flex-col px-2.5 py-1.5 text-left {i === pickerIndex
                ? 'bg-brand-soft'
                : 'hover:bg-canvas'}"
              onmouseenter={() => (pickerIndex = i)}
              onclick={() => selectPrompt(prompt)}
            >
              <span class="font-mono text-ui font-semibold text-ink">/{prompt.name}</span>
              {#if prompt.description}
                <span class="mt-0.5 text-label text-ink-muted">{prompt.description}</span>
              {/if}
            </button>
          </li>
        {/each}
      </ul>
    </div>
  {/if}

  <div
    class="rounded-md border border-line bg-surface focus-within:border-brand focus-within:ring-1 focus-within:ring-brand"
  >
    <textarea
      bind:this={textareaElement}
      class="block max-h-50 min-h-9 w-full resize-none border-0 bg-transparent px-2.5 pt-2 pb-1 text-body leading-snug text-ink placeholder-ink-muted outline-none focus:ring-0"
      {placeholder}
      rows="1"
      {value}
      oninput={handleInput}
      onkeydown={handleKeyDown}
    ></textarea>
    <div class="flex items-center gap-1 px-1.5 pb-1.5">
      <div class="flex min-w-0 flex-1 items-center gap-1">
        {#if toolbar}
          {@render toolbar()}
        {/if}
      </div>
      {#if onNewChat}
        <IconButton label="New chat" title="Start a new chat" onclick={onNewChat}>
          <Icon name="plus" size={14} />
        </IconButton>
      {/if}
      {#if running && onStop}
        <Button
          variant="primary"
          class="w-6 justify-center px-0"
          onclick={onStop}
          aria-label="Stop the agent"
          title="Stop the agent and keep what it found so far"
        >
          <Icon name="stop" size={12} />
        </Button>
      {:else}
        <Button
          variant="primary"
          class="w-6 justify-center px-0"
          onclick={handleSend}
          disabled={!value.trim() || disabled}
          aria-label="Send message"
          title="Send (Enter)"
        >
          <Icon name="arrow-up" size={14} />
        </Button>
      {/if}
    </div>
  </div>
</div>
