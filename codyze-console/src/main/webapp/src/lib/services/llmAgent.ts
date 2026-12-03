import ApiService from './apiService';
import type { LLMMessage } from '$lib/types';
import { ApiError, endpoints, requestJson } from '$lib/api';

export interface StreamingCallbacks {
  onChunk: (chunk: string) => void;
  onError?: (error: string) => void;
  onComplete?: () => void;
}

class LLMAgent {
  private apiService = new ApiService();

  async chat(
    messages: LLMMessage[],
    client: string,
    model: string,
    sessionId: string,
    callbacks: StreamingCallbacks,
    signal?: AbortSignal
  ): Promise<void> {
    await this.apiService.streamPost(
      endpoints.chatMessages(sessionId),
      { messages, client, model },
      callbacks.onChunk,
      callbacks.onError,
      callbacks.onComplete,
      signal
    );
  }
  async createSession(): Promise<string> {
    const { sessionId } = await requestJson<{ sessionId: string }>(endpoints.chatSessions, {
      method: 'POST'
    });
    return sessionId;
  }
  async deleteSession(sessionId: string): Promise<void> {
    const response = await fetch(endpoints.chatSession(sessionId), { method: 'DELETE' });
    if (!response.ok) throw new ApiError(response.status, response.statusText);
  }
}

export const llmAgent = new LLMAgent();
