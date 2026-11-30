import type { McpCapabilities, SkillInfo, LlmProviderWithModels } from '$lib/types';

class AgentSession {
  mcpCapabilities = $state<McpCapabilities | null>(null);
  skills = $state<SkillInfo[]>([]);
  showMcpModal = $state(false);
  providers = $state<LlmProviderWithModels[]>([]);
  private providersLoaded = false;

  init(mcpCapabilities: McpCapabilities | null, skills: SkillInfo[]) {
    this.mcpCapabilities = mcpCapabilities;
    this.skills = skills;
  }

  /**
   * The capabilities of the MCP server and the skills, as the server read them when it started.
   * They only change with a restart of the server, so they are loaded once.
   */
  private capabilitiesLoaded = false;

  hasCachedCapabilities(): boolean {
    return this.capabilitiesLoaded;
  }

  setCapabilities(mcpCapabilities: McpCapabilities, skills: SkillInfo[]) {
    this.init(mcpCapabilities, skills);
    this.capabilitiesLoaded = true;
  }

  hasCachedProviders(): boolean {
    return this.providersLoaded;
  }

  setProviders(providers: LlmProviderWithModels[]) {
    this.providers = providers;
    this.providersLoaded = true;
  }

  openMcpModal = () => {
    this.showMcpModal = true;
  };
  closeMcpModal = () => {
    this.showMcpModal = false;
  };
}

export const agentSession = new AgentSession();
