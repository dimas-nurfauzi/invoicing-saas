package io.github.dimasnurfauzi.invoicing.ai.client;

import java.time.Duration;

/**
 * The LLM behind draft extraction. One stateless request per call (retries send a fresh request
 * with the previous errors in the prompt, rather than replaying history). Implemented by {@link
 * ClaudeInvoiceDraftModel} and {@link OllamaInvoiceDraftModel}, picked by {@code app.ai.provider};
 * tests replace it with a scripted fake.
 */
public interface InvoiceDraftModel {

  /** False when the provider isn't set up (no API key / no URL); the endpoint then answers 503. */
  boolean isConfigured();

  /**
   * One request to the model.
   *
   * @param timeout the longest this call may take in total, including any retries the
   *     implementation does on its own; it is the time left of the caller's overall budget
   */
  Reply complete(String system, String user, Duration timeout);

  /**
   * @param text the model's text output (expected to be JSON), possibly empty
   * @param refused the model declined (stop reason "refusal"), even after server-side fallback
   * @param truncated output was cut off at max_tokens
   */
  record Reply(
      String text, boolean refused, boolean truncated, long inputTokens, long outputTokens) {

    public static Reply ofText(String text) {
      return new Reply(text, false, false, 0, 0);
    }

    public static Reply refusal() {
      return new Reply("", true, false, 0, 0);
    }
  }
}
