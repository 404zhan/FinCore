package dev.fincore;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class Events {
  private final JdbcTemplate db;
  private final KafkaTemplate<String, String> kafka;
  private final boolean stream;

  Events(
      JdbcTemplate db,
      KafkaTemplate<String, String> kafka,
      @Value("${STREAM_EVENTS:false}") boolean stream) {
    this.db = db;
    this.kafka = kafka;
    this.stream = stream;
  }

  // Delivery can repeat across a crash. Consumers deduplicate on payment UUID.
  @Scheduled(fixedDelayString = "${OUTBOX_DELAY:25}")
  @Transactional
  public void deliver() {
    if (!stream) {
      // Claim a bounded batch, acknowledge and materialize inbox records atomically.
      db.update(
          """
          with batch as (
            select payment from outbox where sent is null and due<=now()
            order by due limit 250 for update skip locked
          ), delivered as (
            update outbox o set sent=clock_timestamp() from batch
            where o.payment=batch.payment returning o.payment
          )
          insert into notices(customer,payment)
          select distinct a.owner,e.payment from delivered d
          join entries e on d.payment=e.payment join accounts a on a.id=e.account
          where a.owner is not null on conflict do nothing
          """);
      return;
    }
    var ids =
        db.queryForList(
            "select payment from outbox where sent is null and due<=now() order by due limit 250"
                + " for update skip locked",
            UUID.class);
    if (ids.isEmpty()) return;
    var batch = new ArrayList<UUID>();
    for (var id : ids) {

      try {
        kafka.send("fincore.posted", id.toString(), id.toString()).get(4, TimeUnit.SECONDS);
      } catch (Exception e) {
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        db.update(
            "update outbox set attempts=attempts+1,due=now()+interval '15 seconds' where"
                + " payment=?",
            id);
        org.slf4j.LoggerFactory.getLogger(Events.class)
            .warn("Event {} deferred: {}", id, e.getClass().getSimpleName());
        break;
      }
      batch.add(id);
    }
    if (!batch.isEmpty()) {
      // Publish all local notices and acknowledge the batch in one SQL statement.
      String placeholders = String.join(",", java.util.Collections.nCopies(batch.size(), "?"));
      db.update(
          """
          with delivered as (
            update outbox set sent=clock_timestamp()
            where payment in (%s) returning payment
          )
          insert into notices(customer,payment)
          select distinct a.owner,e.payment from delivered d
          join entries e on d.payment=e.payment join accounts a on a.id=e.account
          where a.owner is not null on conflict do nothing
          """
              .formatted(placeholders),
          batch.toArray());
    }
  }
}
