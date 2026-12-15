package io.github.joseferrao20.hookrelay.admin;

import com.rabbitmq.client.GetResponse;
import io.github.joseferrao20.hookrelay.audit.AuditService;
import io.github.joseferrao20.hookrelay.dispatch.DispatchConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Peek, redrive and purge of the delivery DLQ. These operations are not transactional with the
 * database; their audit row is written after the broker operation, with the resulting count.
 */
@Service
public class DlqService {

  private static final int PREVIEW_CHARS = 200;
  private static final long CONFIRM_TIMEOUT_MS = 10_000;

  public record DlqMessage(
      UUID deliveryId,
      Long version,
      String deadReason,
      long deathCount,
      Instant firstDeathAt,
      String bodyPreview) {}

  public record DlqPeek(long depth, List<DlqMessage> messages) {}

  private final RabbitTemplate rabbit;
  private final ObjectMapper mapper;
  private final AuditService audit;

  public DlqService(RabbitTemplate rabbit, ObjectMapper mapper, AuditService audit) {
    this.rabbit = rabbit;
    this.mapper = mapper;
    this.audit = audit;
  }

  /** Reads up to {@code limit} messages with basicGet and requeues them (nack) afterwards. */
  public DlqPeek peek(int limit) {
    return rabbit.execute(
        channel -> {
          long depth = channel.messageCount(DispatchConfig.DLQ);
          List<DlqMessage> messages = new ArrayList<>();
          long lastTag = -1;
          try {
            for (int i = 0; i < limit; i++) {
              GetResponse r = channel.basicGet(DispatchConfig.DLQ, false);
              if (r == null) {
                break;
              }
              lastTag = r.getEnvelope().getDeliveryTag();
              messages.add(toMessage(r));
            }
          } finally {
            if (lastTag >= 0) {
              try {
                channel.basicNack(lastTag, true, true);
              } catch (IOException e) {
                throw new IllegalStateException("Could not requeue peeked messages", e);
              }
            }
          }
          return new DlqPeek(depth, messages);
        });
  }

  /**
   * Moves up to {@code limit} messages back to the work exchange, unchanged, one by one: get,
   * publish with confirm, ack. Stale messages are dropped by the worker's version claim.
   */
  public int redrive(int limit) {
    Integer moved =
        rabbit.execute(
            channel -> {
              int count = 0;
              try {
                channel.confirmSelect();
                for (int i = 0; i < limit; i++) {
                  GetResponse r = channel.basicGet(DispatchConfig.DLQ, false);
                  if (r == null) {
                    break;
                  }
                  long tag = r.getEnvelope().getDeliveryTag();
                  try {
                    channel.basicPublish(
                        DispatchConfig.EXCHANGE,
                        DispatchConfig.ROUTING_KEY,
                        r.getProps(),
                        r.getBody());
                    channel.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
                  } catch (IOException | InterruptedException | RuntimeException e) {
                    channel.basicNack(tag, false, true);
                    if (e instanceof InterruptedException) {
                      Thread.currentThread().interrupt();
                    }
                    throw e;
                  }
                  channel.basicAck(tag, false);
                  count++;
                }
              } catch (IOException | InterruptedException e) {
                throw new IllegalStateException("DLQ redrive failed after " + count, e);
              }
              return count;
            });
    int result = moved == null ? 0 : moved;
    audit.record(
        AuditService.DLQ_REDRIVE,
        "dlq",
        null,
        AuditService.details("limit", limit, "redriven", result));
    return result;
  }

  public int purge() {
    Integer purged =
        rabbit.execute(
            channel -> {
              try {
                return channel.queuePurge(DispatchConfig.DLQ).getMessageCount();
              } catch (IOException e) {
                throw new IllegalStateException("DLQ purge failed", e);
              }
            });
    int result = purged == null ? 0 : purged;
    audit.record(AuditService.DLQ_PURGE, "dlq", null, AuditService.details("purged", result));
    return result;
  }

  private DlqMessage toMessage(GetResponse r) {
    String body = new String(r.getBody(), StandardCharsets.UTF_8);
    UUID deliveryId = null;
    Long version = null;
    try {
      JsonNode node = mapper.readTree(body);
      if (node != null && node.hasNonNull("deliveryId")) {
        deliveryId = UUID.fromString(node.get("deliveryId").asText());
      }
      if (node != null && node.hasNonNull("version")) {
        version = node.get("version").asLong();
      }
    } catch (JacksonException | IllegalArgumentException e) {
      // poison message: the ids stay null and the preview shows what arrived
    }
    String reason = "unknown";
    long deathCount = 0;
    Instant firstDeathAt = null;
    Map<String, Object> headers = r.getProps().getHeaders();
    Object xDeath = headers == null ? null : headers.get("x-death");
    if (xDeath instanceof List<?> deaths && !deaths.isEmpty()) {
      for (Object d : deaths) {
        if (d instanceof Map<?, ?> death) {
          if (death.get("count") instanceof Number n) {
            deathCount += n.longValue();
          }
        }
      }
      if (deaths.get(deaths.size() - 1) instanceof Map<?, ?> first) {
        if (first.get("reason") != null) {
          reason = first.get("reason").toString();
        }
        if (first.get("time") instanceof Date t) {
          firstDeathAt = t.toInstant();
        }
      }
    }
    String preview = body.length() > PREVIEW_CHARS ? body.substring(0, PREVIEW_CHARS) : body;
    return new DlqMessage(deliveryId, version, reason, deathCount, firstDeathAt, preview);
  }
}
