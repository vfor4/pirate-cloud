package agent.llm;

import agent.message.Block;
import agent.message.Msg;
import agent.tools.ToolSpec;
import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Translates between our small message types and the SDK's. No other class needs to know the SDK's types. */
final class SdkMapper {

    static final JsonMapper JSON = ObjectMappers.jsonMapper();
    private static final TypeReference<List<ContentBlockParam>> BLOCKS = new TypeReference<>() {};

    private final String model;
    private final String effort;
    private final long maxOutputTokens;

    SdkMapper(String model, String effort, long maxOutputTokens) {
        this.model = model;
        this.effort = effort;
        this.maxOutputTokens = maxOutputTokens;
    }

    // ---- to the API ----

    /**
     * The API reads a request as tools, then system prompt, then messages, and caches the longest start it has seen
     * before. One cache mark sits after the system prompt, a second one moves along with the end of the conversation.
     */
    MessageCreateParams toParams(LlmRequest request) {
        var cache = CacheControlEphemeral.builder().build();
        var params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxOutputTokens)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(effort)).build())
                // Without this, thinking blocks arrive empty and the Inspector has nothing to show.
                .thinking(ThinkingConfigAdaptive.builder().display(ThinkingConfigAdaptive.Display.SUMMARIZED).build())
                .systemOfTextBlockParams(
                        List.of(TextBlockParam.builder().text(request.system()).cacheControl(cache).build()))
                .messages(request.messages().stream().map(SdkMapper::toParam).toList())
                .cacheControl(cache);
        for (ToolSpec tool : request.tools()) {
            params.addTool(Tool.builder()
                    .name(tool.name())
                    .description(tool.description())
                    .inputSchema(JSON.convertValue(tool.inputSchema(), Tool.InputSchema.class))
                    .build());
        }
        return params.build();
    }

    private static MessageParam toParam(Msg message) {
        return switch (message) {
            case Msg.User user ->
                MessageParam.ofUserOfContentBlockParams(user.blocks().stream().map(SdkMapper::toParam).toList());
            case Msg.Reminder reminder -> MessageParam.ofSystem(reminder.text());
            case Msg.Assistant assistant ->
                MessageParam.ofAssistantOfContentBlockParams(JSON.convertValue(assistant.raw(), BLOCKS));
        };
    }

    private static ContentBlockParam toParam(Block block) {
        return switch (block) {
            case Block.Text text ->
                ContentBlockParam.ofText(TextBlockParam.builder().text(text.text()).build());
            case Block.ToolResult result -> ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                    .toolUseId(result.toolUseId())
                    .content(result.text())
                    .isError(result.isError())
                    .build());
            case Block.Thinking b -> throw notFromUser(b);
            case Block.ToolUse b -> throw notFromUser(b);
            case Block.Other b -> throw notFromUser(b);
        };
    }

    private static IllegalArgumentException notFromUser(Block block) {
        return new IllegalArgumentException("A user message cannot contain " + block);
    }

    // ---- from the API ----

    Msg.Assistant toAssistant(Message message) {
        // toParam() gives the form the API accepts as input. From here on, we store it and never touch it again.
        ArrayNode raw = JSON.<JsonNode>valueToTree(message.toParam()).withArray("content");
        List<Block> blocks = new ArrayList<>(message.content().stream().map(SdkMapper::toBlock).toList());
        // An answer that hit the output limit may end in a half-finished block, which the API would not take back.
        while (!raw.isEmpty() && isUnfinished(raw.get(raw.size() - 1))) {
            raw.remove(raw.size() - 1);
            blocks.removeLast();
        }
        return new Msg.Assistant(List.copyOf(blocks), raw);
    }

    private static boolean isUnfinished(JsonNode block) {
        return switch (block.path("type").asText()) {
            case "thinking" -> block.path("signature").asText().isEmpty();
            case "text" -> block.path("text").asText().isEmpty();
            default -> false;
        };
    }

    private static Block toBlock(ContentBlock block) {
        if (block.isText()) return new Block.Text(block.asText().text());
        if (block.isThinking()) return new Block.Thinking(block.asThinking().thinking());
        if (block.isToolUse()) {
            var use = block.asToolUse();
            return new Block.ToolUse(use.id(), use.name(), JSON.valueToTree(use._input()));
        }
        return new Block.Other(JSON.valueToTree(block).path("type").asText("unknown"));
    }

    static StopReason toStopReason(Message message) {
        String name = message.stopReason().map(Object::toString).orElse("missing");
        try {
            return StopReason.valueOf(name.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return StopReason.UNKNOWN;
        }
    }

    static String stopDetail(Message message) {
        if (toStopReason(message) == StopReason.UNKNOWN) {
            return message.stopReason().map(Object::toString).orElse("missing");
        }
        return message.stopDetails()
                .flatMap(details -> details.category().map(Object::toString))
                .orElse("");
    }
}
