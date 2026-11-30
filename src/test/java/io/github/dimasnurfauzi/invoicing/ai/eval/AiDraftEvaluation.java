package io.github.dimasnurfauzi.invoicing.ai.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.dimasnurfauzi.invoicing.ai.client.InvoiceDraftModel;
import io.github.dimasnurfauzi.invoicing.ai.client.OllamaInvoiceDraftModel;
import io.github.dimasnurfauzi.invoicing.ai.config.AiProperties;
import io.github.dimasnurfauzi.invoicing.ai.config.OllamaProperties;
import io.github.dimasnurfauzi.invoicing.ai.dto.AiDraftResponse;
import io.github.dimasnurfauzi.invoicing.ai.service.AiDraftService;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftSchema;
import io.github.dimasnurfauzi.invoicing.ai.service.InvoiceDraftValidator;
import io.github.dimasnurfauzi.invoicing.customer.repository.CustomerRepository;
import jakarta.validation.Validation;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Measures AI drafts against {@code ai/eval/cases.json} (synthetic requests with known answers),
 * through the real pipeline: prompt, model, schema check, validator, bounded retries, total time
 * budget. No database: customer matching is stubbed, everything else is production code.
 *
 * <p>Opt-in, never part of {@code ./mvnw verify} (it needs a running Ollama and takes minutes):
 *
 * <pre>
 * ./mvnw test -Dtest=AiDraftEvaluation -Dai.eval=true \
 *     -Dai.eval.models=qwen2.5:0.5b,qwen2.5:1.5b,qwen2.5:3b -Dai.eval.url=http://localhost:11434
 * </pre>
 *
 * Writes {@code target/ai-eval/<model>.md} (per case) and {@code target/ai-eval/summary.md}.
 */
@EnabledIfSystemProperty(named = "ai.eval", matches = "true")
class AiDraftEvaluation {

  private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Jakarta");
  private static final Path OUT = Path.of("target", "ai-eval");

  private final ObjectMapper mapper = new ObjectMapper();
  private final InvoiceDraftSchema schema = new InvoiceDraftSchema(mapper);
  private final InvoiceDraftValidator validator =
      new InvoiceDraftValidator(Validation.buildDefaultValidatorFactory().getValidator());

  /** Counts calls and tokens around the real model. */
  private static final class Metered implements InvoiceDraftModel {
    private final InvoiceDraftModel delegate;
    int calls;
    long inputTokens;
    long outputTokens;

    Metered(InvoiceDraftModel delegate) {
      this.delegate = delegate;
    }

    @Override
    public boolean isConfigured() {
      return delegate.isConfigured();
    }

    @Override
    public Reply complete(String system, String user, Duration timeout) {
      calls++;
      Reply reply = delegate.complete(system, user, timeout);
      inputTokens += reply.inputTokens();
      outputTokens += reply.outputTokens();
      return reply;
    }
  }

  record CaseResult(
      String id,
      List<String> tags,
      String outcome,
      int calls,
      long millis,
      int correct,
      int total,
      List<String> wrong) {
    boolean valid() {
      return outcome.equals("valid");
    }

    boolean exact() {
      return valid() && correct == total;
    }
  }

  @Test
  void evaluate() throws IOException {
    String url = System.getProperty("ai.eval.url", "http://localhost:11434");
    List<String> models = List.of(System.getProperty("ai.eval.models", "qwen2.5:1.5b").split(","));
    JsonNode cases = loadCases();
    Files.createDirectories(OUT);

    StringBuilder summary = new StringBuilder();
    summary.append(
        "| Model | Valid draft | Valid on 1st try | All fields right | Field accuracy |");
    summary.append(" Calls/draft | p50 | p95 |\n");
    summary.append("|---|---|---|---|---|---|---|---|\n");

    for (String modelName : models) {
      List<CaseResult> results = run(url, modelName.trim(), cases);
      writeDetails(modelName.trim(), results);
      summary.append(summaryRow(modelName.trim(), results)).append('\n');
      System.out.println(summaryRow(modelName.trim(), results));
    }
    Files.writeString(OUT.resolve("summary.md"), summary.toString());
    System.out.println("\n" + summary);
    assertThat(Files.exists(OUT.resolve("summary.md"))).isTrue();
  }

