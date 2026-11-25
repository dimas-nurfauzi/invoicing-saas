package io.github.dimasnurfauzi.invoicing.ai.exception;

/** 503: the AI provider isn't set up (no ANTHROPIC_API_KEY, or no OLLAMA_BASE_URL). */
public class AiNotConfiguredException extends RuntimeException {

  public AiNotConfiguredException() {
    super("AI drafting is not configured");
  }
}
