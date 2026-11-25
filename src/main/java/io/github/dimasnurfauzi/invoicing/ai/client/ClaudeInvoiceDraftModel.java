package io.github.dimasnurfauzi.invoicing.ai.client;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.RequestOptions;
import com.anthropic.core.Timeout;
import com.anthropic.errors.AnthropicException;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlock;
import com.anthropic.models.beta.messages.MessageCreateParams;
import io.github.dimasnurfauzi.invoicing.ai.config.AiProperties;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiNotConfiguredException;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiUnavailableException;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftSchema;
import java.time.Duration;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * {@link InvoiceDraftModel} on the Claude API (official Java SDK, beta messages endpoint):
 *
 * <ul>
 *   <li>structured output: {@code output_config.format} = the draft JSON schema, so the reply is
 *       JSON in that shape (still re-validated by the caller: output is untrusted);
 *   <li>effort from config (default {@code low}: a short extraction task);
 *   <li>server-side refusal fallback ({@code fallbacks: "default"}): if a safety classifier
 *       declines, the API retries on a fallback model before we see a refusal;
 *   <li>SDK retries 429/5xx/connection errors once; the caller's timeout covers both tries, so each
 *       try gets half of it.
 * </ul>
 *
 * The client is created only when an API key is configured. Active when {@code app.ai.provider} is
 * {@code claude} (the default); {@link OllamaInvoiceDraftModel} is the local alternative.
 */
@Component
@ConditionalOnProperty(
    prefix = "app.ai",
    name = "provider",
    havingValue = "claude",
    matchIfMissing = true)
public class ClaudeInvoiceDraftModel implements InvoiceDraftModel {

  static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";

  /** Retries the SDK does on its own (429, 5xx, connection errors). */
  static final int SDK_RETRIES = 1;

  private final AiProperties props;
  private final BetaJsonOutputFormat format;
  private final AnthropicClient client;

  public ClaudeInvoiceDraftModel(AiProperties props, InvoiceDraftSchema schema) {
    this.props = props;
    BetaJsonOutputFormat.Schema.Builder schemaBuilder = BetaJsonOutputFormat.Schema.builder();
    schema
        .asMap()
        .forEach((key, value) -> schemaBuilder.putAdditionalProperty(key, JsonValue.from(value)));
    this.format = BetaJsonOutputFormat.builder().schema(schemaBuilder.build()).build();
    this.client =
        props.apiKey().isEmpty()
            ? null
            : AnthropicOkHttpClient.builder()
                .apiKey(props.apiKey())
                .timeout(props.timeout())
                .maxRetries(SDK_RETRIES)
                .build();
  }

  @Override
  public boolean isConfigured() {
    return client != null;
  }

  @Override
  public Reply complete(String system, String user, Duration timeout) {
    if (client == null) {
      throw new AiNotConfiguredException();
    }
    try {
      BetaMessage message =
          client.beta().messages().create(params(system, user), requestOptions(timeout));
      String text =
          message.content().stream()
              .flatMap(block -> block.text().stream())
              .map(BetaTextBlock::text)
              .collect(Collectors.joining());
      boolean refused = message.stopReason().map(BetaStopReason.REFUSAL::equals).orElse(false);
      boolean truncated = message.stopReason().map(BetaStopReason.MAX_TOKENS::equals).orElse(false);
      return new Reply(
          text, refused, truncated, message.usage().inputTokens(), message.usage().outputTokens());
    } catch (AnthropicException e) {
      throw new AiUnavailableException(e);
    }
  }

  /** The SDK timeout is per try, so split the caller's budget over the first try and retries. */
  static RequestOptions requestOptions(Duration timeout) {
    Duration perTry = timeout.dividedBy(SDK_RETRIES + 1);
    return RequestOptions.builder().timeout(Timeout.builder().request(perTry).build()).build();
  }

  MessageCreateParams params(String system, String user) {
    return MessageCreateParams.builder()
        .model(props.model())
        .maxTokens(props.maxTokens())
        .system(system)
        .addUserMessage(user)
        .outputConfig(
            BetaOutputConfig.builder()
                .effort(BetaOutputConfig.Effort.of(props.effort()))
                .format(format)
                .build())
        .addBeta(FALLBACK_BETA)
        .fallbacksDefault()
        .build();
  }
}
