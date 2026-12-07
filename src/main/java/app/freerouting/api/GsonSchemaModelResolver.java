package app.freerouting.api;

import app.freerouting.settings.RouterSettings;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.databind.AnnotationIntrospector;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyName;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotatedField;
import com.fasterxml.jackson.databind.introspect.AnnotatedMember;
import com.fasterxml.jackson.databind.introspect.NopAnnotationIntrospector;
import com.google.gson.annotations.SerializedName;
import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.core.util.Json;
import java.lang.reflect.Modifier;

/**
 * Makes the OpenAPI schemas describe the JSON that the API actually reads and writes.
 *
 * <p>Request and response bodies go through Gson ({@link GsonMessageBodyHandler} and {@code
 * GsonProvider.GSON}), but swagger builds its schemas with Jackson. Left alone, the schemas use the
 * Java field names instead of the {@code @SerializedName} names, so a client that follows the
 * schema and sends {@code maxPasses} has the value silently ignored, because Gson only reads {@code
 * max_passes}. They also list getter-only properties that Gson never reads or writes.
 *
 * <p>This resolver gives swagger a Jackson mapper that follows Gson's rules instead: every
 * non-static, non-transient field, named by its {@code @SerializedName}. An explicit
 * {@code @Schema(name = ...)} still wins. It is registered through {@code
 * META-INF/services/io.swagger.v3.core.converter.ModelConverter}, so both {@code
 * /openapi/openapi.json} and the MCP tool schemas use it.
 */
public class GsonSchemaModelResolver extends ModelResolver {

  /** Creates the resolver; called by {@link java.util.ServiceLoader}. */
  public GsonSchemaModelResolver() {
    super(createMapper());
  }

  static ObjectMapper createMapper() {
    ObjectMapper mapper = Json.mapper().copy();
    mapper.setAnnotationIntrospector(
        AnnotationIntrospector.pair(
            new SerializedNameIntrospector(),
            mapper.getSerializationConfig().getAnnotationIntrospector()));
    mapper.setVisibility(
        mapper
            .getSerializationConfig()
            .getDefaultVisibilityChecker()
            .withFieldVisibility(Visibility.ANY)
            .withGetterVisibility(Visibility.NONE)
            .withIsGetterVisibility(Visibility.NONE)
            .withSetterVisibility(Visibility.NONE)
            .withCreatorVisibility(Visibility.NONE));
    return mapper;
  }

  /**
   * Reports a field's Gson {@code @SerializedName} as its JSON property name, and hides the
   * internal fields of JDK classes (for example {@code HashMap.threshold} in a class that extends
   * {@code HashMap}), which Gson never writes.
   */
  private static final class SerializedNameIntrospector extends NopAnnotationIntrospector {

    @Override
    public boolean hasIgnoreMarker(AnnotatedMember member) {
      if (member.getDeclaringClass().getName().startsWith("java.")) {
        return true;
      }
      if (member instanceof AnnotatedField field
          && Modifier.isTransient(field.getAnnotated().getModifiers())) {
        // RouterSettingsTypeAdapterFactory explicitly serializes and deserializes
        // RouterSettings.layers even though the field is marked transient.
        return !(field.getDeclaringClass() == RouterSettings.class
            && "layers".equals(field.getName()));
      }
      return false;
    }

    @Override
    public PropertyName findNameForSerialization(Annotated annotated) {
      return serializedName(annotated);
    }

    @Override
    public PropertyName findNameForDeserialization(Annotated annotated) {
      return serializedName(annotated);
    }

    private static PropertyName serializedName(Annotated annotated) {
      SerializedName serializedName = annotated.getAnnotation(SerializedName.class);
      return serializedName != null ? PropertyName.construct(serializedName.value()) : null;
    }
  }
}
