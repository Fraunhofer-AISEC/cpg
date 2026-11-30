<script lang="ts" generics="View extends string">
  import { Icon } from '$lib/components/ide';

  /**
   * The bar at the left of the workspace that switches the view of the sidebar, like in an IDE.
   * Clicking the shown view hides the sidebar. The settings are at the bottom.
   */
  interface Props {
    views: { id: View; label: string; icon: string }[];
    /** The view the sidebar shows, null while it is hidden */
    active: View | null;
    onToggle: (view: View) => void;
    onSettings: () => void;
  }

  let { views, active, onToggle, onSettings }: Props = $props();
</script>

<nav
  class="flex w-11 shrink-0 flex-col items-center border-r border-line bg-sunken"
  aria-label="Views"
>
  {#each views as view (view.id)}
    {@const shown = active === view.id}
    <button
      type="button"
      class="flex h-11 w-11 items-center justify-center focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand {shown
        ? 'text-ink shadow-[inset_2px_0_0_var(--cz-brand)]'
        : 'text-ink-muted hover:text-ink'}"
      onclick={() => onToggle(view.id)}
      aria-label={shown ? `Hide ${view.label}` : `Show ${view.label}`}
      aria-pressed={shown}
      title={view.label}
    >
      <svg
        class="h-5 w-5"
        fill="none"
        stroke="currentColor"
        viewBox="0 0 24 24"
        stroke-width="1.6"
        aria-hidden="true"
      >
        <path stroke-linecap="round" stroke-linejoin="round" d={view.icon} />
      </svg>
    </button>
  {/each}
  <button
    type="button"
    class="mt-auto mb-1 flex h-11 w-11 items-center justify-center text-ink-muted hover:text-ink focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand"
    onclick={onSettings}
    aria-label="Settings"
    title="Settings"
  >
    <Icon name="settings" size={20} />
  </button>
</nav>
