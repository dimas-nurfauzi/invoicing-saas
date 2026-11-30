package io.github.dimasnurfauzi.invoicing.ai.exception;

import java.time.Duration;

/** 504: the draft ran out of its total time budget ({@code app.ai.total-timeout}). */
public class AiTimeoutException extends RuntimeException {

  public AiTimeoutException(Duration budget) {
    super(
        "The AI took longer than %d seconds; try again later or enter the invoice manually"
            .formatted(budget.toSeconds()));
  }
}
