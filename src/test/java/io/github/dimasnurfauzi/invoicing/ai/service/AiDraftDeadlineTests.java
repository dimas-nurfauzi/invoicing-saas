package io.github.dimasnurfauzi.invoicing.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimasnurfauzi.invoicing.ai.client.InvoiceDraftModel;
import io.github.dimasnurfauzi.invoicing.ai.config.AiProperties;
import io.github.dimasnurfauzi.invoicing.ai.exception.AiTimeoutException;
import io.github.dimasnurfauzi.invoicing.customer.repository.CustomerRepository;
import jakarta.validation.Validation;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The total time budget across attempts. Before it, one draft could wait up to max-attempts x (SDK
 * retries + 1) x timeout (3 x 3 x 60 s = 9 minutes) for a slow or hanging model.
 */
class AiDraftDeadlineTests {

  private final ObjectMapper mapper = new ObjectMapper();

  /** A model that takes {@code delay} per call and always answers with invalid output. */
  private static final class SlowInvalidModel implements InvoiceDraftModel {
    private final Duration delay;
    private final List<Duration> timeouts = new ArrayList<>();

    SlowInvalidModel(Duration delay) {
      this.delay = delay;
    }

    @Override
    public boolean isConfigured() {
      return true;
    }

    @Override
    public Reply complete(String system, String user, Duration timeout) {
      timeouts.add(timeout);
      try {
        Thread.sleep(delay.toMillis());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return Reply.ofText("not json");
    }
  }

  private AiDraftService service(InvoiceDraftModel model, Duration timeout, Duration total) {
    AiProperties props = new AiProperties("", "m", "low", 16000, timeout, 5, total);
    return new AiDraftService(
        model,
        new InvoiceDraftSchema(mapper),
        new InvoiceDraftValidator(Validation.buildDefaultValidatorFactory().getValidator()),
        mock(CustomerRepository.class),
        mapper,
        props);
  }

  @Test
  void stopsRetryingWhenTheTotalBudgetIsSpent() {
    // 5 attempts allowed, 1.2 s each, but only 2.5 s in total: the third attempt never starts
    // (less than MIN_CALL_TIME left).
    SlowInvalidModel model = new SlowInvalidModel(Duration.ofMillis(1200));
    AiDraftService service = service(model, Duration.ofSeconds(60), Duration.ofMillis(2500));

    long start = System.nanoTime();
    assertThatThrownBy(() -> service.draft("2 kamar @1,5jt"))
        .isInstanceOf(AiTimeoutException.class);
    Duration took = Duration.ofNanos(System.nanoTime() - start);

    assertThat(model.timeouts).hasSize(2);
    assertThat(took).isLessThan(Duration.ofSeconds(4));
  }

  @Test
  void eachCallGetsAtMostWhatIsLeftOfTheBudget() {
    // 0.7 s per call, 3 s budget: calls start at about 0, 0.7, 1.4 and 2.1 s; then less than
    // MIN_CALL_TIME is left, so the fifth attempt never starts.
    SlowInvalidModel model = new SlowInvalidModel(Duration.ofMillis(700));
    AiDraftService service = service(model, Duration.ofSeconds(60), Duration.ofSeconds(3));

    assertThatThrownBy(() -> service.draft("x")).isInstanceOf(AiTimeoutException.class);

    // Never the 60 s per-call timeout: always the shrinking remainder of the 3 s budget.
    assertThat(model.timeouts).isNotEmpty();
    assertThat(model.timeouts)
        .allSatisfy(t -> assertThat(t).isLessThanOrEqualTo(Duration.ofSeconds(3)));
    for (int i = 1; i < model.timeouts.size(); i++) {
      assertThat(model.timeouts.get(i)).isLessThan(model.timeouts.get(i - 1));
    }
  }

  @Test
  void theConfiguredPerCallTimeoutStillAppliesWhenTheBudgetIsLarger() {
    SlowInvalidModel model = new SlowInvalidModel(Duration.ZERO);
    AiDraftService service = service(model, Duration.ofSeconds(20), Duration.ofSeconds(90));

    assertThatThrownBy(() -> service.draft("x")).isNotInstanceOf(AiTimeoutException.class);

    assertThat(model.timeouts)
        .hasSize(5)
        .allSatisfy(t -> assertThat(t).isEqualTo(Duration.ofSeconds(20)));
  }
}
