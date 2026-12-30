package dev.fincore;

import static org.springframework.http.HttpStatus.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class Auth {
  private final JdbcTemplate db;
  private final JwtEncoder jwt;
  private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(11);
  private final String dummy = passwords.encode(UUID.randomUUID().toString());

  Auth(JdbcTemplate db, JwtEncoder jwt) {
    this.db = db;
    this.jwt = jwt;
  }

  record Credentials(
      @Email @NotBlank @Size(max = 200) String email,
      @NotBlank @Size(min = 10, max = 72) String password) {
    String address() {
      return email.toLowerCase(Locale.ROOT);
    }

    void validateBytes() {
      if (password.getBytes(StandardCharsets.UTF_8).length > 72)
        throw new ResponseStatusException(BAD_REQUEST, "Password exceeds 72 bytes");
    }
  }

  record Refresh(@NotBlank @Size(max = 128) String refreshToken) {}

  record Tokens(String accessToken, String refreshToken, String role) {}

  static String hash(String token) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  Tokens issue(UUID id, String role) {
    Instant now = Instant.now();
    var claims =
        JwtClaimsSet.builder()
            .issuer("fincore")
            .subject(id.toString())
            .issuedAt(now)
            .expiresAt(now.plusSeconds(900))
            .id(UUID.randomUUID().toString())
            .claim("role", role)
            .build();
    String token =
        jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .getTokenValue();
    String refresh = UUID.randomUUID().toString() + UUID.randomUUID();
    db.update("insert into sessions(token_hash,customer) values (?,?)", hash(refresh), id);
    return new Tokens(token, refresh, role);
  }

  @PostMapping("/register")
  @Transactional
  public Tokens register(@Valid @RequestBody Credentials c) {
    c.validateBytes();
    UUID id =
        db.queryForObject(
            "insert into customers(email,password_hash) values (?,?) returning id",
            UUID.class,
            c.address(),
            passwords.encode(c.password()));
    return issue(id, "CUSTOMER");
  }

  @PostMapping("/login")
  public Tokens login(@Valid @RequestBody Credentials c) {
    c.validateBytes();
    var rows = db.queryForList("select * from customers where email=?", c.address());
    if (!passwords.matches(
            c.password(), rows.isEmpty() ? dummy : (String) rows.getFirst().get("password_hash"))
        || rows.isEmpty()) throw new ResponseStatusException(UNAUTHORIZED, "Invalid credentials");
    var row = rows.getFirst();
    return issue((UUID) row.get("id"), (String) row.get("role"));
  }

  @PostMapping("/refresh")
  @Transactional
  public Tokens refresh(@Valid @RequestBody Refresh r) {
    var ids =
        db.queryForList(
            "delete from sessions where token_hash=? and expires>now() returning customer",
            UUID.class,
            hash(r.refreshToken()));
    if (ids.isEmpty())
      throw new ResponseStatusException(UNAUTHORIZED, "Expired or invalid refresh token");
    return issue(
        ids.getFirst(),
        db.queryForObject("select role from customers where id=?", String.class, ids.getFirst()));
  }

  @PostMapping("/logout")
  @ResponseStatus(NO_CONTENT)
  public void logout(@Valid @RequestBody Refresh r) {
    db.update("delete from sessions where token_hash=?", hash(r.refreshToken()));
  }
}
