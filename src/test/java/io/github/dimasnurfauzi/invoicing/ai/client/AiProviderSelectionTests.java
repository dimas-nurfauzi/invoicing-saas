package io.github.dimasnurfauzi.invoicing.ai.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimasnurfauzi.invoicing.ai.config.AiConfig;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftSchema;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** {@code app.ai.provider} picks exactly one model implementation. */
class AiProviderSelectionTests {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(AiConfig.class)
          .withBean(ObjectMapper.class)
          .withBean(InvoiceDraftSchema.class)
          .withUserConfiguration(ClaudeInvoiceDraftModel.class, OllamaInvoiceDraftModel.class);

  @Test
  void claudeIsTheDefault() {
    runner.run(context -> {
      assertThat(context).hasSingleBean(InvoiceDraftModel.class);
      assertThat(context).hasSingleBean(ClaudeInvoiceDraftModel.class);
    });
  }

  @Test
  void ollamaWhenSelected() {
    runner
        .withPropertyValues("app.ai.provider=ollama", "app.ai.ollama.base-url=http://ollama:11434")
        .run(context -> {
          assertThat(context).hasSingleBean(InvoiceDraftModel.class);
          assertThat(context).hasSingleBean(OllamaInvoiceDraftModel.class);
          assertThat(context.getBean(InvoiceDraftModel.class).isConfigured()).isTrue();
        });
  }

  @Test
  void anUnknownProviderLeavesNoModelSoTheAppWontStart() {
    // A typo like "olama" must not silently fall back to another provider: AiDraftService then has
    // no InvoiceDraftModel to inject and the app fails at startup.
    runner
        .withPropertyValues("app.ai.provider=olama")
        .run(context -> assertThat(context).doesNotHaveBean(InvoiceDraftModel.class));
  }
}
