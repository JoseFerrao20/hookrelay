package io.github.joseferrao20.hookrelay.apikey;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Plain JDBC access to {@code api_keys}. Nothing here logs a key or a hash. */
@Repository
public class ApiKeyRepository {

  private static final String COLUMNS =
      "id, name, role, key_hash, key_prefix, description, created_at, created_by, expires_at,"
          + " revoked_at, revoked_by, last_used_at";

  private static final RowMapper<ApiKeyRow> MAPPER =
      (rs, i) ->
          new ApiKeyRow(
              rs.getObject("id", UUID.class),
              rs.getString("name"),
              ApiKeyRole.valueOf(rs.getString("role")),
              rs.getString("key_hash"),
              rs.getString("key_prefix"),
              rs.getString("description"),
              instant(rs, "created_at"),
              rs.getString("created_by"),
              instant(rs, "expires_at"),
              instant(rs, "revoked_at"),
              rs.getString("revoked_by"),
              instant(rs, "last_used_at"));

  private final JdbcTemplate jdbc;

  public ApiKeyRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  private static Timestamp ts(Instant i) {
    return i == null ? null : Timestamp.from(i);
  }

  public void insert(ApiKeyRow row) {
    jdbc.update(
        "INSERT INTO api_keys (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        row.id(),
        row.name(),
        row.role().name(),
        row.keyHash(),
        row.keyPrefix(),
        row.description(),
        ts(row.createdAt()),
        row.createdBy(),
        ts(row.expiresAt()),
        ts(row.revokedAt()),
        row.revokedBy(),
        ts(row.lastUsedAt()));
  }

  public Optional<ApiKeyRow> findById(UUID id) {
    return jdbc.query("SELECT " + COLUMNS + " FROM api_keys WHERE id = ?", MAPPER, id).stream()
        .findFirst();
  }

  public Optional<ApiKeyRow> findByHash(String keyHash) {
    return jdbc
        .query("SELECT " + COLUMNS + " FROM api_keys WHERE key_hash = ?", MAPPER, keyHash)
        .stream()
        .findFirst();
  }

  public boolean nameExists(String name) {
    Integer n =
        jdbc.queryForObject("SELECT count(*) FROM api_keys WHERE name = ?", Integer.class, name);
    return n != null && n > 0;
  }

  public List<String> allNames() {
    return jdbc.queryForList("SELECT name FROM api_keys", String.class);
  }

  public List<String> allHashes() {
    return jdbc.queryForList("SELECT key_hash FROM api_keys", String.class);
  }

  /** Marks the key revoked unless it already is; returns whether this call changed the row. */
  public boolean revoke(UUID id, String by, Instant at) {
    return jdbc.update(
            "UPDATE api_keys SET revoked_at = ?, revoked_by = ? WHERE id = ? AND revoked_at IS NULL",
            ts(at),
            by,
            id)
        > 0;
  }

  /** Sets {@code last_used_at} unless it was set after {@code notAfter}. */
  public void touch(UUID id, Instant now, Instant notAfter) {
    jdbc.update(
        "UPDATE api_keys SET last_used_at = ? WHERE id = ?"
            + " AND (last_used_at IS NULL OR last_used_at < ?)",
        ts(now),
        id,
        ts(notAfter));
  }

  /** Newest first. {@code state} and {@code role} are optional filters. */
  public List<ApiKeyRow> list(
      ApiKeyState state, ApiKeyRole role, Instant now, int offset, int limit) {
    List<Object> args = new ArrayList<>();
    String where = where(state, role, now, args);
    args.add(limit);
    args.add(offset);
    return jdbc.query(
        "SELECT "
            + COLUMNS
            + " FROM api_keys"
            + where
            + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
        MAPPER,
        args.toArray());
  }

  public long count(ApiKeyState state, ApiKeyRole role, Instant now) {
    List<Object> args = new ArrayList<>();
    String where = where(state, role, now, args);
    Long n =
        jdbc.queryForObject("SELECT count(*) FROM api_keys" + where, Long.class, args.toArray());
    return n == null ? 0 : n;
  }

  private static String where(ApiKeyState state, ApiKeyRole role, Instant now, List<Object> args) {
    List<String> clauses = new ArrayList<>();
    if (state != null) {
      switch (state) {
        case REVOKED -> clauses.add("revoked_at IS NOT NULL");
        case EXPIRED -> {
          clauses.add("revoked_at IS NULL AND expires_at IS NOT NULL AND expires_at <= ?");
          args.add(ts(now));
        }
        case ACTIVE -> {
          clauses.add("revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?)");
          args.add(ts(now));
        }
      }
    }
    if (role != null) {
      clauses.add("role = ?");
      args.add(role.name());
    }
    return clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
  }
}
