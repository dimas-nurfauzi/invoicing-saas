package io.github.dimasnurfauzi.invoicing.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code app.ai.ollama.*}: a local model served by Ollama, used when {@code app.ai.provider} is
 * {@code ollama}. Nothing leaves the server, and there is no API key.
 *
 * @param baseUrl where Ollama listens, e.g. {@code http://ollama:11434} inside Docker Compose
 * @param model an Ollama model tag, e.g. {@code qwen2.5:1.5b}
 * @param numCtx context window in tokens; the prompt plus the draft fit well inside 4096
 */
@ConfigurationProperties("app.ai.ollama")
public record OllamaProperties(String baseUrl, String model, int numCtx) {

  public OllamaProperties {
    baseUrl = baseUrl == null ? "" : baseUrl.trim().replaceAll("/+$", "");
    if (model == null || model.isBlank()) {
      model = "qwen2.5:1.5b";
    }
    if (numCtx <= 0) {
      numCtx = 4096;
    }
  }
}
