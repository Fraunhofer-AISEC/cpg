<script lang="ts">
  import type { PageProps } from './$types';
  import { DashboardPage } from '$lib/components/pages';

  let { data }: PageProps = $props();
</script>

<DashboardPage {data} />
