<script lang="ts">
  import type {
    AnalysisResultJSON,
    LlmProviderWithModels,
    McpCapabilities,
    Model,
    SkillInfo
  } from '$lib/types';
  import ChatInterface from './ChatInterface.svelte';
  import McpCapabilitiesModal from './McpCapabilitiesModal.svelte';
  import { agentChat } from '$lib/stores/agentChat.svelte';
  import { agentSession } from '$lib/stores/agentSession.svelte';
  import { navigation } from '$lib/stores/navigation.svelte';
  import { onMount } from 'svelte';

  /** The workspace with the agent: the code of the analysis, the inspector and the conversation. */
  interface Props {
    result: AnalysisResultJSON | null;
    providers: LlmProviderWithModels[];
    mcpCapabilities: McpCapabilities | null;
    skills: SkillInfo[];
  }

  let { result, providers, mcpCapabilities, skills }: Props = $props();

  const models = $derived(
    providers.flatMap((provider): Model[] =>
      provider.models.map((model) => ({ client: provider.name, model }))
    )
  );
  const selectedModel = $derived(agentChat.selectedModel(models));

  $effect(() => {
    agentSession.init(mcpCapabilities, skills);
  });

  // The workspace is as dense as an IDE, so the navigation of the app shows only its icons next to
  // it. It can be opened, and is as before when the page is left
  onMount(() => {
    const collapsed = navigation.collapsed;
    navigation.collapsed = true;
    return () => (navigation.collapsed = collapsed);
  });

  // A model that is no longer offered is replaced by the first one
  $effect(() => {
    agentChat.ensureModel(models);
  });

  $effect(() => {
    agentChat.persist();
  });
</script>

<!-- The agent page is an editor-like workspace that uses the whole height of the window -->
<div class="-m-6 flex h-screen min-h-0 flex-col">
  <ChatInterface
    messages={agentChat.messages}
    currentMessage={agentChat.currentMessage}
    isLoading={agentChat.isLoading}
    streamingContent={agentChat.streamingContent}
    contextUsage={agentChat.contextUsage}
    activity={agentChat.activity}
    {models}
    {selectedModel}
    analysisResult={result}
    bind:suggestions={agentChat.suggestions}
    onApplySuggestions={(accepted) => agentChat.applySuggestions(accepted)}
    onSendMessage={(context, label) => agentChat.send(selectedModel, context, label)}
    onReset={() => agentChat.reset()}
    onStop={() => agentChat.stop()}
    onMessageChange={(message) => (agentChat.currentMessage = message)}
    onModelSelect={(model) => agentChat.selectModel(model)}
    onPromptSelect={(name, args) => agentChat.sendPrompt(selectedModel, name, args)}
  />
</div>

{#if agentSession.showMcpModal && agentSession.mcpCapabilities}
  <McpCapabilitiesModal
    open
    capabilities={agentSession.mcpCapabilities}
    onClose={agentSession.closeMcpModal}
  />
{/if}
