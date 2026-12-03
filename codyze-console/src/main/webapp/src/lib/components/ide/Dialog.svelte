<script lang="ts">
  import type { Snippet } from 'svelte';
  import Icon from './Icon.svelte';
  import IconButton from './IconButton.svelte';

  /**
   * A modal dialog with a title and a close button. The native dialog keeps the focus inside,
   * closes on Escape and makes the page behind it inert; a click next to it closes it as well. The
   * content brings its own padding, so that it can also start with tabs or a list.
   */
  interface Props {
    open: boolean;
    title: string;
    /** Called whenever the dialog closes: by its button, by Escape or by a click next to it */
    onclose: () => void;
    /** Shown after the title, e.g. a version */
    meta?: Snippet;
    /** The width of the dialog */
    class?: string;
    children: Snippet;
  }

  let { open, title, onclose, meta, class: width = 'w-[34rem]', children }: Props = $props();

  let dialog: HTMLDialogElement | undefined = $state();
  const uid = $props.id();
  const titleId = `dialog-${uid}`;

  $effect(() => {
    if (!dialog) return;
    if (open && !dialog.open) dialog.showModal();
    if (!open && dialog.open) dialog.close();
  });

  // The content fills the dialog, so a click on the dialog itself is a click on its backdrop
  function onclick(e: MouseEvent) {
    if (e.target === dialog) dialog.close();
  }
</script>

<dialog
  bind:this={dialog}
  {onclose}
  {onclick}
  aria-labelledby={titleId}
  class="m-auto max-h-[80vh] max-w-[calc(100vw-2rem)] flex-col rounded-md border border-line bg-surface p-0 text-ink shadow-xl backdrop:bg-ink/40 open:flex {width}"
>
  <div class="flex h-11 shrink-0 items-center gap-2 border-b border-line pr-2 pl-4">
    <h2 id={titleId} class="truncate text-body font-semibold">{title}</h2>
    {@render meta?.()}
    <IconButton label="Close" title="Close (Esc)" class="ml-auto" onclick={() => dialog?.close()}>
      <Icon name="close" size={12} />
    </IconButton>
  </div>
  {@render children()}
</dialog>
