package io.github.dimasnurfauzi.invoicing.ai.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.dimasnurfauzi.invoicing.ai.client.InvoiceDraftModel.Reply;
import io.github.dimasnurfauzi.invoicing.ai.config.OllamaProperties;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiNotConfiguredException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiUnavailableException;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftSchema;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The Ollama adapter against a tiny local HTTP server that plays Ollama's /api/chat. */
class OllamaInvoiceDraftModelTests {

  private final ObjectMapper mapper = new ObjectMapper();
  private final InvoiceDraftSchema schema = new InvoiceDraftSchema(mapper);

  private HttpServer server;
  private final AtomicReference<String> lastRequestBody = new AtomicReference<>();
  private volatile int status = 200;
  private volatile String responseBody = "{}";
  private volatile long delayMillis = 0;

  @BeforeEach
  void startFakeOllama() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/api/chat",
        exchange -> {
          lastRequestBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          try {
            Thread.sleep(delayMillis);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stopFakeOllama() {
    server.stop(0);
  }

  private OllamaInvoiceDraftModel model() {
    String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    return new OllamaInvoiceDraftModel(
        new OllamaProperties(url, "qwen2.5:1.5b", 4096), schema, mapper);
  }

  @Test
  void sendsTheSchemaAsFormatWithTemperatureZeroAndNoStreaming() throws Exception {
    responseBody =
        """
        {"message": {"role": "assistant", "content": "{}"}, "done_reason": "stop",
         "prompt_eval_count": 1, "eval_count": 1}
        """;

    model().complete("system prompt", "user prompt", Duration.ofSeconds(5));

    JsonNode sent = mapper.readTree(lastRequestBody.get());
    assertThat(sent.path("model").asText()).isEqualTo("qwen2.5:1.5b");
    assertThat(sent.path("stream").asBoolean(true)).isFalse();
    assertThat(sent.path("options").path("temperature").asInt(-1)).isZero();
    assertThat(sent.path("options").path("num_ctx").asInt()).isEqualTo(4096);
    assertThat(sent.path("messages").get(0).path("role").asText()).isEqualTo("system");
    assertThat(sent.path("messages").get(0).path("content").asText()).isEqualTo("system prompt");
    assertThat(sent.path("messages").get(1).path("content").asText()).isEqualTo("user prompt");
    // The shared schema, except that line amounts are numbers (see the class Javadoc).
    JsonNode format = sent.path("format");
    JsonNode lineFields = format.path("properties").path("lines").path("items").path("properties");
    for (String field : OllamaInvoiceDraftModel.NUMERIC_LINE_FIELDS) {
      assertThat(lineFields.path(field).path("type").asText()).as(field).isEqualTo("number");
    }
    assertThat(lineFields.path("description").path("type").asText()).isEqualTo("string");
    assertThat(format.path("required"))
        .isEqualTo(mapper.valueToTree(schema.asMap()).path("required"));
    // The shared schema itself is untouched (Claude and the validator still use strings).
    assertThat(
            mapper
                .valueToTree(schema.asMap())
                .path("properties")
                .path("lines")
                .path("items")
                .path("properties")
                .path("quantity")
                .path("type")
                .asText())
        .isEqualTo("string");
  }

  @Test
  void returnsTheContentAndTokenCounts() throws Exception {
    responseBody =
        """
        {"message": {"role": "assistant", "content": "{\\"lines\\": []}"}, "done_reason": "stop",
         "prompt_eval_count": 412, "eval_count": 96}
        """;

    Reply reply = model().complete("s", "u", Duration.ofSeconds(5));

    // Same JSON (re-serialized after the number conversion, so whitespace may differ).
    assertThat(mapper.readTree(reply.text())).isEqualTo(mapper.readTree("{\"lines\": []}"));
    assertThat(reply.inputTokens()).isEqualTo(412);
    assertThat(reply.outputTokens()).isEqualTo(96);
    assertThat(reply.truncated()).isFalse();
    assertThat(reply.refused()).isFalse();
  }

  @Test
  void numericLineFieldsComeBackAsExactDecimalStrings() throws Exception {
    // What a model returns with the numeric format: plain JSON numbers.
    String content =
        "{\"customerName\": \"PT X\", \"lines\": [{\"description\": \"a\", \"quantity\": 2,"
            + " \"unitPrice\": 1250000000, \"discountPercent\": 12.5, \"taxRatePercent\": 0.1}]}";
    responseBody =
        mapper.writeValueAsString(
            java.util.Map.of(
                "message", java.util.Map.of("content", content), "done_reason", "stop"));

    JsonNode line =
        mapper
            .readTree(model().complete("s", "u", Duration.ofSeconds(5)).text())
            .path("lines")
            .get(0);

    assertThat(line.path("quantity").isTextual()).isTrue();
    assertThat(line.path("quantity").asText()).isEqualTo("2");
    assertThat(line.path("unitPrice").asText()).isEqualTo("1250000000");
    assertThat(line.path("discountPercent").asText()).isEqualTo("12.5");
    assertThat(line.path("taxRatePercent").asText()).isEqualTo("0.1");
    assertThat(line.path("description").asText()).isEqualTo("a");
  }

  @Test
  void textThatIsNotJsonIsPassedThroughForTheValidatorToReject() {
    responseBody = "{\"message\": {\"content\": \"not json\"}, \"done_reason\": \"stop\"}";

    assertThat(model().complete("s", "u", Duration.ofSeconds(5)).text()).isEqualTo("not json");
  }

  @Test
  void hittingTheTokenLimitIsReportedAsTruncated() {
    responseBody =
        "{\"message\": {\"content\": \"{\\\"lines\\\": [\"}, \"done_reason\": \"length\"}";

    assertThat(model().complete("s", "u", Duration.ofSeconds(5)).truncated()).isTrue();
  }

  @Test
  void anErrorStatusIsUnavailable() {
    status = 404;
    responseBody = "{\"error\": \"model 'qwen2.5:1.5b' not found\"}";

    assertThatThrownBy(() -> model().complete("s", "u", Duration.ofSeconds(5)))
        .isInstanceOf(AiUnavailableException.class)
        .hasRootCauseMessage(
            "Ollama answered 404: {\"error\": \"model 'qwen2.5:1.5b' not found\"}");
  }

  @Test
  void theCallersTimeoutIsEnforced() {
    delayMillis = 3000;

    long start = System.nanoTime();
    assertThatThrownBy(() -> model().complete("s", "u", Duration.ofMillis(300)))
        .isInstanceOf(AiUnavailableException.class);

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
  }

  @Test
  void nothingListeningIsUnavailable() {
    int port = server.getAddress().getPort();
    server.stop(0);
    OllamaInvoiceDraftModel model =
        new OllamaInvoiceDraftModel(
            new OllamaProperties("http://127.0.0.1:" + port, "m", 4096), schema, mapper);

    assertThatThrownBy(() -> model.complete("s", "u", Duration.ofSeconds(2)))
        .isInstanceOf(AiUnavailableException.class);
  }

  @Test
  void withoutABaseUrlItIsNotConfigured() {
    OllamaInvoiceDraftModel model =
        new OllamaInvoiceDraftModel(new OllamaProperties(" ", null, 0), schema, mapper);

    assertThat(model.isConfigured()).isFalse();
    assertThatThrownBy(() -> model.complete("s", "u", Duration.ofSeconds(1)))
        .isInstanceOf(AiNotConfiguredException.class);
  }

  @Test
  void propertiesHaveSaneDefaultsAndDropTrailingSlashes() {
    OllamaProperties props = new OllamaProperties("http://ollama:11434//", null, 0);

    assertThat(props.baseUrl()).isEqualTo("http://ollama:11434");
    assertThat(props.model()).isEqualTo("qwen2.5:3b");
    assertThat(props.numCtx()).isEqualTo(4096);
  }
}
