package io.github.dimasnurfauzi.invoicing.ai.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimasnurfauzi.invoicing.ai.config.OllamaProperties;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiNotConfiguredException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiUnavailableException;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftSchema;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * {@link InvoiceDraftModel} on a local model served by Ollama ({@code app.ai.provider=ollama}). The
 * request text never leaves the server and there are no per-request costs; the trade-off is a
 * smaller, less accurate model on CPU (see docs/ai-evaluation.md once package A3 lands).
 *
 * <ul>
 *   <li>{@code POST /api/chat}, non-streaming, temperature 0 (same input, same output);
 *   <li>{@code format} = the draft JSON schema, so Ollama constrains the output to that shape. The
 *       values are still untrusted: the caller re-validates everything;
 *   <li>the caller's timeout is the request timeout; no retries here (the service decides).
 * </ul>
 *
 * Uses the JDK HTTP client: no extra dependency, and the timeout can be set per request.
 */
@Component
@ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "ollama")
public class OllamaInvoiceDraftModel implements InvoiceDraftModel {

  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

  private final OllamaProperties props;
  private final Map<String, Object> schema;
  private final ObjectMapper objectMapper;
  private final HttpClient http;

  public OllamaInvoiceDraftModel(
      OllamaProperties props, InvoiceDraftSchema schema, ObjectMapper objectMapper) {
    this.props = props;
    this.schema = schema.asMap();
    this.objectMapper = objectMapper;
    this.http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
  }

  @Override
  public boolean isConfigured() {
    return !props.baseUrl().isEmpty();
  }

  @Override
  public Reply complete(String system, String user, Duration timeout) {
    if (!isConfigured()) {
      throw new AiNotConfiguredException();
    }
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(props.baseUrl() + "/api/chat"))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body(system, user)))
            .build();
    HttpResponse<String> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      throw new AiUnavailableException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AiUnavailableException(e);
    }
    if (response.statusCode() != 200) {
      // Ollama's error body names the problem (e.g. model not pulled); it contains no user text.
      throw new AiUnavailableException(
          new IOException("Ollama answered " + response.statusCode() + ": " + response.body()));
    }
    return reply(response.body());
  }

  String body(String system, String user) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", props.model());
    body.put(
        "messages",
        List.of(
            Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
    body.put("stream", false);
    body.put("format", schema);
    body.put("options", Map.of("temperature", 0, "num_ctx", props.numCtx()));
    try {
      return objectMapper.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Could not build the Ollama request", e);
    }
  }

  Reply reply(String responseBody) {
    JsonNode json;
    try {
      json = objectMapper.readTree(responseBody);
    } catch (JsonProcessingException e) {
      throw new AiUnavailableException(e);
    }
    String text = json.path("message").path("content").asText("");
    // "length" = hit the token limit (num_predict / context): the JSON is cut off.
    boolean truncated = "length".equals(json.path("done_reason").asText(""));
    return new Reply(
        text,
        false,
        truncated,
        json.path("prompt_eval_count").asLong(0),
        json.path("eval_count").asLong(0));
  }
}
