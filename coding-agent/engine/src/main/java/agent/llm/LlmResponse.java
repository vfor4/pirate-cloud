package agent.llm;

import agent.message.Msg;

/** @param stopDetail more about the stop reason, for example the refusal category. May be empty. */
public record LlmResponse(Msg.Assistant message, StopReason stop, String stopDetail, Usage usage) {}