  private JsonNode loadCases() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/ai/eval/cases.json")) {
      return mapper.readTree(in).path("cases");
    }
  }

  private List<CaseResult> run(String url, String modelName, JsonNode cases) {
    AiProperties props =
        new AiProperties("", "-", "low", 16000, Duration.ofSeconds(60), 3, Duration.ofSeconds(90));
    InvoiceDraftModel ollama =
        new OllamaInvoiceDraftModel(new OllamaProperties(url, modelName, 4096), schema, mapper);

    // Warm-up: the first call loads the model into memory; don't count that in latency.
    try {
      newService(new Metered(ollama), props).draft("1 item @1rb");
    } catch (RuntimeException ignored) {
      // only loading the model
    }

    List<CaseResult> results = new ArrayList<>();
    for (JsonNode c : cases) {
      Metered metered = new Metered(ollama);
      AiDraftService service = newService(metered, props);
      LocalDate today = LocalDate.now(BUSINESS_ZONE);
      long start = System.nanoTime();
      AiDraftResponse draft = null;
      String outcome;
      try {
        draft = service.draft(c.path("text").asText());
        outcome = "valid";
      } catch (RuntimeException e) {
        outcome = e.getClass().getSimpleName().replace("Exception", "");
      }
      long millis = Duration.ofNanos(System.nanoTime() - start).toMillis();
      results.add(score(c, draft, outcome, metered.calls, millis, today));
    }
    return results;
  }

  private AiDraftService newService(InvoiceDraftModel model, AiProperties props) {
    return new AiDraftService(
        model, schema, validator, mock(CustomerRepository.class), mapper, props);
  }

  private CaseResult score(
      JsonNode c, AiDraftResponse draft, String outcome, int calls, long millis, LocalDate today) {
    List<String> tags = new ArrayList<>();
    c.path("tags").forEach(t -> tags.add(t.asText()));
    JsonNode expectedLines = c.path("lines");
    int total = 5 + 4 * expectedLines.size();
    if (draft == null) {
      return new CaseResult(
          c.path("id").asText(), tags, outcome, calls, millis, 0, total, List.of("no draft"));
    }

    LocalDate issue =
        c.path("issueDate").isNull() ? today : LocalDate.parse(c.path("issueDate").asText());
    String due = c.path("due").isNull() ? "+30" : c.path("due").asText();
    LocalDate expectedDue =
        due.startsWith("+")
            ? issue.plusDays(Long.parseLong(due.substring(1)))
            : LocalDate.parse(due);

    List<String> wrong = new ArrayList<>();
    check(
        wrong,
        "customer",
        c.path("customer").asText().trim().toLowerCase(Locale.ROOT),
        draft.customerName().trim().toLowerCase(Locale.ROOT));
    check(wrong, "currency", c.path("currency").asText(), draft.currency());
    check(wrong, "issueDate", issue, draft.issueDate());
    check(wrong, "dueDate", expectedDue, draft.dueDate());
    check(wrong, "lineCount", expectedLines.size(), draft.lines().size());
    String[] names = {"quantity", "unitPrice", "discountPercent", "taxRatePercent"};
    for (int i = 0; i < expectedLines.size(); i++) {
      AiDraftResponse.Line line = i < draft.lines().size() ? draft.lines().get(i) : null;
      BigDecimal[] actual =
          line == null
              ? new BigDecimal[4]
              : new BigDecimal[] {
                line.quantity(), line.unitPrice(), line.discountPercent(), line.taxRatePercent()
              };
      for (int f = 0; f < 4; f++) {
        BigDecimal expected = new BigDecimal(expectedLines.get(i).get(f).asText());
        if (actual[f] == null || expected.compareTo(actual[f]) != 0) {
          wrong.add(
              "line"
                  + (i + 1)
                  + "."
                  + names[f]
                  + ": expected "
                  + expected.toPlainString()
                  + ", got "
                  + (actual[f] == null ? "-" : actual[f].toPlainString()));
        }
      }
    }
    return new CaseResult(
        c.path("id").asText(), tags, outcome, calls, millis, total - wrong.size(), total, wrong);
  }

  private static void check(List<String> wrong, String field, Object expected, Object actual) {
    if (!expected.equals(actual)) {
      wrong.add(field + ": expected " + expected + ", got " + actual);
    }
  }

  private static String summaryRow(String model, List<CaseResult> results) {
    int n = results.size();
    long valid = results.stream().filter(CaseResult::valid).count();
    long firstTry = results.stream().filter(r -> r.valid() && r.calls() == 1).count();
    long exact = results.stream().filter(CaseResult::exact).count();
    int correct = results.stream().mapToInt(CaseResult::correct).sum();
    int total = results.stream().mapToInt(CaseResult::total).sum();
    double calls = results.stream().mapToInt(CaseResult::calls).average().orElse(0);
    List<Long> times = results.stream().map(CaseResult::millis).sorted().toList();
    return "| %s | %d/%d (%s) | %d/%d (%s) | %d/%d (%s) | %s | %.1f | %.1f s | %.1f s |"
        .formatted(
            model,
            valid,
            n,
            pct(valid, n),
            firstTry,
            n,
            pct(firstTry, n),
            exact,
            n,
            pct(exact, n),
            pct(correct, total),
            calls,
            percentile(times, 50) / 1000.0,
            percentile(times, 95) / 1000.0);
  }

  private static String pct(long part, long whole) {
    return whole == 0 ? "-" : Math.round(100.0 * part / whole) + "%";
  }

  private static long percentile(List<Long> sorted, int p) {
    if (sorted.isEmpty()) {
      return 0;
    }
    int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
    return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
  }

  private void writeDetails(String model, List<CaseResult> results) throws IOException {
    StringBuilder md = new StringBuilder("# " + model + "\n\n");
    md.append("| Case | Tags | Outcome | Calls | Time | Fields right | What was wrong |\n");
    md.append("|---|---|---|---|---|---|---|\n");
    for (CaseResult r : results) {
      md.append(
          "| %s | %s | %s | %d | %.1f s | %d/%d | %s |\n"
              .formatted(
                  r.id(),
                  String.join(", ", r.tags()),
                  r.outcome(),
                  r.calls(),
                  r.millis() / 1000.0,
                  r.correct(),
                  r.total(),
                  String.join("; ", r.wrong()).replace("|", "/")));
    }
    // Accuracy by tag shows where a model struggles (number formats, multi-line, ...).
    Map<String, int[]> byTag = new LinkedHashMap<>();
    for (CaseResult r : results) {
      for (String tag : r.tags()) {
        int[] acc = byTag.computeIfAbsent(tag, t -> new int[3]);
        acc[0] += r.correct();
        acc[1] += r.total();
        acc[2] += r.exact() ? 1 : 0;
      }
    }
    md.append("\n| Tag | Field accuracy | All fields right |\n|---|---|---|\n");
    byTag.forEach(
        (tag, acc) -> md.append("| %s | %s | %d |\n".formatted(tag, pct(acc[0], acc[1]), acc[2])));
    Files.writeString(OUT.resolve(model.replace(':', '_') + ".md"), md.toString());
  }
}
