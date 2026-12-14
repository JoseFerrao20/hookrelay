package io.github.joseferrao20.hookrelay.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.joseferrao20.hookrelay.TestData;
import io.github.joseferrao20.hookrelay.TestcontainersConfiguration;
import io.github.joseferrao20.hookrelay.delivery.DeliveryRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {"hookrelay.dispatch.enabled=false", "hookrelay.retention.enabled=false"})
class FairnessLeaseIntegrationTest {

  @Autowired JdbcTemplate jdbc;
  @Autowired DeliveryRepository deliveries;
  @Autowired TransactionTemplate tx;

  private UUID endpointA;
  private UUID endpointB;

  @BeforeEach
  void seed() {
    TestData.clean(jdbc);
    endpointA = TestData.endpoint(jdbc, null);
    endpointB = TestData.endpoint(jdbc, null);
    Instant past = Instant.now().minus(Duration.ofMinutes(10));
    for (int i = 0; i < 50; i++) {
      insert(endpointA, past.plusSeconds(i));
    }
    for (int i = 0; i < 5; i++) {
      insert(endpointB, past.plusSeconds(100 + i));
    }
  }

  private void insert(UUID endpoint, Instant due) {
    UUID event = TestData.event(jdbc, Instant.now());
    TestData.delivery(jdbc, event, endpoint, "PENDING", Instant.now(), due, null);
  }

  private List<Object[]> lease(int limit, int perEndpoint) {
    Instant now = Instant.now();
    return deliveries.leaseDue(now, now.plusSeconds(60), limit, perEndpoint);
  }

  private long endpointOf(Object[] row) {
    UUID endpoint =
        jdbc.queryForObject(
            "SELECT endpoint_id FROM deliveries WHERE id = ?", UUID.class, (UUID) row[0]);
    return endpoint.equals(endpointA) ? 'A' : 'B';
  }

  @Test
  void leasesAtMostPerEndpointBatchPerEndpoint() {
    List<Object[]> leased = tx.execute(s -> lease(100, 10));
    assertThat(leased).hasSize(15);
    assertThat(leased.stream().filter(r -> endpointOf(r) == 'A').count()).isEqualTo(10);
    assertThat(leased.stream().filter(r -> endpointOf(r) == 'B').count()).isEqualTo(5);
  }

  @Test
  void batchSizeStillCapsTheTotal() {
    List<Object[]> leased = tx.execute(s -> lease(7, 10));
    assertThat(leased).hasSize(7);
  }

  @Test
  void concurrentPollsNeverLeaseTheSameRow() throws Exception {
    CountDownLatch firstHasLeased = new CountDownLatch(1);
    CountDownLatch secondDone = new CountDownLatch(1);
    CompletableFuture<List<Object[]>> first =
        CompletableFuture.supplyAsync(
            () ->
                tx.execute(
                    s -> {
                      List<Object[]> rows = lease(100, 10);
                      firstHasLeased.countDown();
                      try {
                        secondDone.await();
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      return rows;
                    }));
    firstHasLeased.await();
    List<Object[]> second = tx.execute(s -> lease(100, 10));
    secondDone.countDown();
    List<Object[]> firstRows = first.get();

    Set<UUID> ids = new HashSet<>();
    firstRows.forEach(r -> ids.add((UUID) r[0]));
    second.forEach(r -> assertThat(ids.add((UUID) r[0])).isTrue());
    assertThat(firstRows).hasSize(15);
  }
}
