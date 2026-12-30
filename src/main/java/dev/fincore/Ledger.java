package dev.fincore;

import static org.springframework.http.HttpStatus.*;

import java.sql.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Ledger {
  static final UUID CASH = new UUID(0, 0);

  enum Kind {
    DEPOSIT,
    WITHDRAWAL,
    TRANSFER,
    REVERSAL
  }

  enum State {
    OPEN,
    FROZEN,
    CLOSED
  }

  record Account(UUID id, UUID owner, String label, State state, long balance) {}

  record Payment(
      UUID id,
      Kind kind,
      UUID source,
      UUID destination,
      long amount,
      UUID original,
      OffsetDateTime created) {}

  static final RowMapper<Account> ACCOUNT =
      (r, n) ->
          new Account(
              r.getObject("id", UUID.class),
              r.getObject("owner", UUID.class),
              r.getString("label"),
              State.valueOf(r.getString("state")),
              r.getLong("balance"));
  static final RowMapper<Payment> PAYMENT =
      (r, n) ->
          new Payment(
              r.getObject("id", UUID.class),
              Kind.valueOf(r.getString("kind")),
              r.getObject("source", UUID.class),
              r.getObject("destination", UUID.class),
              r.getLong("amount"),
              r.getObject("original", UUID.class),
              r.getObject("created", OffsetDateTime.class));
  private final JdbcTemplate db;

  Ledger(JdbcTemplate db) {
    this.db = db;
  }

  static ResponseStatusException missing() {
    return new ResponseStatusException(NOT_FOUND, "Record not found");
  }

  static ResponseStatusException conflict(String message) {
    return new ResponseStatusException(CONFLICT, message);
  }

  void log(UUID actor, String action, UUID subject) {
    db.update("insert into audit(actor,action,subject) values (?,?,?)", actor, action, subject);
  }

  @Transactional
  public Account open(UUID user, String label) {
    Account a =
        db.queryForObject(
            "insert into accounts(owner,label) values (?,?) returning *",
            ACCOUNT,
            user,
            label.strip());
    log(user, "OPEN", a.id());
    return a;
  }

  Account owned(UUID user, UUID id) {
    return db.query("select * from accounts where owner=? and id=?", ACCOUNT, user, id).stream()
        .findFirst()
        .orElseThrow(Ledger::missing);
  }

  @Transactional
  public Account change(UUID user, UUID id, State state) {
    var a =
        db
            .query("select * from accounts where id=? and owner=? for update", ACCOUNT, id, user)
            .stream()
            .findFirst()
            .orElseThrow(Ledger::missing);
    if (a.state() == State.CLOSED || state == State.CLOSED && a.balance() != 0)
      throw conflict("Only empty active accounts can be closed. Closure is permanent.");
    db.update("update accounts set state=? where id=?", state.name(), id);
    log(user, state.name(), id);
    return owned(user, id);
  }

  @Transactional
  public Payment reverse(UUID admin, UUID key, UUID id) {
    var p =
        db.query("select * from payments where id=?", PAYMENT, id).stream()
            .findFirst()
            .orElseThrow(Ledger::missing);
    if (p.kind() == Kind.REVERSAL) throw conflict("Cannot reverse a reversal");
    return post(admin, key, Kind.REVERSAL, p.destination(), p.source(), p.amount(), id);
  }

  @Transactional
  public Payment post(
      UUID actor, UUID key, Kind kind, UUID from, UUID to, long amount, UUID original) {
    if (from.equals(to)
        || amount < 1
        || amount > 100000000
        || kind == Kind.TRANSFER && (from.equals(CASH) || to.equals(CASH)))
      throw new ResponseStatusException(BAD_REQUEST, "Invalid accounts or amount");
    // Serialize identical requests before looking up their committed receipt.
    db.query(
        "select pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, actor.toString() + key);
    var prior =
        db.query("select * from payments where actor=? and request_key=?", PAYMENT, actor, key);
    if (!prior.isEmpty()) {
      var p = prior.getFirst();
      if (p.kind() != kind
          || !p.source().equals(from)
          || !p.destination().equals(to)
          || p.amount() != amount
          || !Objects.equals(p.original(), original))
        throw conflict("Request key already used for another operation");
      return p;
    }
    // Both directions acquire locks in the same database order.
    var pair =
        db.query(
            "select * from accounts where id in (?,?) order by id for update", ACCOUNT, from, to);
    if (pair.size() != 2) throw missing();
    Account debit = pair.getFirst().id().equals(from) ? pair.getFirst() : pair.getLast();
    Account credit = pair.getFirst() == debit ? pair.getLast() : pair.getFirst();
    if (kind != Kind.REVERSAL && !actor.equals((kind == Kind.DEPOSIT ? credit : debit).owner()))
      throw missing();
    if (debit.state() != State.OPEN || credit.state() != State.OPEN)
      throw conflict("Account unavailable");
    if (!from.equals(CASH) && debit.balance() < amount) throw conflict("Insufficient balance");
    if (credit.balance() > Long.MAX_VALUE - amount || debit.balance() < Long.MIN_VALUE + amount)
      throw conflict("Balance limit");
    var payment =
        db.queryForObject(
            "insert into payments(actor,request_key,kind,source,destination,amount,original) values"
                + " (?,?,?,?,?,?,?) returning *",
            PAYMENT,
            actor,
            key,
            kind.name(),
            from,
            to,
            amount,
            original);
    UUID id = payment.id();
    db.update(
        "update accounts set balance=balance+case when id=? then -?::bigint else ?::bigint end"
            + " where id in (?,?)",
        from,
        amount,
        amount,
        from,
        to);
    db.update(
        "insert into entries(payment,account,delta) values (?,?,?),(?,?,?)",
        id,
        from,
        -amount,
        id,
        to,
        amount);
    log(actor, kind.name(), id);
    db.update("insert into outbox(payment) values (?)", id);
    return payment;
  }
}
