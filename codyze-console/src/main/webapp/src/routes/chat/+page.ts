import type { PageLoad } from './$types';
import type {
  AnalysisResultJSON,
  LlmProviderWithModels,
  McpCapabilities,
  SkillInfo
} from '$lib/types';
import { agentSession } from '$lib/stores/agentSession.svelte';
import { endpoints } from '$lib/api';

export const load: PageLoad = async ({ fetch }) => {
  try {
    async function loadProviders(): Promise<LlmProviderWithModels[]> {
      if (agentSession.hasCachedProviders()) return agentSession.providers;
      try {
        const res = await fetch(endpoints.chatProviders);
        if (!res.ok) return [];
        const providers: LlmProviderWithModels[] = await res.json().catch(() => []);
        agentSession.setProviders(providers);
        return providers;
      } catch {
        return [];
      }
    }

    // Without a configuration of the agent, its endpoints answer with 503. The workspace works all
    // the same, and the agent's panel says what is missing. Only answers that arrived are kept, so
    // that a failed request is tried again on the next visit
    async function loadCapabilities(): Promise<{
      mcpCapabilities: McpCapabilities | null;
      skills: SkillInfo[];
    }> {
      if (agentSession.hasCachedCapabilities()) {
        return { mcpCapabilities: agentSession.mcpCapabilities, skills: agentSession.skills };
      }
      try {
        const [capsRes, skillsRes] = await Promise.all([
          fetch(endpoints.mcpCapabilities),
          fetch(endpoints.skills)
        ]);
        const mcpCapabilities: McpCapabilities | null = capsRes.ok
          ? await capsRes.json().catch(() => null)
          : null;
        const skills: SkillInfo[] | null = skillsRes.ok
          ? await skillsRes.json().catch(() => null)
          : null;
        if (mcpCapabilities && skills) agentSession.setCapabilities(mcpCapabilities, skills);
        return { mcpCapabilities, skills: skills ?? [] };
      } catch {
        return { mcpCapabilities: null, skills: [] };
      }
    }

    const [resultRes, { mcpCapabilities, skills }, providers] = await Promise.all([
      fetch(endpoints.result),
      loadCapabilities(),
      loadProviders()
    ]);

    const result: AnalysisResultJSON | null = resultRes.ok
      ? await resultRes.json().catch(() => null)
      : null;

    return { result, mcpCapabilities, skills, providers };
  } catch (error) {
    if (error && typeof error === 'object' && 'status' in error) throw error;
    console.error('Error loading chat page:', error);
    return { result: null, mcpCapabilities: null, skills: [], providers: [] };
  }
};
