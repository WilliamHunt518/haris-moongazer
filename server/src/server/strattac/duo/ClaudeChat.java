package server.strattac.duo;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * The chatting partner's model: Claude, through the official Anthropic Java SDK.
 *
 * Settings come from the environment only: ANTHROPIC_API_KEY (required; never written anywhere), HARIS_LLM_MODEL
 * (default claude-opus-5-5) and HARIS_LLM_EFFORT (default low; "none" sends no effort setting, for models without one).
 */
public final class ClaudeChat implements DuoChat.Model {
    private static final Logger LOGGER = Logger.getLogger(ClaudeChat.class.getName());

    private final AnthropicClient client;
    private final String model;
    private final OutputConfig.Effort effort;
    private long inputTokens, outputTokens, calls;

    private ClaudeChat(AnthropicClient client, String model, OutputConfig.Effort effort) {
        this.client = client;
        this.model = model;
        this.effort = effort;
    }

    /** The model from the environment, or null when no API key is set (the chat partner is then not offered). */
    public static ClaudeChat fromEnv() {
        String key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank()) return null;
        String model = env("HARIS_LLM_MODEL", "claude-opus-5-5");
        String e = env("HARIS_LLM_EFFORT", model.contains("haiku") ? "none" : "low");
        OutputConfig.Effort effort = e.equalsIgnoreCase("none") ? null : OutputConfig.Effort.of(e.toLowerCase());
        AnthropicClient client = AnthropicOkHttpClient.builder().apiKey(key).timeout(Duration.ofSeconds(40)).maxRetries(1).build();
        LOGGER.info("Relay Rescue chat partner on, model " + model + (effort == null ? "" : ", effort " + e));
        return new ClaudeChat(client, model, effort);
    }

    @Override public String name() { return model; }

    @Override
    public String answer(String system, String prompt, List<DuoChat.ToolSpec> tools, Function<DuoChat.ToolCall, String> run) {
        MessageCreateParams.Builder b = MessageCreateParams.builder().model(model).maxTokens(2000L).system(system);
        if (effort != null) b.outputConfig(OutputConfig.builder().effort(effort).build());
        for (DuoChat.ToolSpec t : tools) {
            Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
            for (Map.Entry<String, Object> p : t.properties().entrySet()) props.putAdditionalProperty(p.getKey(), JsonValue.from(p.getValue()));
            b.addTool(Tool.builder().name(t.name()).description(t.description())
                    .inputSchema(Tool.InputSchema.builder().properties(props.build()).required(t.required()).build()).build());
        }
        b.addUserMessage(prompt);
        StringBuilder text = new StringBuilder();
        for (int round = 0; round < 3; round++) {
            Message m = client.messages().create(b.build());
            synchronized (this) {
                calls++;
                inputTokens += m.usage().inputTokens();
                outputTokens += m.usage().outputTokens();
            }
            text.setLength(0);
            List<ContentBlockParam> results = new ArrayList<>();
            for (ContentBlock block : m.content()) {
                block.text().ifPresent(t -> text.append(t.text()));
                block.toolUse().ifPresent(u -> {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> input = u._input().convert(Map.class);
                    String result = run.apply(new DuoChat.ToolCall(u.name(), input));
                    results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(u.id()).content(result).build()));
                });
            }
            if (results.isEmpty()) break;
            b.addMessage(m);
            b.addUserMessageOfContentBlockParams(results);
        }
        return text.toString();
    }

    /** Calls and tokens so far, for the server log. */
    public synchronized String usage() {
        return calls + " calls, " + inputTokens + " input and " + outputTokens + " output tokens";
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? def : v.trim();
    }
}
