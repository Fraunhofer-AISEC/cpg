<script lang="ts">
  import type { PageProps } from './$types';
  import { RequirementPage } from '$lib/components/pages';

  let { data }: PageProps = $props();
</script>

<RequirementPage {data} />
