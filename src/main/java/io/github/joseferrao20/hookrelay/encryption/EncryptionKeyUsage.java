package io.github.joseferrao20.hookrelay.encryption;

import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Counts stored endpoint secret values per encryption key id, over {@code secret} and {@code
 * previous_secret} of all rows (soft-deleted included). Plaintext values are not counted.
 */
@Component
public class EncryptionKeyUsage {

  private final JdbcTemplate jdbc;

  public EncryptionKeyUsage(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Key id to count, sorted by key id, only ids with a count above zero. */
  public Map<String, Long> countByKeyId() {
    Map<String, Long> counts = new TreeMap<>();
    jdbc.query(
        """
        SELECT kid, count(*) AS n FROM (
          SELECT CASE WHEN secret LIKE 'v1:%' THEN 'v1'
                      WHEN secret LIKE 'v2:%' THEN split_part(secret, ':', 2) END AS kid
            FROM endpoints
          UNION ALL
          SELECT CASE WHEN previous_secret LIKE 'v1:%' THEN 'v1'
                      WHEN previous_secret LIKE 'v2:%' THEN split_part(previous_secret, ':', 2)
                 END AS kid
            FROM endpoints WHERE previous_secret IS NOT NULL
        ) t WHERE kid IS NOT NULL GROUP BY kid
        """,
        rs -> {
          counts.put(rs.getString("kid"), rs.getLong("n"));
        });
    return counts;
  }
}
