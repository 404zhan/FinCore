package dev.fincore;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

class DeliveryTest {
  @Test
  void failedPublishLeavesEventForRetry() {
    var db = mock(JdbcTemplate.class);
    KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    UUID id = UUID.randomUUID();
    when(db.queryForList(anyString(), eq(UUID.class))).thenReturn(List.of(id));
    when(kafka.send("fincore.posted", id.toString(), id.toString()))
        .thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")));
    new Events(db, kafka, true).deliver();
    verify(db).update(contains("attempts=attempts+1"), eq(id));
    verify(db).queryForList(contains("skip locked"), eq(UUID.class));
    verifyNoMoreInteractions(db);
  }

  @Test
  void cachedReceiptIsScopedToOwner() throws Exception {
    var db = mock(JdbcTemplate.class);
    var redis = mock(StringRedisTemplate.class);
    ValueOperations<String, String> values = mock(ValueOperations.class);
    when(redis.opsForValue()).thenReturn(values);
    var mapper = new ObjectMapper();
    var user = UUID.randomUUID();
    var id = UUID.randomUUID();
    var payment =
        new Ledger.Payment(
            id, Ledger.Kind.DEPOSIT, Ledger.CASH, UUID.randomUUID(), 100, null, null);
    when(values.get("fincore:v1:" + user + ":" + id))
        .thenReturn(mapper.writeValueAsString(payment));
    assertThat(new Receipts(db, redis, mapper, true).get(user, id)).isEqualTo(payment);
    verifyNoInteractions(db);
  }
}
