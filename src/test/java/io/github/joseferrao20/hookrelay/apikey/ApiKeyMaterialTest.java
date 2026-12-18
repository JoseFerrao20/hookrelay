package io.github.joseferrao20.hookrelay.apikey;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ApiKeyMaterialTest {

  @Test
  void generatedKeysHaveTheDocumentedFormat() {
    String key = ApiKeyMaterial.generate();
    assertThat(key).hasSize(47).matches("^hrk_[A-Za-z0-9_-]{43}$");
    assertThat(ApiKeyMaterial.displayPrefix(key)).hasSize(10).isEqualTo(key.substring(0, 10));
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey(key)).isTrue();
  }

  @Test
  void generatedKeysAreUnique() {
    Set<String> keys = new HashSet<>();
    for (int i = 0; i < 5_000; i++) {
      keys.add(ApiKeyMaterial.generate());
    }
    assertThat(keys).hasSize(5_000);
  }

  @Test
  void hashIsLowercaseHexSha256() {
    // sha256("abc")
    assertThat(ApiKeyMaterial.hash("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    assertThat(ApiKeyMaterial.hash(ApiKeyMaterial.generate())).hasSize(64).matches("^[0-9a-f]+$");
  }

  @Test
  void onlyWellFormedCandidatesAreLookedUp() {
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey(null)).isFalse();
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey("short")).isFalse();
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey("x".repeat(47))).isFalse();
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey("hrk_" + "a".repeat(44))).isFalse();
    assertThat(ApiKeyMaterial.looksLikeDatabaseKey("hrk_" + "a".repeat(43))).isTrue();
  }

  @Test
  void stateIsDerivedFromRevocationThenExpiry() {
    Instant now = Instant.parse("2030-01-01T00:00:00Z");
    assertThat(ApiKeyState.of(null, null, now)).isEqualTo(ApiKeyState.ACTIVE);
    assertThat(ApiKeyState.of(null, now.plusSeconds(1), now)).isEqualTo(ApiKeyState.ACTIVE);
    assertThat(ApiKeyState.of(null, now, now)).isEqualTo(ApiKeyState.EXPIRED);
    assertThat(ApiKeyState.of(null, now.minusSeconds(1), now)).isEqualTo(ApiKeyState.EXPIRED);
    assertThat(ApiKeyState.of(now, null, now)).isEqualTo(ApiKeyState.REVOKED);
    assertThat(ApiKeyState.of(now, now.minusSeconds(5), now)).isEqualTo(ApiKeyState.REVOKED);
  }
}
