package io.github.joseferrao20.hookrelay.common;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.ProblemDetail;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Spring Framework 7 leaves {@code type} null for default problem details, so Jackson 3 dropped
 * {@code "type":"about:blank"} from error bodies. Error bodies are frozen, so this serializer
 * writes the Spring Boot 3 shape again: type, title, status, detail, instance, extra properties.
 */
@Configuration(proxyBeanMethods = false)
public class ProblemDetailJsonConfig {

  @Bean
  JacksonModule problemDetailModule() {
    SimpleModule module = new SimpleModule("hookrelay-problem-detail");
    module.addSerializer(ProblemDetail.class, new ProblemDetailSerializer());
    return module;
  }

  static final class ProblemDetailSerializer extends StdSerializer<ProblemDetail> {

    ProblemDetailSerializer() {
      super(ProblemDetail.class);
    }

    @Override
    public void serialize(ProblemDetail pd, JsonGenerator gen, SerializationContext ctxt) {
      gen.writeStartObject();
      gen.writeStringProperty(
          "type", pd.getType() == null ? "about:blank" : pd.getType().toString());
      if (pd.getTitle() != null && !pd.getTitle().isEmpty()) {
        gen.writeStringProperty("title", pd.getTitle());
      }
      gen.writeNumberProperty("status", pd.getStatus());
      if (pd.getDetail() != null && !pd.getDetail().isEmpty()) {
        gen.writeStringProperty("detail", pd.getDetail());
      }
      if (pd.getInstance() != null) {
        gen.writeStringProperty("instance", pd.getInstance().toString());
      }
      Map<String, Object> properties = pd.getProperties();
      if (properties != null) {
        for (Map.Entry<String, Object> e : properties.entrySet()) {
          ctxt.defaultSerializeProperty(e.getKey(), e.getValue(), gen);
        }
      }
      gen.writeEndObject();
    }
  }
}
