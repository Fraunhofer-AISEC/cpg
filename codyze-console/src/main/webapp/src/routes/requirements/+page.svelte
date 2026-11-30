<script lang="ts">
  import type { PageProps } from './$types';
  import { RequirementsPage } from '$lib/components/pages';

  let { data }: PageProps = $props();
</script>

<RequirementsPage {data} />
