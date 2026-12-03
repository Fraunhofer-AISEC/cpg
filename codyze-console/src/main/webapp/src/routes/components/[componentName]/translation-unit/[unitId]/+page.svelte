<script lang="ts">
  import type { PageProps } from './$types';
  import { TranslationUnitPage } from '$lib/components/pages';

  let { data }: PageProps = $props();
</script>

<TranslationUnitPage {data} />
