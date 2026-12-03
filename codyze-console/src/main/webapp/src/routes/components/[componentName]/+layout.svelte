<script lang="ts">
  import type { LayoutProps } from './$types';
  import { ComponentLayout } from '$lib/components/pages';

  let { data, children }: LayoutProps = $props();
</script>

<ComponentLayout {data}>{@render children()}</ComponentLayout>
