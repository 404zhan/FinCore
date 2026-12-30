package dev.fincore;

import static dev.fincore.Ledger.*;

import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name = "bearer")
class Api {
  private final Ledger ledger;
  private final JdbcTemplate db;
  private final Receipts receipts;

  Api(Ledger ledger, JdbcTemplate db, Receipts receipts) {
    this.ledger = ledger;
    this.db = db;
    this.receipts = receipts;
  }

  record Label(@NotBlank @Size(max = 60) String label) {}

  record Status(@NotNull State state) {}

  record Money(@Min(1) @Max(100000000) long amount) {}

  record Transfer(
      @NotNull UUID source, @NotNull UUID destination, @Min(1) @Max(100000000) long amount) {}

  private UUID user(Jwt jwt) {
    return UUID.fromString(jwt.getSubject());
  }

  @GetMapping("/me")
  public Map<String, Object> me(@AuthenticationPrincipal Jwt j) {
    return db.queryForMap("select id,email,role from customers where id=?", user(j));
  }

  @PostMapping("/accounts")
  public Account open(@AuthenticationPrincipal Jwt j, @Valid @RequestBody Label label) {
    return ledger.open(user(j), label.label());
  }

  @GetMapping("/accounts")
  public List<Account> accounts(@AuthenticationPrincipal Jwt j) {
    return db.query("select * from accounts where owner=? order by created", ACCOUNT, user(j));
  }

  @GetMapping("/accounts/{id}")
  public Account account(@AuthenticationPrincipal Jwt j, @PathVariable UUID id) {
    return ledger.owned(user(j), id);
  }

  @PatchMapping("/accounts/{id}")
  public Account change(
      @AuthenticationPrincipal Jwt j, @PathVariable UUID id, @RequestBody @Valid Status s) {
    return ledger.change(user(j), id, s.state());
  }

  @PostMapping("/accounts/{id}/deposits")
  public Payment deposit(
      @AuthenticationPrincipal Jwt j,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Money m) {
    return ledger.post(user(j), key, Kind.DEPOSIT, CASH, id, m.amount(), null);
  }

  @PostMapping("/accounts/{id}/withdrawals")
  public Payment withdraw(
      @AuthenticationPrincipal Jwt j,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Money m) {
    return ledger.post(user(j), key, Kind.WITHDRAWAL, id, CASH, m.amount(), null);
  }

  @PostMapping("/transfers")
  public Payment transfer(
      @AuthenticationPrincipal Jwt j,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody Transfer t) {
    return ledger.post(user(j), key, Kind.TRANSFER, t.source(), t.destination(), t.amount(), null);
  }

  @GetMapping("/payments/{id}")
  public Payment receipt(@AuthenticationPrincipal Jwt j, @PathVariable UUID id) {
    return receipts.get(user(j), id);
  }

  @GetMapping("/accounts/{id}/payments")
  public List<Payment> history(
      @AuthenticationPrincipal Jwt j,
      @PathVariable UUID id,
      @RequestParam(defaultValue = "0") @Min(0) int page) {
    ledger.owned(user(j), id);
    return db.query(
        """
        (select * from payments where source=? order by created desc,id desc limit ?)
        union all
        (select * from payments where destination=? order by created desc,id desc limit ?)
        order by created desc,id desc limit 50 offset ?
        """,
        PAYMENT,
        id,
        50L * (page + 1L),
        id,
        50L * (page + 1L),
        50L * page);
  }

  @GetMapping("/notifications")
  public List<Map<String, Object>> notices(@AuthenticationPrincipal Jwt j) {
    return db.queryForList(
        "select payment,created from notices where customer=? order by created desc limit 50",
        user(j));
  }

  @PostMapping("/admin/payments/{id}/reversals")
  public Payment reverse(
      @AuthenticationPrincipal Jwt j,
      @RequestHeader("Idempotency-Key") UUID key,
      @PathVariable UUID id) {
    return ledger.reverse(user(j), key, id);
  }

  @GetMapping("/admin/audit")
  public List<Map<String, Object>> audit() {
    return db.queryForList("select * from audit order by id desc limit 100");
  }

  @GetMapping("/admin/outbox")
  public Map<String, Object> pending() {
    return db.queryForMap(
        "select count(*) pending,count(*) filter(where attempts>0) retrying from outbox where sent"
            + " is null");
  }

  @GetMapping("/admin/reconciliation")
  public Map<String, Object> reconcile() {
    return db.queryForMap(
        """
with balances as (select account,sum(delta) total from entries group by account),
totals as (select payment,sum(delta) net,count(*) n from entries group by payment)
select (select count(*) from accounts a left join balances b on b.account=a.id where a.balance<>coalesce(b.total,0)) as discrepancies,
(select count(*) from payments p left join totals t on p.id=t.payment where t.n is distinct from 2 or t.net<>0) as unbalanced,
(select sum(balance) from accounts) as net,
(select count(*) from payments) as payments
""");
  }

  @GetMapping("/accounts/{id}/entries")
  public List<Map<String, Object>> entries(@AuthenticationPrincipal Jwt j, @PathVariable UUID id) {
    ledger.owned(user(j), id);
    return db.queryForList(
        "select e.payment,e.delta,p.created from entries e join payments p on p.id=e.payment where"
            + " e.account=? order by p.created desc,p.id desc limit 50",
        id);
  }

  @GetMapping("/requests/{key}")
  public Payment lookup(@AuthenticationPrincipal Jwt j, @PathVariable UUID key) {
    return db
        .query("select * from payments where actor=? and request_key=?", PAYMENT, user(j), key)
        .stream()
        .findFirst()
        .orElseThrow(Ledger::missing);
  }
}
