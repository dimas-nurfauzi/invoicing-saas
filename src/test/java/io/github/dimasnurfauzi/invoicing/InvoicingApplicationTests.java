package io.github.dimasnurfauzi.invoicing;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class InvoicingApplicationTests {

  @Autowired TestRestTemplate rest;

  @LocalServerPort int port;

  @LocalManagementPort int managementPort;

  @Autowired Flyway flyway;

  @Test
  void flywayAppliedAllMigrations() {
    assertThat(flyway.info().applied())
        .extracting(migration -> migration.getVersion().getVersion())
        .containsExactly("1", "2", "3", "4", "5", "6", "7", "8");
  }

  @Test
  void probesArePublicOnTheMainPort() {
    for (String probe : new String[] {"/livez", "/readyz"}) {
      ResponseEntity<String> response = rest.getForEntity(probe, String.class);

      assertThat(response.getStatusCode()).as(probe).isEqualTo(HttpStatus.OK);
      assertThat(response.getBody()).as(probe).contains("\"status\":\"UP\"");
    }
  }

  @Test
  void actuatorIsNotOnTheMainPort() {
    // Metrics used to be readable by any logged-in tenant user on the public port.
    for (String path :
        new String[] {"/actuator/prometheus", "/actuator/info", "/actuator/health"}) {
      assertThat(rest.getForEntity(path, String.class).getStatusCode())
          .as(path)
          .isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Test
  void actuatorIsOnTheManagementPortWithoutAToken() {
    // The management port is never published or proxied; Prometheus scrapes it internally.
    TestRestTemplate management = new TestRestTemplate();
    String base = "http://localhost:" + managementPort;

    ResponseEntity<String> health =
        management.getForEntity(base + "/actuator/health", String.class);
    // info needed a token before; now it doesn't. (/actuator/prometheus is 404 in tests:
    // @SpringBootTest turns metrics export off unless @AutoConfigureObservability is used.)
    ResponseEntity<String> info = management.getForEntity(base + "/actuator/info", String.class);

    assertThat(managementPort).isNotEqualTo(port);
    assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(info.getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  @Test
  void apiDocsArePublicAndDeclareBearerAuth() {
    ResponseEntity<String> docs = rest.getForEntity("/v3/api-docs", String.class);

    assertThat(docs.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(docs.getBody())
        .contains("\"bearerAuth\"")
        .contains("/api/auth/login")
        .contains("/api/users/{id}");
    assertThat(rest.getForEntity("/swagger-ui/index.html", String.class).getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }
}
