package dev.fincore;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Receipts {
  private final JdbcTemplate db;
  private final StringRedisTemplate redis;
  private final ObjectMapper mapper;
  private final boolean enabled;

  Receipts(
      JdbcTemplate db,
      StringRedisTemplate redis,
      ObjectMapper mapper,
      @Value("${CACHE_RECEIPTS:false}") boolean enabled) {
    this.db = db;
    this.redis = redis;
    this.mapper = mapper;
    this.enabled = enabled;
  }

  Ledger.Payment get(UUID user, UUID id) {
    String key = "fincore:v1:" + user + ":" + id;
    if (enabled)
      try {
        String data = redis.opsForValue().get(key);
        if (data != null) return mapper.readValue(data, Ledger.Payment.class);
      } catch (Exception ignored) {
        /* PostgreSQL remains authoritative. */
      }
    var payment =
        db
            .query(
                "select p.* from payments p where p.id=? and exists(select 1 from accounts where"
                    + " owner=? and id in (p.source,p.destination))",
                Ledger.PAYMENT,
                id,
                user)
            .stream()
            .findFirst()
            .orElseThrow(Ledger::missing);
    if (enabled)
      try {
        redis.opsForValue().set(key, mapper.writeValueAsString(payment), Duration.ofMinutes(5));
      } catch (Exception ignored) {
        /* Optional cache. */
      }
    return payment;
  }
}
