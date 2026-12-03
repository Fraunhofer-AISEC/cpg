<script lang="ts">
  import type { Snippet } from 'svelte';
  import type { AnalysisProjectJSON } from '$lib/types';
  import { Sidebar } from '$lib/components/navigation';
  import { SettingsDialog } from '$lib/components/settings';

  /** The frame of every page: the navigation at the left and the page next to it. */
  let { project, children }: { project: AnalysisProjectJSON | null; children: Snippet } = $props();
</script>

<div class="flex h-screen bg-canvas">
  <Sidebar {project} />

  <main class="flex min-h-0 flex-1 flex-col overflow-auto">
    <div class="flex flex-1 flex-col p-6">
      {@render children()}
    </div>
  </main>
</div>

<SettingsDialog />
