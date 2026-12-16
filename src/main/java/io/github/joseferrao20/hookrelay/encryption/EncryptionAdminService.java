package io.github.joseferrao20.hookrelay.encryption;

import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.common.SecretCipher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Status and explicit re-encryption of stored endpoint secrets. */
@Service
public class EncryptionAdminService {

  private static final Logger log = LoggerFactory.getLogger(EncryptionAdminService.class);
  static final int BATCH_SIZE = 100;
  public static final String ACTION = AuditService.ENCRYPTION_REENCRYPT;

  private record Row(UUID id, String secret, String previousSecret) {}

  private record Counts(long reencrypted, long skipped, long failed) {}

  private final JdbcTemplate jdbc;
  private final SecretCipher cipher;
  private final EncryptionKeyUsage usage;
  private final AuditService audit;
  private final TransactionTemplate tx;

  public EncryptionAdminService(
      JdbcTemplate jdbc,
      SecretCipher cipher,
      EncryptionKeyUsage usage,
      AuditService audit,
      PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.cipher = cipher;
    this.usage = usage;
    this.audit = audit;
    this.tx = new TransactionTemplate(transactionManager);
  }

  public EncryptionStatusResponse status() {
    List<String> configured = cipher.keyIds();
    Map<String, Long> counts = usage.countByKeyId();
    List<EncryptionStatusResponse.StoredValues> stored = new ArrayList<>();
    counts.forEach(
        (id, n) ->
            stored.add(new EncryptionStatusResponse.StoredValues(id, configured.contains(id), n)));
    return new EncryptionStatusResponse(cipher.primaryKeyId(), configured, stored, pending(counts));
  }

  public ReencryptResponse reencrypt() {
    String primary = cipher.primaryKeyId();
    String primaryLike = "v1".equals(primary) ? "v1:%" : "v2:" + primary + ":%";
    long reencrypted = 0;
    long skipped = 0;
    long failed = 0;
    UUID last = null;
    while (true) {
      UUID after = last;
      List<Row> batch = readBatch(primaryLike, after);
      if (batch.isEmpty()) {
        break;
      }
      last = batch.get(batch.size() - 1).id();
      Counts c = tx.execute(status -> processBatch(batch, primary));
      reencrypted += c.reencrypted();
      skipped += c.skipped();
      failed += c.failed();
    }
    long pending = pending(usage.countByKeyId());
    audit.record(
        ACTION,
        "encryption",
        null,
        AuditService.details(
            "primaryKeyId",
            primary,
            "reencrypted",
            reencrypted,
            "skipped",
            skipped,
            "failed",
            failed,
            "pendingReencryption",
            pending));
    return new ReencryptResponse(primary, reencrypted, skipped, failed, pending);
  }

  private List<Row> readBatch(String primaryLike, UUID after) {
    return jdbc.query(
        """
        SELECT id, secret, previous_secret FROM endpoints
         WHERE (secret NOT LIKE ? OR (previous_secret IS NOT NULL AND previous_secret NOT LIKE ?))
           AND (?::uuid IS NULL OR id > ?::uuid)
         ORDER BY id LIMIT ?
        """,
        (rs, i) ->
            new Row(
                rs.getObject("id", UUID.class),
                rs.getString("secret"),
                rs.getString("previous_secret")),
        primaryLike,
        primaryLike,
        after == null ? null : after.toString(),
        after == null ? null : after.toString(),
        BATCH_SIZE);
  }

  private Counts processBatch(List<Row> batch, String primary) {
    long done = 0;
    long skipped = 0;
    long failed = 0;
    for (Row row : batch) {
      for (String column : List.of("secret", "previous_secret")) {
        String value = "secret".equals(column) ? row.secret() : row.previousSecret();
        if (!SecretCipher.isEncrypted(value) || primary.equals(SecretCipher.keyIdOf(value))) {
          continue;
        }
        String fresh;
        try {
          fresh = cipher.encrypt(row.id(), cipher.decrypt(row.id(), value));
        } catch (IllegalArgumentException e) {
          log.warn(
              "Could not re-encrypt endpoint secret: endpointId={} column={} keyId={}",
              row.id(),
              column,
              safeKeyId(value));
          failed++;
          continue;
        }
        int updated =
            jdbc.update(
                "UPDATE endpoints SET " + column + " = ? WHERE id = ? AND " + column + " = ?",
                fresh,
                row.id(),
                value);
        if (updated == 1) {
          done++;
        } else {
          skipped++;
        }
      }
    }
    return new Counts(done, skipped, failed);
  }

  private static String safeKeyId(String value) {
    String id = SecretCipher.keyIdOf(value);
    return io.github.joseferrao20.hookrelay.common.EncryptionKeyring.isValidId(id)
        ? id
        : "<malformed>";
  }

  private long pending(Map<String, Long> counts) {
    String primary = cipher.primaryKeyId();
    return counts.entrySet().stream()
        .filter(e -> !e.getKey().equals(primary))
        .mapToLong(Map.Entry::getValue)
        .sum();
  }
}
