<script lang="ts">
  import type { PageProps } from './$types';
  import { AgentPage } from '$lib/components/ai-agent';

  let { data }: PageProps = $props();
</script>

<AgentPage
  result={data.result}
  providers={data.providers}
  mcpCapabilities={data.mcpCapabilities}
  skills={data.skills}
/>
