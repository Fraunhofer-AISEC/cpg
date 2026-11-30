<script lang="ts">
  import type { LayoutProps } from './$types';
  import { AppShell } from '$lib/components/pages';

  let { data, children }: LayoutProps = $props();
</script>

<AppShell project={data.project}>{@render children()}</AppShell>
