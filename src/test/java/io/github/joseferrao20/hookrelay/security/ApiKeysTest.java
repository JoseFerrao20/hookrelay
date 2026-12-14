package io.github.joseferrao20.hookrelay.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApiKeysTest {

  private static final String KEY_A = "a".repeat(32);
  private static final String KEY_B = "b".repeat(32);

  @Test
  void namedKeyIsSplitAtTheFirstColon() {
    List<ApiKeys.Entry> entries = ApiKeys.parse(List.of("ops:" + KEY_A + ":tail"), List.of());
    assertThat(entries).hasSize(1);
    assertThat(entries.get(0).name()).isEqualTo("ops");
    assertThat(entries.get(0).key()).isEqualTo(KEY_A + ":tail");
    assertThat(entries.get(0).admin()).isFalse();
  }

  @Test
  void plainKeyGetsAFingerprintName() throws Exception {
    byte[] d = MessageDigest.getInstance("SHA-256").digest(KEY_A.getBytes(StandardCharsets.UTF_8));
    String expected = "key-" + HexFormat.of().formatHex(d).substring(0, 8);
    assertThat(ApiKeys.parse(List.of(KEY_A), List.of()).get(0).name()).isEqualTo(expected);
  }

  @Test
  void textBeforeColonThatIsNotAValidNameMakesItAPlainKey() {
    String entry = "Not_A_Name:" + "c".repeat(32);
    ApiKeys.Entry e = ApiKeys.parse(List.of(entry), List.of()).get(0);
    assertThat(e.key()).isEqualTo(entry);
    assertThat(e.name()).startsWith("key-");
  }

  @Test
  void adminKeysAreFlagged() {
    List<ApiKeys.Entry> entries = ApiKeys.parse(List.of(KEY_A), List.of("root:" + KEY_B));
    assertThat(entries).extracting(ApiKeys.Entry::admin).containsExactly(false, true);
    assertThat(entries.get(1).name()).isEqualTo("root");
  }

  @Test
  void duplicateNamesFail() {
    assertThatThrownBy(() -> ApiKeys.parse(List.of("ops:" + KEY_A), List.of("ops:" + KEY_B)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Duplicate API key name 'ops'");
  }

  @Test
  void sameKeyInBothListsFails() {
    assertThatThrownBy(() -> ApiKeys.parse(List.of("one:" + KEY_A), List.of("two:" + KEY_A)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("twice")
        .hasMessageNotContaining(KEY_A);
  }

  @Test
  void shortKeyFailsWithoutLeakingIt() {
    assertThatThrownBy(() -> ApiKeys.parse(List.of("ops:short-key"), List.of()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("at least 32")
        .hasMessageNotContaining("short-key");
  }

  @Test
  void authenticatorReturnsTheKeyNameAndRole() {
    ApiKeyAuthenticator auth =
        new ApiKeyAuthenticator(ApiKeys.parse(List.of("ops:" + KEY_A), List.of("root:" + KEY_B)));
    assertThat(auth.authenticate(KEY_A))
        .hasValueSatisfying(
            p -> {
              assertThat(p.name()).isEqualTo("ops");
              assertThat(p.admin()).isFalse();
            });
    assertThat(auth.authenticate(KEY_B))
        .hasValueSatisfying(
            p -> {
              assertThat(p.name()).isEqualTo("root");
              assertThat(p.admin()).isTrue();
            });
    assertThat(auth.authenticate("nope")).isEmpty();
    assertThat(auth.authenticate("")).isEmpty();
  }
}
