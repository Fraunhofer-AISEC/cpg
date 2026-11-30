<script lang="ts">
  import { Dialog, Icon, PanelTabs } from '$lib/components/ide';
  import type { McpCapabilities, McpToolInfo } from '$lib/types';

  interface Props {
    open: boolean;
    capabilities: McpCapabilities;
    onClose: () => void;
  }

  let { open, capabilities, onClose }: Props = $props();

  type TabId = 'mcp-tools' | 'mcp-prompts' | 'mcp-resources';
  let activeTab = $state<TabId>('mcp-tools');

  const tabs: { id: TabId; label: string }[] = [
    { id: 'mcp-tools', label: 'Tools' },
    { id: 'mcp-prompts', label: 'Prompts' },
    { id: 'mcp-resources', label: 'Resources' }
  ];

  const counts = $derived<Record<string, number>>({
    'mcp-tools': capabilities.tools.length,
    'mcp-prompts': capabilities.prompts.length,
    'mcp-resources': capabilities.resources.length
  });

  /** The parameters of a tool from its JSON schema */
  function parameters(schema: McpToolInfo['inputSchema']) {
    const required = schema?.required ?? [];
    return Object.entries(schema?.properties ?? {}).map(([name, def]) => {
      const type = (def as { type?: unknown } | null)?.type;
      return {
        name,
        type: typeof type === 'string' ? type : 'any',
        required: required.includes(name)
      };
    });
  }
</script>

{#snippet sectionTitle(title: string)}
  <p class="mb-1 text-label font-semibold tracking-wider text-ink-muted uppercase">{title}</p>
{/snippet}

{#snippet requirement(required: boolean | undefined)}
  <span class="text-label text-ink-muted">{required ? 'required' : 'optional'}</span>
{/snippet}

{#snippet empty(text: string)}
  <p class="p-4 text-ui text-ink-muted">{text}</p>
{/snippet}

<Dialog {open} title={capabilities.serverName} onclose={onClose} class="w-[40rem]">
  {#snippet meta()}
    {#if capabilities.serverVersion}
      <span class="text-ui text-ink-muted">v{capabilities.serverVersion}</span>
    {/if}
  {/snippet}

  <PanelTabs
    label="Capabilities of the MCP server"
    {tabs}
    value={activeTab}
    onchange={(id) => (activeTab = id as TabId)}
  >
    {#snippet badge(id)}
      <span class="font-normal tracking-normal text-ink-muted tabular-nums">{counts[id]}</span>
    {/snippet}
  </PanelTabs>

  <div
    role="tabpanel"
    id="panel-{activeTab}"
    aria-labelledby="tab-{activeTab}"
    class="min-h-0 flex-1 overflow-y-auto"
  >
    {#if activeTab === 'mcp-tools'}
      <ul class="divide-y divide-line-soft">
        {#each capabilities.tools as tool (tool.name)}
          {@const params = parameters(tool.inputSchema)}
          <li>
            {#if params.length > 0}
              <details class="group">
                <summary
                  class="flex cursor-pointer list-none gap-2 px-4 py-2 hover:bg-canvas focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-brand"
                >
                  <Icon
                    name="chevron-right"
                    size={12}
                    class="mt-0.5 text-ink-muted transition-transform group-open:rotate-90 motion-reduce:transition-none"
                  />
                  {@render toolHead(tool, params.length)}
                </summary>
                <div class="pr-4 pb-2 pl-9">
                  {@render sectionTitle('Parameters')}
                  <ul class="space-y-0.5">
                    {#each params as param (param.name)}
                      <li class="flex items-baseline gap-2">
                        <span class="font-mono text-ui text-ink">{param.name}</span>
                        <span class="font-mono text-ui text-ink-muted">{param.type}</span>
                        {@render requirement(param.required)}
                      </li>
                    {/each}
                  </ul>
                </div>
              </details>
            {:else}
              <div class="flex gap-2 py-2 pr-4 pl-9">{@render toolHead(tool, 0)}</div>
            {/if}
          </li>
        {:else}
          {@render empty('No tools registered.')}
        {/each}
      </ul>
    {:else if activeTab === 'mcp-prompts'}
      <ul class="divide-y divide-line-soft">
        {#each capabilities.prompts as prompt (prompt.name)}
          <li class="px-4 py-2">
            <p class="font-mono text-ui text-ink">{prompt.name}</p>
            {#if prompt.description}
              <p class="text-ui text-ink-muted">{prompt.description}</p>
            {/if}
            {#if prompt.arguments?.length}
              <div class="mt-1.5">
                {@render sectionTitle('Arguments')}
                <ul class="space-y-0.5">
                  {#each prompt.arguments as arg (arg.name)}
                    <li class="flex items-baseline gap-2">
                      <span class="font-mono text-ui text-ink">{arg.name}</span>
                      {@render requirement(arg.required)}
                      {#if arg.description}
                        <span class="truncate text-ui text-ink-muted">{arg.description}</span>
                      {/if}
                    </li>
                  {/each}
                </ul>
              </div>
            {/if}
          </li>
        {:else}
          {@render empty('No prompts registered.')}
        {/each}
      </ul>
    {:else}
      <ul class="divide-y divide-line-soft">
        {#each capabilities.resources as resource (resource.uri)}
          <li class="px-4 py-2">
            <p class="flex items-baseline gap-2">
              <span class="min-w-0 truncate font-mono text-ui text-ink">{resource.uri}</span>
              {#if resource.mimeType}
                <span class="shrink-0 font-mono text-label text-ink-muted">{resource.mimeType}</span
                >
              {/if}
            </p>
            {#if resource.name}
              <p class="text-ui text-ink-soft">{resource.name}</p>
            {/if}
            {#if resource.description}
              <p class="text-ui text-ink-muted">{resource.description}</p>
            {/if}
          </li>
        {:else}
          {@render empty('No resources registered.')}
        {/each}
      </ul>
    {/if}
  </div>
</Dialog>

{#snippet toolHead(tool: McpToolInfo, paramCount: number)}
  <div class="min-w-0 flex-1">
    <p class="flex items-baseline gap-2">
      <span class="font-mono text-ui text-ink">{tool.name}</span>
      {#if paramCount > 0}
        <span class="text-label text-ink-muted tabular-nums"
          >{paramCount} param{paramCount === 1 ? '' : 's'}</span
        >
      {/if}
    </p>
    {#if tool.description}
      <p class="line-clamp-2 text-ui text-ink-muted group-open:line-clamp-none">
        {tool.description}
      </p>
    {/if}
  </div>
{/snippet}
