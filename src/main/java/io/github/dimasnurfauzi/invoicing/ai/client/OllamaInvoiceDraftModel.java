package io.github.dimasnurfauzi.invoicing.ai.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
 *   <li>one difference: the line amounts are typed {@code number} in what Ollama gets, not {@code
 *       string}. Forcing a quote before a number made small models emit words ("Yes", "bytes") in
 *       those fields (0% valid drafts for qwen2.5:3b, see docs/ai-evaluation.md). The numbers are
 *       read back as exact decimals and turned into the strings the shared schema expects, so
 *       nothing downstream changes and no precision is lost;
 *   <li>the caller's timeout is the request timeout; no retries here (the service decides).
 * </ul>
 *
 * Uses the JDK HTTP client: no extra dependency, and the timeout can be set per request.
 */
@Component
@ConditionalOnProperty(prefix = "app.ai", name = "provider", havingValue = "ollama")
public class OllamaInvoiceDraftModel implements InvoiceDraftModel {

  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

  /** Line fields that are decimals in strings in the shared schema; numbers for Ollama. */
  static final List<String> NUMERIC_LINE_FIELDS =
      List.of("quantity", "unitPrice", "discountPercent", "taxRatePercent");

  private final OllamaProperties props;
  private final Map<String, Object> schema;
  private final ObjectMapper objectMapper;
  private final ObjectReader exactReader;
  private final HttpClient http;

  public OllamaInvoiceDraftModel(
      OllamaProperties props, InvoiceDraftSchema schema, ObjectMapper objectMapper) {
    this.props = props;
    this.schema = withNumericLineFields(schema.asMap(), objectMapper);
    this.objectMapper = objectMapper;
    // Read model numbers as BigDecimal, never double: 0.1 stays 0.1, 1250000000 stays exact.
    this.exactReader =
        objectMapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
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

  /** A copy of the schema with the numeric line fields typed {@code number}. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> withNumericLineFields(
      Map<String, Object> schema, ObjectMapper objectMapper) {
    Map<String, Object> copy = objectMapper.convertValue(schema, Map.class);
    Map<String, Object> lineProperties =
        (Map<String, Object>)
            ((Map<String, Object>)
                    ((Map<String, Object>)
                            ((Map<String, Object>) copy.get("properties")).get("lines"))
                        .get("items"))
                .get("properties");
    for (String field : NUMERIC_LINE_FIELDS) {
      ((Map<String, Object>) lineProperties.get(field)).put("type", "number");
    }
    return copy;
  }

  /**
   * Turns numeric line fields back into plain decimal strings, as the shared schema expects. Text
   * that isn't JSON is returned unchanged: the caller reports it as invalid output.
   */
  String numbersToStrings(String content) {
    JsonNode root;
    try {
      root = exactReader.readTree(content);
    } catch (JsonProcessingException e) {
      return content;
    }
    if (root == null || !root.path("lines").isArray()) {
      return content;
    }
    for (JsonNode line : root.path("lines")) {
      if (line instanceof ObjectNode object) {
        for (String field : NUMERIC_LINE_FIELDS) {
          JsonNode value = object.get(field);
          if (value != null && value.isNumber()) {
            object.put(field, value.decimalValue().toPlainString());
          }
        }
      }
    }
    try {
      return objectMapper.writeValueAsString(root);
    } catch (JsonProcessingException e) {
      return content;
    }
  }

  Reply reply(String responseBody) {
    JsonNode json;
    try {
      json = objectMapper.readTree(responseBody);
    } catch (JsonProcessingException e) {
      throw new AiUnavailableException(e);
    }
    String text = numbersToStrings(json.path("message").path("content").asText(""));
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
