<script lang="ts">
  import type { PageProps } from './$types';
  import { ComponentsPage } from '$lib/components/pages';

  let { data }: PageProps = $props();
</script>

<ComponentsPage {data} />
