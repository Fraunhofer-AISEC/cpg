<!-- What the agent needs to work, shown in its panel while it is not configured -->
<div class="space-y-3 p-4 text-ui text-ink-soft">
  <div class="flex items-center gap-2">
    <span class="text-warn" aria-hidden="true">⚠</span>
    <h2 class="text-body font-semibold text-ink">The agent is not configured</h2>
  </div>

  <p>
    Copy <code class="rounded bg-sunken px-1 font-mono">application.conf.example</code> to
    <code class="rounded bg-sunken px-1 font-mono">application.conf</code>, configure the following
    and restart the server. Everything else in the workspace works without the agent.
  </p>

  <section class="space-y-1.5 border-t border-line pt-3">
    <h3 class="text-label font-semibold tracking-wider text-ink-muted uppercase">LLM providers</h3>
    <p>
      One or more clients, each with a <span class="font-mono">baseUrl</span> and, if the provider
      needs authentication, an <span class="font-mono">apiKeyEnv</span> that names the environment variable
      with the key. The model is selected in the agent's panel.
    </p>
    <ul class="space-y-1">
      <li>
        <span class="font-mono font-medium text-ink">vLLM, mlx</span>: local OpenAI-compatible
        endpoints, e.g. <span class="font-mono">http://localhost:8000</span>, no key needed
      </li>
      <li>
        <span class="font-mono font-medium text-ink">openai</span>: needs a key, e.g.
        <span class="font-mono">apiKeyEnv = "CODYZE_OPENAI_API_KEY"</span>
      </li>
      <li>
        <span class="font-mono font-medium text-ink">gemini</span>: needs a key, e.g.
        <span class="font-mono">apiKeyEnv = "CODYZE_GEMINI_API_KEY"</span>
      </li>
    </ul>
  </section>

  <section class="space-y-1.5 border-t border-line pt-3">
    <h3 class="text-label font-semibold tracking-wider text-ink-muted uppercase">MCP server</h3>
    <p>
      <span class="font-mono font-medium text-ink">mcp.serverUrl</span>, by default
      <span class="font-mono">http://localhost:8081/mcp</span>.
    </p>
  </section>
</div>
