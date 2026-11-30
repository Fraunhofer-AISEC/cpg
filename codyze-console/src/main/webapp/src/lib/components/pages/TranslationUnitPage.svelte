<script lang="ts">
  import type { TranslationUnitJSON, NodeJSON } from '$lib/types';
  import type { ConceptGroup } from '$lib/concepts';
  import { endpoints } from '$lib/api';
  import { CodeViewer } from '$lib/components/analysis';
  import { Button } from '$lib/components/ui';
  import { page } from '$app/state';
  import { goto } from '$app/navigation';
  import { nodeHref } from '$lib/nodeDetails';

  let {
    data
  }: {
    data: {
      translationUnit: TranslationUnitJSON;
      astNodes: NodeJSON[];
      overlayNodes: NodeJSON[];
      conceptGroups: ConceptGroup[];
    };
  } = $props();

  const line = $derived(page.url.searchParams.get('line'));
  const finding = $derived(page.url.searchParams.get('finding'));
  const kind = $derived(page.url.searchParams.get('kind'));
  const selectedNode = $derived(page.url.searchParams.get('node'));

  function navigateToNode(ref: NodeJSON) {
    const href = nodeHref(ref, page.params.componentName ?? '');
    if (href) goto(href);
  }

  async function exportConcepts() {
    const res = await fetch(endpoints.conceptExport);
    if (!res.ok) {
      console.error('Error exporting concepts');
      return;
    }
    const content = await res.text();
    const blob = new Blob([content], { type: 'text/yaml' });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = 'concepts.yaml';
    document.body.appendChild(anchor);
    anchor.click();
    document.body.removeChild(anchor);
    URL.revokeObjectURL(url);
  }
</script>

<CodeViewer
  translationUnit={data.translationUnit}
  astNodes={data.astNodes}
  overlayNodes={data.overlayNodes}
  conceptGroups={data.conceptGroups}
  highlightLine={line ? parseInt(line) : undefined}
  finding={finding ?? undefined}
  findingKind={kind ?? undefined}
  componentName={page.params.componentName}
  selectedNodeId={selectedNode ?? undefined}
  onNavigateToNode={navigateToNode}
>
  {#snippet headerActions()}
    <Button variant="primary" size="sm" onclick={exportConcepts}>Export Concepts</Button>
  {/snippet}
</CodeViewer>
