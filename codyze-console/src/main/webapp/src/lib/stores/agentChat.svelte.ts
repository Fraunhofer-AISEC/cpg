import { ADD_LLM_CONCEPTS_TOOL, applyConcepts, endpoints } from '$lib/api';
import { llmAgent, type StreamingCallbacks } from '$lib/services/llmAgent';
import { agentSession } from '$lib/stores/agentSession.svelte';
import type {
  ChatMessage,
  ConceptSuggestionItem,
  ContextUsageJSON,
  LLMConcept,
  LLMMessage,
  Model,
  ToolActivity
} from '$lib/types';

const SUGGEST_LLM_CONCEPTS_TOOL = 'cpg_suggest_llm_concepts_and_operations';

const storageKey = 'codyze-agent-state';

/** What is kept of a conversation while the tab of the browser is open. */
interface PersistedState {
  messages: ChatMessage[];
  suggestions: ConceptSuggestionItem[];
  selectedClient: string | null;
  selectedModel: string | null;
  sessionId: string | null;
}

const emptyState: PersistedState = {
  messages: [],
  suggestions: [],
  selectedClient: null,
  selectedModel: null,
  sessionId: null
};

function loadPersistedState(): PersistedState {
  if (typeof window === 'undefined') return emptyState;
  const stored = sessionStorage.getItem(storageKey);
  if (!stored) return emptyState;
  try {
    const parsed = JSON.parse(stored);
    return {
      messages: parsed.messages.map(
        (msg: Omit<ChatMessage, 'timestamp'> & { timestamp: string }) => ({
          ...msg,
          timestamp: new Date(msg.timestamp)
        })
      ),
      suggestions: parsed.suggestions ?? [],
      selectedClient: parsed.selectedClient ?? null,
      selectedModel: parsed.selectedModel ?? null,
      sessionId: parsed.sessionId ?? null
    };
  } catch {
    return emptyState;
  }
}

