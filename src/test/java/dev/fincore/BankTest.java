package dev.fincore;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BankTest {
  @LocalServerPort int port;
  @Autowired JdbcTemplate db;
  @Autowired ObjectMapper mapper;
  final HttpClient http = HttpClient.newHttpClient();
  String token, email, password, account, refresh;

  String id() {
    return UUID.randomUUID().toString();
  }

  JsonNode call(String method, String url, String jwt, Object body, String key, int expected) {
    try {
      var builder =
          HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + url))
              .header("Content-Type", "application/json");
      if (jwt != null) builder.header("Authorization", "Bearer " + jwt);
      if (key != null) builder.header("Idempotency-Key", key);
      var req =
          builder
              .method(
                  method,
                  body == null
                      ? HttpRequest.BodyPublishers.noBody()
                      : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
              .build();
      var res = http.send(req, HttpResponse.BodyHandlers.ofString());
      assertThat(res.statusCode()).as("%s %s", url, res.body()).isEqualTo(expected);
      return mapper.readTree(res.body());
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  JsonNode get(String path) {
    return call("GET", "/api/" + path, token, null, null, 200);
  }

  JsonNode post(String path, Object data) {
    return call("POST", "/api/" + path, token, data, id(), 200);
  }

  String open() {
    return post("accounts", Map.of("label", "Savings")).path("id").asText();
  }

  long balance() {
    return get("accounts/" + account).get("balance").asLong();
  }

  JsonNode deposit(int n) {
    return post("accounts/" + account + "/deposits", Map.of("amount", n));
  }

  String login() {
    return post("auth/login", Map.of("email", email, "password", password))
        .get("accessToken")
        .asText();
  }

  @BeforeEach
  void setup() {
    email = id() + "@example.org";
    password = id();
    var auth = post("auth/register", Map.of("email", email, "password", password));
    token = auth.get("accessToken").asText();
    refresh = auth.get("refreshToken").asText();
    account = open();
  }

  @Test
  void sessionsRotateAndLogout() {
    var r = Map.of("refreshToken", refresh);
    var next = post("auth/refresh", r);
    call("POST", "/api/auth/refresh", null, r, null, 401);
    var r2 = Map.of("refreshToken", next.get("refreshToken").asText());
    call("POST", "/api/auth/logout", null, r2, null, 204);
    call("POST", "/api/auth/refresh", null, r2, null, 401);
    call("POST", "/api/auth/login", null, Map.of("email", email, "password", id()), null, 401);
    call("GET", "/api/accounts", null, null, null, 401);
    assertThat(get("me").get("email").asText()).isEqualTo(email);
  }

  @Test
  void ownershipAndPermissions() {
    var pay = deposit(100).get("id").asText();
    var other =
        post("auth/register", Map.of("email", id() + "@example.org", "password", id()))
            .get("accessToken")
            .asText();
    call("GET", "/api/accounts/" + account, other, null, null, 404);
    call("GET", "/api/payments/" + pay, other, null, null, 404);
    call(
        "POST", "/api/accounts/" + account + "/withdrawals", other, Map.of("amount", 1), id(), 404);
    call("GET", "/api/admin/audit", token, null, null, 403);
    call("POST", "/api/admin/payments/" + pay + "/reversals", token, null, id(), 403);
    assertThat(balance()).isEqualTo(100);
  }

  @Test
  void validationAndLifecycle() {
    String path = "/api/accounts/" + account;
    call("POST", path + "/deposits", token, Map.of("amount", 1.5), id(), 400);
    call("POST", path + "/deposits", token, Map.of("amount", 0), id(), 400);
    call("POST", path + "/deposits", token, Map.of("amount", 10), null, 400);
    call("PATCH", path, token, Map.of("state", "FROZEN"), null, 200);
    call("POST", path + "/deposits", token, Map.of("amount", 5), id(), 409);
    call("PATCH", path, token, Map.of("state", "OPEN"), null, 200);
    deposit(100);
    call("PATCH", path, token, Map.of("state", "CLOSED"), null, 409);
    post("accounts/" + account + "/withdrawals", Map.of("amount", 100));
    call("PATCH", path, token, Map.of("state", "CLOSED"), null, 200);
    call("PATCH", path, token, Map.of("state", "OPEN"), null, 409);
  }

  @Test
  void concurrentRetryPostsOnlyOnce() throws Exception {
    String key = id(), path = "/api/accounts/" + account + "/deposits";
    try (var pool = Executors.newFixedThreadPool(12)) {
      var jobs =
          IntStream.range(0, 32)
              .mapToObj(
                  i -> pool.submit(() -> call("POST", path, token, Map.of("amount", 75), key, 200)))
              .toList();
      Set<JsonNode> receipts = new HashSet<>();
      for (var job : jobs) receipts.add(job.get());
      assertThat(receipts).containsExactly(get("requests/" + key));
    }
    call("POST", path, token, Map.of("amount", 55), key, 409);
    assertThat(balance()).isEqualTo(75);
  }

  @Test
  void concurrentOverdraft() throws Exception {
    deposit(1000);
    try (var pool = Executors.newFixedThreadPool(12)) {
      var jobs =
          IntStream.range(0, 40)
              .mapToObj(
                  i ->
                      pool.submit(
                          () -> {
                            var req =
                                HttpRequest.newBuilder(
                                        URI.create(
                                            "http://127.0.0.1:"
                                                + port
                                                + "/api/accounts/"
                                                + account
                                                + "/withdrawals"))
                                    .header("Authorization", "Bearer " + token)
                                    .header("Idempotency-Key", id())
                                    .header("Content-Type", "application/json")
                                    .POST(HttpRequest.BodyPublishers.ofString("{\"amount\":100}"))
                                    .build();
                            return http.send(req, HttpResponse.BodyHandlers.discarding())
                                .statusCode();
                          }))
              .toList();
      List<Integer> codes = new ArrayList<>();
      for (var job : jobs) codes.add(job.get());
      assertThat(codes).containsOnly(200, 409);
      assertThat(Collections.frequency(codes, 200)).isEqualTo(10);
    }
    assertThat(balance()).isZero();
  }

  @Test
  void transferAndReversal() throws Exception {
    deposit(500);
    String to = open();
    var p = post("transfers", Map.of("amount", 125, "source", account, "destination", to));
    assertThat(balance()).isEqualTo(375);
    assertThat(get("accounts/" + to).get("balance").asLong()).isEqualTo(125);
    String payment = p.get("id").asText();
    assertThat(get("payments/" + payment)).isEqualTo(p);
    assertThat(get("accounts/" + account + "/payments").size()).isEqualTo(2);
    assertThat(get("accounts/" + to + "/entries").get(0).get("delta").asLong()).isEqualTo(125);
    db.update("update customers set role='ADMIN' where email=?", email);
    token = login();
    String reversal = "admin/payments/" + payment + "/reversals";
    post(reversal, null);
    call("POST", "/api/" + reversal, token, null, id(), 409);
    assertThat(balance()).isEqualTo(500);
    assertThat(get("accounts/" + to).get("balance").asLong()).isZero();
    for (String field : List.of("discrepancies", "unbalanced", "net"))
      assertThat(get("admin/reconciliation").get(field).asLong()).isZero();
    assertThat(get("admin/audit").size()).isPositive();
    get("admin/outbox");
    for (int i = 0; i < 50 && get("notifications").size() < 3; i++) Thread.sleep(100);
    assertThat(get("notifications").size()).isEqualTo(3);
  }

  @Test
  void journalIsImmutable() {
    String p = deposit(10).get("id").asText();
    assertThatThrownBy(() -> db.update("delete from entries where payment=?::uuid", p))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> db.update("update payments set amount=1 where id=?::uuid", p))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void rejectsSelfTransferAndInsufficientFunds() {
    deposit(5);
    call(
        "POST",
        "/api/transfers",
        token,
        Map.of("amount", 1, "source", account, "destination", account),
        id(),
        400);
    call(
        "POST",
        "/api/transfers",
        token,
        Map.of("amount", 6, "source", account, "destination", open()),
        id(),
        409);
    assertThat(balance()).isEqualTo(5);
    assertThat(get("accounts/" + account + "/payments").size()).isOne();
  }

  @Test
  void databaseFailureRollsBackBothBalances() {
    deposit(500);
    String destination = open();
    String key = id();
    // A reversible, test-only constraint rejects the audit row after the balance updates.
    String name = "fail_" + account.replace("-", "");
    db.execute(
        "alter table audit add constraint "
            + name
            + " check (action <> 'TRANSFER' or actor <> '"
            + get("me").get("id").asText()
            + "'::uuid)");
    try {
      call(
          "POST",
          "/api/transfers",
          token,
          Map.of("source", account, "destination", destination, "amount", 100),
          key,
          409);
      assertThat(balance()).isEqualTo(500);
      assertThat(get("accounts/" + destination).get("balance").asLong()).isZero();
      call("GET", "/api/requests/" + key, token, null, null, 404);
    } finally {
      db.execute("alter table audit drop constraint " + name);
    }
  }
}
