<script lang="ts">
  import { page } from '$app/state';
  import type { AnalysisProjectJSON } from '$lib/types';
  import { navigation } from '$lib/stores/navigation.svelte';

  interface Props {
    project?: AnalysisProjectJSON | null;
  }

  let { project = null }: Props = $props();

  // Function to get the last segment of a path
  const getLastPathSegment = (path: string): string => {
    if (!path) return '';
    const segments = path.split(/[/\\]/);
    return segments[segments.length - 1] || segments[segments.length - 2] || path;
  };

  // Navigation items with optional disabled state
  const navItems = $derived([
    { name: 'Dashboard', path: '/dashboard', icon: 'home', disabled: false },
    { name: 'Requirements', path: '/requirements', icon: 'clipboard-check', disabled: false },
    { name: 'Components', path: '/components', icon: 'code', disabled: false },
    { name: 'Query Interface', path: '/queries', icon: 'terminal', disabled: false },
    { name: 'Agent', path: '/chat', icon: 'sparkles', disabled: false }
  ]);

  let currentPath = $derived(page.url.pathname);
</script>

<aside
  class="flex h-full flex-col border-r border-line bg-surface transition-all duration-200 {navigation.collapsed
    ? 'w-12'
    : 'w-64'}"
>
  <div
    class="flex h-16 items-center justify-between border-b border-line {navigation.collapsed
      ? 'px-2'
      : 'px-4'}"
  >
    {#if !navigation.collapsed}
      <div class="text-xl font-semibold text-brand">Codyze</div>
    {/if}
    <button
      type="button"
      onclick={() => (navigation.collapsed = !navigation.collapsed)}
      class="flex h-8 w-8 items-center justify-center rounded-md text-ink-muted hover:bg-sunken hover:text-ink-soft"
      title={navigation.collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
      aria-label={navigation.collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
    >
      <svg
        xmlns="http://www.w3.org/2000/svg"
        class="h-5 w-5 transition-transform duration-200 {navigation.collapsed ? 'rotate-180' : ''}"
        fill="none"
        viewBox="0 0 24 24"
        stroke="currentColor"
      >
        <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M15 19l-7-7 7-7" />
      </svg>
    </button>
  </div>

  {#if project && !navigation.collapsed}
    <div class="border-b border-line p-4">
      <h2 class="text-sm font-medium text-ink-muted">PROJECT</h2>
      <div class="mt-1">
        <div class="text-lg font-semibold text-ink">
          {project.name}
        </div>
        <div class="mt-1 text-sm text-ink-muted" title={project.sourceDir}>
          {getLastPathSegment(project.sourceDir)}
        </div>
      </div>
    </div>
  {/if}

  <nav class="flex-grow {navigation.collapsed ? 'p-2' : 'p-4'}">
    <ul class="space-y-2">
      {#each navItems as item (item.path)}
        <li>
          {#if item.disabled}
            <span
              class="flex cursor-not-allowed items-center rounded-md py-2 text-sm font-medium text-ink-muted {navigation.collapsed
                ? 'justify-center px-1'
                : 'px-3'}"
              title={navigation.collapsed ? item.name : 'Not available'}
            >
              {#if !navigation.collapsed}{item.name}{/if}
            </span>
          {:else}
            <a
              href={item.path}
              title={navigation.collapsed ? item.name : undefined}
              class="flex items-center rounded-md py-2 text-sm font-medium transition-all {navigation.collapsed
                ? 'justify-center px-1'
                : 'px-3'} {currentPath.startsWith(item.path)
                ? 'bg-brand-soft text-brand'
                : 'text-ink-soft hover:text-ink'}"
            >
              <svg
                xmlns="http://www.w3.org/2000/svg"
                class={navigation.collapsed ? 'h-6 w-6' : 'mr-3 h-5 w-5'}
                fill="none"
                viewBox="0 0 24 24"
                stroke="currentColor"
              >
                {#if item.icon === 'home'}
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    d="M3 12l2-2m0 0l7-7 7 7M5 10v10a1 1 0 001 1h3m10-11l2 2m-2-2v10a1 1 0 01-1 1h-3m-6 0a1 1 0 001-1v-4a1 1 0 011-1h2a1 1 0 011 1v4a1 1 0 001 1m-6 0h6"
                  />
                {:else if item.icon === 'clipboard-check'}
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    d="M9 5H7a2 2 0 00-2 2v12a2 2 0 002 2h10a2 2 0 002-2V7a2 2 0 00-2-2h-2M9 5a2 2 0 002 2h2a2 2 0 002-2M9 5a2 2 0 012-2h2a2 2 0 012 2m-6 9l2 2 4-4"
                  />
                {:else if item.icon === 'code'}
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    d="M10 20l4-16m4 4l4 4-4 4M6 16l-4-4 4-4"
                  />
                {:else if item.icon === 'sparkles'}
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    d="M5 3v4M3 5h4M6 17v4m-2-2h4m5-16l2.286 6.857L21 12l-5.714 2.143L13 21l-2.286-6.857L5 12l5.714-2.143L13 3z"
                  />
                {:else if item.icon === 'terminal'}
                  <path
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    d="M8 9l3 3-3 3m5 0h3M5 20h14a2 2 0 002-2V6a2 2 0 00-2-2H5a2 2 0 00-2 2v12a2 2 0 002 2z"
                  />
                {/if}
              </svg>
              {#if !navigation.collapsed}
                <span>{item.name}</span>
              {/if}
            </a>
          {/if}
        </li>
      {/each}
    </ul>
  </nav>

  <div class="border-t border-line {navigation.collapsed ? 'p-2' : 'p-4'}">
    <a
      href="/new-analysis"
      title={navigation.collapsed ? 'New Project' : undefined}
      class="flex w-full items-center justify-center rounded-md bg-brand text-sm font-medium text-white hover:bg-brand-strong focus:ring-2 focus:ring-brand focus:ring-offset-2 focus:outline-none {navigation.collapsed
        ? 'p-2'
        : 'px-4 py-2'}"
    >
      <svg
        class={navigation.collapsed ? 'h-5 w-5' : 'mr-2 -ml-1 h-4 w-4'}
        fill="none"
        stroke="currentColor"
        viewBox="0 0 24 24"
      >
        <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M12 4v16m8-8H4" />
      </svg>
      {#if !navigation.collapsed}New Project{/if}
    </a>
  </div>
</aside>