/** A unique ID for a message, also for several messages created in the same millisecond. */
function newId(): string {
  return typeof crypto !== 'undefined' && 'randomUUID' in crypto
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function isConceptSuggestion(
  toolName: string | undefined,
  content: unknown
): content is LLMConcept {
  return (
    toolName === SUGGEST_LLM_CONCEPTS_TOOL &&
    content != null &&
    typeof content === 'object' &&
    'operations' in content &&
    'properties' in content
  );
}

/**
 * The conversation with the agent: the messages, what it streams while it answers, the model it
 * uses and its session on the server. The conversation is kept while the tab of the browser is
 * open.
 */
class AgentChat {
  messages = $state<ChatMessage[]>([]);
  /**
   * The concept suggestions of the agent that have not been applied yet. They are shown in the
   * timeline at the last tool result that suggested a concept
   */
  suggestions = $state<ConceptSuggestionItem[]>([]);
  currentMessage = $state('');
  isLoading = $state(false);
  streamingContent = $state('');
  streamingReasoning = $state('');
  /** How full the context window of the model was in its latest request */
  contextUsage = $state<ContextUsageJSON | null>(null);
  /** The tool call the agent is running, until its result arrives */
  activity = $state<ToolActivity | null>(null);
  selectedClient = $state<string | null>(null);
  selectedModelName = $state<string | null>(null);
  sessionId = $state<string | null>(null);

  // The reasoning of the model before the tool calls it is running, for the first of their results
  private roundReasoning: string | undefined;
  private abortController: AbortController | null = null;

  constructor() {
    const persisted = loadPersistedState();
    this.messages = persisted.messages;
    this.suggestions = persisted.suggestions;
    this.selectedClient = persisted.selectedClient;
    this.selectedModelName = persisted.selectedModel;
    this.sessionId = persisted.sessionId;
  }

  /** Writes the conversation to the storage of the tab. */
  persist() {
    if (typeof window === 'undefined') return;
    sessionStorage.setItem(
      storageKey,
      JSON.stringify({
        messages: this.messages,
        suggestions: this.suggestions,
        selectedClient: this.selectedClient,
        selectedModel: this.selectedModelName,
        sessionId: this.sessionId
      })
    );
  }

  /** The selected model among [models], or null if it is not (or no longer) available. */
  selectedModel(models: Model[]): Model | null {
    return (
      models.find((m) => m.client === this.selectedClient && m.model === this.selectedModelName) ??
      null
    );
  }

  /** Selects the first of [models] if the selected one is not among them. */
  ensureModel(models: Model[]) {
    if (this.selectedModel(models)) return;
    this.selectedClient = models[0]?.client ?? null;
    this.selectedModelName = models[0]?.model ?? null;
  }

  selectModel(model: Model) {
    this.selectedClient = model.client;
    this.selectedModelName = model.model;
  }

  /** Starts a new conversation, ending the one on the server. */
  reset() {
    this.abortController?.abort();
    this.abortController = null;
    // The server keeps the history of a session until it is deleted
    if (this.sessionId) {
      llmAgent
        .deleteSession(this.sessionId)
        .catch((e) => console.warn('Could not delete the chat session on the server:', e));
    }
    this.sessionId = null;
    this.messages = [];
    this.currentMessage = '';
    this.streamingContent = '';
    this.streamingReasoning = '';
    this.roundReasoning = undefined;
    this.contextUsage = null;
    this.suggestions = [];
    this.activity = null;
    this.isLoading = false;
  }

  /** Stops the running question, keeping its steps and what the agent wrote so far. */
  stop() {
    if (!this.isLoading) return;
    this.abortController?.abort();
    this.abortController = null;
    this.finishAnswer();
  }

  /** Sends the current message, with the code it refers to as context. */
  async send(model: Model | null, context?: string, contextLabel?: string) {
    if (!this.currentMessage.trim() || !model) return;

    this.addMessage({
      role: 'user',
      content: this.currentMessage,
      context,
      contextLabel
    });
    this.currentMessage = '';
    this.startAnswer();

    try {
      // The earlier questions and answers, without the steps that led to them: the results of the
      // tool calls, sent as text, are taken by the model for its own words, and it writes tool
      // calls as text instead of calling the tools. The answers cite the nodes they rely on. Errors
      // are not the model's words either
      const llmMessages: LLMMessage[] = this.messages
        .filter(
          (msg) =>
            msg.contentType !== 'tool-result' &&
            msg.contentType !== 'narration' &&
            msg.contentType !== 'error'
        )
        .map((msg) => ({
          role: msg.role as 'user' | 'assistant',
          content: msg.context
            ? `${msg.content}\n\n(This refers to the code selected by the user: ${msg.context})`
            : msg.content
        }));
      await this.ask(model, llmMessages);
    } catch (error) {
      this.addError(messageOf(error));
      this.streamingContent = '';
    }
  }

  /** Asks the agent with a prompt of the MCP server, resolved with the given arguments. */
  async sendPrompt(model: Model | null, name: string, args: Record<string, string>) {
    if (!model) return;
    try {
      const res = await fetch(endpoints.mcpPrompt(name), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(args)
      });
      if (!res.ok) {
        this.addError(`Could not resolve the prompt "${name}" (HTTP ${res.status}).`);
        return;
      }
      const resolved: { role: string; content: string }[] = await res.json();

      const userMessage = resolved.find((m) => m.role === 'user');
      if (!userMessage) return;

      this.addMessage({ role: 'user', content: userMessage.content });
      this.startAnswer();
      await this.ask(
        model,
        resolved.map((m) => ({ role: m.role as 'user' | 'assistant', content: m.content }))
      );
    } catch (error) {
      this.addError(`Could not resolve the prompt "${name}": ${messageOf(error)}`);
    }
  }

  /** Adds the accepted concept suggestions to the graph with the tool of the MCP server. */
  async applySuggestions(accepted: ConceptSuggestionItem[]) {
    const available =
      agentSession.mcpCapabilities?.tools.some((t) => t.name === ADD_LLM_CONCEPTS_TOOL) ?? false;
    if (!available) {
      this.addError(
        `Tool "${ADD_LLM_CONCEPTS_TOOL}" is not available. Make sure the MCP server provides this tool.`
      );
      return;
    }
    try {
      const result = await applyConcepts(accepted.map((item) => item.suggestion));
      this.addMessage({
        role: 'assistant',
        content: '',
        contentType: 'tool-result',
        toolResult: { toolName: ADD_LLM_CONCEPTS_TOOL, content: result }
      });
      const names = [...new Set(accepted.map((item) => item.suggestion.name))].join(', ');
      this.addMessage({
        role: 'assistant',
        content: `Applied ${accepted.length} concept${accepted.length === 1 ? '' : 's'} (${names}) to the CPG.`,
        contentType: 'text'
      });
      this.suggestions = [];
    } catch (error) {
      this.addError(
        `Failed to apply concepts (called tool: "${ADD_LLM_CONCEPTS_TOOL}"): ${messageOf(error)}`
      );
    }
  }

  private addMessage(message: Omit<ChatMessage, 'id' | 'timestamp'>) {
    this.messages = [...this.messages, { ...message, id: newId(), timestamp: new Date() }];
  }

  /** Ends the run with an error, shown as such in the thread and not sent to the model. */
  private addError(content: string) {
    this.addMessage({ role: 'assistant', content, contentType: 'error' });
    this.isLoading = false;
  }

  private startAnswer() {
    this.isLoading = true;
    this.streamingContent = '';
    this.streamingReasoning = '';
    this.roundReasoning = undefined;
  }

  private async ask(model: Model, llmMessages: LLMMessage[]) {
    // A new request stops the running one
    this.abortController?.abort();
    this.abortController = new AbortController();
    const signal = this.abortController.signal;
    this.sessionId ??= await llmAgent.createSession();
    await llmAgent.chat(
      llmMessages,
      model.client,
      model.model,
      this.sessionId,
      this.callbacks(signal),
      signal
    );
  }

  // The events of a request that was stopped are ignored, e.g. the ones that already arrived
  private callbacks(signal: AbortSignal): StreamingCallbacks {
    return {
      onChunk: (chunk: string) => {
        if (signal.aborted) return;
        try {
          this.handleEvent(JSON.parse(chunk));
        } catch {
          this.streamingContent += chunk;
        }
      },
      onError: (error: string) => {
        if (signal.aborted) return;
        this.addError(error);
        this.activity = null;
        this.streamingContent = '';
      },
      onComplete: () => {
        if (signal.aborted) return;
        this.finishAnswer();
      }
    };
  }

  private handleEvent(event: {
    type: string;
    content?: unknown;
    usage?: ContextUsageJSON;
    toolName?: string;
    args?: Record<string, unknown>;
    round?: number;
  }) {
    if (event.type === 'text') {
      this.streamingContent += event.content as string;
    } else if (event.type === 'context') {
      this.contextUsage = event.usage ?? null;
    } else if (event.type === 'reasoning') {
      this.streamingReasoning += event.content as string;
    } else if (event.type === 'tool_call') {
      this.keepNarration();
      // The model reasons before each of its responses, so what arrived since the last response
      // belongs to the calls of this one
      if (this.streamingReasoning) {
        this.roundReasoning = this.streamingReasoning;
        this.streamingReasoning = '';
      }
      this.activity = {
        toolName: event.toolName ?? '',
        args: event.args ?? {},
        round: event.round
      };
    } else if (event.type === 'tool_result') {
      if (isConceptSuggestion(event.toolName, event.content)) {
        this.addSuggestion(event.content);
      }
      // Without the event of the call, e.g. from an older server, the text before the call is kept
      // when its result arrives
      this.keepNarration();
      const call = this.activity?.toolName === event.toolName ? this.activity : null;
      this.activity = null;
      // Without the event of the call, the reasoning is still the one that is streaming
      const reasoning = this.roundReasoning ?? (this.streamingReasoning || undefined);
      this.roundReasoning = undefined;
      this.streamingReasoning = '';
      this.addMessage({
        role: 'assistant',
        content: '',
        contentType: 'tool-result',
        reasoning,
        toolResult: {
          toolName: event.toolName,
          args: event.args,
          content: event.content,
          round: call?.round
        }
      });
    }
  }

  private addSuggestion(concept: LLMConcept) {
    this.suggestions = [
      ...this.suggestions,
      {
        suggestion: concept,
        status: 'pending',
        operations: concept.operations.map((op) => ({ operation: op, status: 'pending' }))
      }
    ];
  }

  // What the model wrote before a tool call belongs to its steps, not to its answer
  private keepNarration() {
    const narration = this.streamingContent.trim();
    this.streamingContent = '';
    if (!narration) return;
    this.addMessage({ role: 'assistant', content: narration, contentType: 'narration' });
  }

  // Keeps what the agent wrote for the current question as its answer, with the reasoning of the
  // model before it. The reasoning before tool calls is already kept at their results
  private finishAnswer() {
    this.activity = null;
    const reasoning = this.streamingReasoning || undefined;
    const content = this.streamingContent;
    if (content.trim().length > 0) {
      this.addMessage({ role: 'assistant', content, contentType: 'text', reasoning });
    }
    this.isLoading = false;
    this.streamingContent = '';
    this.streamingReasoning = '';
    this.roundReasoning = undefined;
  }
}

function messageOf(error: unknown): string {
  return error instanceof Error ? error.message : 'Unknown error';
}

export const agentChat = new AgentChat();
