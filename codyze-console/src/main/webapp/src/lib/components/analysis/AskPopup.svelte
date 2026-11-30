<script lang="ts">
  import { Icon, IconButton } from '$lib/components/ide';
  import { tick } from 'svelte';
  import { modifierLabel } from '$lib/utils/keyboard';

  /**
   * A small floating input next to the selected code, to ask the agent about it. It does not take
   * the focus away until it is clicked or its shortcut is used, so that the text can still be
   * copied.
   */
  interface Props {
    /** The place of the selection, e.g. `main.c:10–12` */
    label: string;
    /** Why asking is not possible right now, if it is not */
    disabledReason?: string | null;
    /** The position in the code area in px. The card is shown above [y] if [above] is set */
    x: number;
    y: number;
    above: boolean;
    /** Incremented to focus the input */
    focusRequest: number;
    onSubmit: (question: string) => void;
    onClose: () => void;
    /** Called when the input gets or loses the focus */
    onFocusChange?: (focused: boolean) => void;
  }

  let {
    label,
    disabledReason = null,
    x,
    y,
    above,
    focusRequest,
    onSubmit,
    onClose,
    onFocusChange
  }: Props = $props();

  let question = $state('');
  let input = $state<HTMLInputElement>();

  $effect(() => {
    if (focusRequest > 0) tick().then(() => input?.focus());
  });

  function submit() {
    const text = question.trim();
    if (text && !disabledReason) onSubmit(text);
  }
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="absolute z-40 w-[22rem] max-w-[calc(100%-1rem)] rounded-md border border-line-strong bg-surface p-1.5 text-ui shadow-lg"
  style:left="{x}px"
  style:top="{y}px"
  style:transform={above ? 'translateY(-100%)' : undefined}
  onmousedown={(e) => e.stopPropagation()}
>
  <div class="mb-1 flex items-center gap-1 text-label text-ink-muted">
    <span class="min-w-0 flex-1 truncate font-mono" title="Sent along with the question"
      >📎 {label}</span
    >
    <kbd class="shrink-0 rounded border border-line px-1 text-label text-ink-muted"
      >{modifierLabel()}K</kbd
    >
    <IconButton label="Close" title="Close (Esc)" onclick={onClose}>
      <Icon name="close" size={12} />
    </IconButton>
  </div>
  <div class="flex items-center gap-1">
    <input
      bind:this={input}
      bind:value={question}
      type="text"
      class="min-w-0 flex-1 rounded border border-line px-2 py-1 text-ui placeholder:text-ink-muted focus:border-line-strong focus:outline-none disabled:bg-canvas"
      placeholder={disabledReason ?? 'Ask the agent about this code…'}
      disabled={!!disabledReason}
      aria-label="Ask the agent about the selected code"
      onfocus={() => onFocusChange?.(true)}
      onblur={() => onFocusChange?.(false)}
      onkeydown={(e) => {
        if (e.key === 'Enter' && !e.isComposing) {
          e.preventDefault();
          submit();
        } else if (e.key === 'Escape') {
          e.preventDefault();
          e.stopPropagation();
          onClose();
        }
      }}
    />
    <button
      type="button"
      class="shrink-0 rounded bg-brand px-2 py-1 text-on-brand hover:bg-brand-strong disabled:bg-muted disabled:text-ink-muted"
      disabled={!!disabledReason || !question.trim()}
      onclick={submit}
      title="Ask the agent (Enter)"
    >
      Ask
    </button>
  </div>
</div>
