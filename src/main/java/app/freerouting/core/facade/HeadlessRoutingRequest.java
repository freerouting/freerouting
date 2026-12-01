package app.freerouting.core.facade;

import app.freerouting.settings.RouterSettings;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable configuration request for {@link FreeroutingHeadlessEngine}.
 *
 * <p>Provides fluent configuration for in-memory board inputs (DSN or KiCad JSON content), optional
 * rules file, optional session file, settings overrides, progress listener, cancellation token, and
 * output generation options.
 */
public record HeadlessRoutingRequest(
    byte[] dsnBytes,
    String designName,
    byte[] rulesBytes,
    String rulesName,
    RouterSettings settings,
    CancellationToken cancellationToken,
    HeadlessRoutingProgressListener progressListener,
    boolean runDrc,
    boolean computeSes,
    byte[] sessionBytes,
    String sessionName,
    byte[] kicadProjectBytes,
    String kicadProjectName,
    byte[] kicadDesignRulesBytes,
    String kicadDesignRulesName,
    byte[] kicadBoardBytes,
    String kicadBoardName,
    HeadlessCheckpointListener checkpointListener,
    RoutingScope routingScope) {

  /** Backward-compatible constructor without checkpoint listener or routing scope. */
  public HeadlessRoutingRequest(
      byte[] dsnBytes,
      String designName,
      byte[] rulesBytes,
      String rulesName,
      RouterSettings settings,
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      boolean runDrc,
      boolean computeSes,
      byte[] sessionBytes,
      String sessionName,
      byte[] kicadProjectBytes,
      String kicadProjectName,
      byte[] kicadDesignRulesBytes,
      String kicadDesignRulesName,
      byte[] kicadBoardBytes,
      String kicadBoardName) {
    this(
        dsnBytes,
        designName,
        rulesBytes,
        rulesName,
        settings,
        cancellationToken,
        progressListener,
        runDrc,
        computeSes,
        sessionBytes,
        sessionName,
        kicadProjectBytes,
        kicadProjectName,
        kicadDesignRulesBytes,
        kicadDesignRulesName,
        kicadBoardBytes,
        kicadBoardName,
        null,
        null);
  }

  /** Backward-compatible constructor without KiCad sidecar inputs. */
  public HeadlessRoutingRequest(
      byte[] dsnBytes,
      String designName,
      byte[] rulesBytes,
      String rulesName,
      RouterSettings settings,
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      boolean runDrc,
      boolean computeSes,
      byte[] sessionBytes,
      String sessionName) {
    this(
        dsnBytes,
        designName,
        rulesBytes,
        rulesName,
        settings,
        cancellationToken,
        progressListener,
        runDrc,
        computeSes,
        sessionBytes,
        sessionName,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /** Backward-compatible constructor without session or KiCad sidecar inputs. */
  public HeadlessRoutingRequest(
      byte[] dsnBytes,
      String designName,
      byte[] rulesBytes,
      String rulesName,
      RouterSettings settings,
      CancellationToken cancellationToken,
      HeadlessRoutingProgressListener progressListener,
      boolean runDrc,
      boolean computeSes) {
    this(
        dsnBytes,
        designName,
        rulesBytes,
        rulesName,
        settings,
        cancellationToken,
        progressListener,
        runDrc,
        computeSes,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  /** Validates inputs and defensively copies byte buffers to preserve immutability. */
  public HeadlessRoutingRequest {
    if (dsnBytes == null || dsnBytes.length == 0) {
      throw new IllegalArgumentException("dsnBytes must not be null or empty");
    }
    dsnBytes = dsnBytes.clone();
    rulesBytes = rulesBytes != null ? rulesBytes.clone() : null;
    sessionBytes = sessionBytes != null ? sessionBytes.clone() : null;
    kicadProjectBytes = kicadProjectBytes != null ? kicadProjectBytes.clone() : null;
    kicadDesignRulesBytes = kicadDesignRulesBytes != null ? kicadDesignRulesBytes.clone() : null;
    kicadBoardBytes = kicadBoardBytes != null ? kicadBoardBytes.clone() : null;
    settings = settings != null ? settings.clone() : null;
    if (designName == null || designName.isBlank()) {
      designName = "design.dsn";
    }
    if (cancellationToken == null) {
      cancellationToken = CancellationToken.none();
    }
  }

  @Override
  public byte[] dsnBytes() {
    return dsnBytes.clone();
  }

  @Override
  public byte[] rulesBytes() {
    return rulesBytes != null ? rulesBytes.clone() : null;
  }

  @Override
  public byte[] sessionBytes() {
    return sessionBytes != null ? sessionBytes.clone() : null;
  }

  @Override
  public byte[] kicadProjectBytes() {
    return kicadProjectBytes != null ? kicadProjectBytes.clone() : null;
  }

  @Override
  public byte[] kicadDesignRulesBytes() {
    return kicadDesignRulesBytes != null ? kicadDesignRulesBytes.clone() : null;
  }

  @Override
  public byte[] kicadBoardBytes() {
    return kicadBoardBytes != null ? kicadBoardBytes.clone() : null;
  }

  @Override
  public RouterSettings settings() {
    return settings != null ? settings.clone() : null;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof HeadlessRoutingRequest that)) {
      return false;
    }
    return runDrc == that.runDrc
        && computeSes == that.computeSes
        && Arrays.equals(dsnBytes, that.dsnBytes)
        && Objects.equals(designName, that.designName)
        && Arrays.equals(rulesBytes, that.rulesBytes)
        && Objects.equals(rulesName, that.rulesName)
        && Arrays.equals(sessionBytes, that.sessionBytes)
        && Objects.equals(sessionName, that.sessionName)
        && Arrays.equals(kicadProjectBytes, that.kicadProjectBytes)
        && Objects.equals(kicadProjectName, that.kicadProjectName)
        && Arrays.equals(kicadDesignRulesBytes, that.kicadDesignRulesBytes)
        && Objects.equals(kicadDesignRulesName, that.kicadDesignRulesName)
        && Arrays.equals(kicadBoardBytes, that.kicadBoardBytes)
        && Objects.equals(kicadBoardName, that.kicadBoardName)
        && Objects.equals(settings, that.settings)
        && Objects.equals(cancellationToken, that.cancellationToken)
        && Objects.equals(progressListener, that.progressListener)
        && Objects.equals(checkpointListener, that.checkpointListener)
        && Objects.equals(routingScope, that.routingScope);
  }

  @Override
  public int hashCode() {
    int result =
        Objects.hash(
            designName,
            rulesName,
            sessionName,
            kicadProjectName,
            kicadDesignRulesName,
            kicadBoardName,
            settings,
            cancellationToken,
            progressListener,
            checkpointListener,
            routingScope,
            runDrc,
            computeSes);
    result = 31 * result + Arrays.hashCode(dsnBytes);
    result = 31 * result + Arrays.hashCode(rulesBytes);
    result = 31 * result + Arrays.hashCode(sessionBytes);
    result = 31 * result + Arrays.hashCode(kicadProjectBytes);
    result = 31 * result + Arrays.hashCode(kicadDesignRulesBytes);
    result = 31 * result + Arrays.hashCode(kicadBoardBytes);
    return result;
  }

  /** Creates a new builder for {@link HeadlessRoutingRequest}. */
  public static Builder builder() {
    return new Builder();
  }

  /** Creates a request with default settings for the given raw DSN bytes. */
  public static HeadlessRoutingRequest of(byte[] dsnBytes) {
    return builder().dsnBytes(dsnBytes).build();
  }

  /** Creates a request with default settings for the given DSN string content. */
  public static HeadlessRoutingRequest of(String dsnContent) {
    return builder().dsnContent(dsnContent).build();
  }

  /**
   * Creates a request with default settings by reading all bytes from the given DSN input stream.
   */
  public static HeadlessRoutingRequest of(InputStream dsnStream) throws IOException {
    return builder().dsnStream(dsnStream).build();
  }

  /** Builder for constructing {@link HeadlessRoutingRequest} instances. */
  public static class Builder {
    private byte[] dsnBytes;
    private String designName = "design.dsn";
    private byte[] rulesBytes;
    private String rulesName;
    private byte[] sessionBytes;
    private String sessionName;
    private byte[] kicadProjectBytes;
    private String kicadProjectName;
    private byte[] kicadDesignRulesBytes;
    private String kicadDesignRulesName;
    private byte[] kicadBoardBytes;
    private String kicadBoardName;
    private RouterSettings settings;
    private CancellationToken cancellationToken = CancellationToken.none();
    private HeadlessRoutingProgressListener progressListener;
    private HeadlessCheckpointListener checkpointListener;
    private RoutingScope routingScope;
    private boolean runDrc = true;
    private boolean computeSes = true;

    /** Sets the input DSN file content as raw bytes. */
    public Builder dsnBytes(byte[] dsnBytes) {
      this.dsnBytes = dsnBytes;
      return this;
    }

    /** Sets the input DSN file content from a UTF-8 string. */
    public Builder dsnContent(String dsnContent) {
      if (dsnContent != null) {
        this.dsnBytes = dsnContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the input DSN file content from an input stream. */
    public Builder dsnStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.dsnBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the design name hint used in session headers and log messages. */
    public Builder designName(String designName) {
      this.designName = designName;
      return this;
    }

    /** Sets the optional RULES file content as raw bytes. */
    public Builder rulesBytes(byte[] rulesBytes) {
      this.rulesBytes = rulesBytes;
      return this;
    }

    /** Sets the optional RULES file content from a UTF-8 string. */
    public Builder rulesContent(String rulesContent) {
      if (rulesContent != null) {
        this.rulesBytes = rulesContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Sets the filename of the optional RULES file. */
    public Builder rulesName(String rulesName) {
      this.rulesName = rulesName;
      return this;
    }

    /** Sets the optional SESSION file (SES or KiCad JSON) content as raw bytes. */
    public Builder sessionBytes(byte[] sessionBytes) {
      this.sessionBytes = sessionBytes;
      return this;
    }

    /** Sets the optional SESSION file content from a UTF-8 string. */
    public Builder sessionContent(String sessionContent) {
      if (sessionContent != null) {
        this.sessionBytes = sessionContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional SESSION file content from an input stream. */
    public Builder sessionStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.sessionBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename of the optional SESSION file. */
    public Builder sessionName(String sessionName) {
      this.sessionName = sessionName;
      return this;
    }

    /** Sets the optional KiCad project ({@code .kicad_pro}) content as raw bytes. */
    public Builder kicadProjectBytes(byte[] kicadProjectBytes) {
      this.kicadProjectBytes = kicadProjectBytes;
      return this;
    }

    /** Sets the optional KiCad project ({@code .kicad_pro}) content from a UTF-8 string. */
    public Builder kicadProjectContent(String kicadProjectContent) {
      if (kicadProjectContent != null) {
        this.kicadProjectBytes = kicadProjectContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional KiCad project ({@code .kicad_pro}) content from an input stream. */
    public Builder kicadProjectStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadProjectBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename of the optional KiCad project ({@code .kicad_pro}) file. */
    public Builder kicadProjectName(String kicadProjectName) {
      this.kicadProjectName = kicadProjectName;
      return this;
    }

    /** Sets the optional KiCad custom design rules ({@code .kicad_dru}) content as raw bytes. */
    public Builder kicadDesignRulesBytes(byte[] kicadDesignRulesBytes) {
      this.kicadDesignRulesBytes = kicadDesignRulesBytes;
      return this;
    }

    /**
     * Sets the optional KiCad custom design rules ({@code .kicad_dru}) content from a UTF-8 string.
     */
    public Builder kicadDesignRulesContent(String kicadDesignRulesContent) {
      if (kicadDesignRulesContent != null) {
        this.kicadDesignRulesBytes = kicadDesignRulesContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /**
     * Reads the optional KiCad custom design rules ({@code .kicad_dru}) content from an input
     * stream.
     */
    public Builder kicadDesignRulesStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadDesignRulesBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename of the optional KiCad custom design rules ({@code .kicad_dru}) file. */
    public Builder kicadDesignRulesName(String kicadDesignRulesName) {
      this.kicadDesignRulesName = kicadDesignRulesName;
      return this;
    }

    /** Sets the optional KiCad board ({@code .kicad_pcb}) content as raw bytes. */
    public Builder kicadBoardBytes(byte[] kicadBoardBytes) {
      this.kicadBoardBytes = kicadBoardBytes;
      return this;
    }

    /** Sets the optional KiCad board ({@code .kicad_pcb}) content from a UTF-8 string. */
    public Builder kicadBoardContent(String kicadBoardContent) {
      if (kicadBoardContent != null) {
        this.kicadBoardBytes = kicadBoardContent.getBytes(StandardCharsets.UTF_8);
      }
      return this;
    }

    /** Reads the optional KiCad board ({@code .kicad_pcb}) content from an input stream. */
    public Builder kicadBoardStream(InputStream stream) throws IOException {
      if (stream != null) {
        this.kicadBoardBytes = stream.readAllBytes();
      }
      return this;
    }

    /** Sets the filename of the optional KiCad board ({@code .kicad_pcb}) file. */
    public Builder kicadBoardName(String kicadBoardName) {
      this.kicadBoardName = kicadBoardName;
      return this;
    }

    /** Sets custom router settings overrides (applied at highest priority). */
    public Builder settings(RouterSettings settings) {
      this.settings = settings;
      return this;
    }

    /** Sets the cooperative cancellation token. */
    public Builder cancellationToken(CancellationToken cancellationToken) {
      this.cancellationToken = cancellationToken;
      return this;
    }

    /** Sets an optional progress callback listener. */
    public Builder progressListener(HeadlessRoutingProgressListener progressListener) {
      this.progressListener = progressListener;
      return this;
    }

    /** Sets an optional checkpoint listener invoked with serialized SES on pass improvements. */
    public Builder checkpointListener(HeadlessCheckpointListener checkpointListener) {
      this.checkpointListener = checkpointListener;
      return this;
    }

    /** Sets an optional routing scope restricting routing to a subset of nets/components. */
    public Builder routingScope(RoutingScope routingScope) {
      this.routingScope = routingScope;
      return this;
    }

    /**
     * Configures whether to perform authoritative DRC checks upon completion. Defaults to {@code
     * true}.
     */
    public Builder runDrc(boolean runDrc) {
      this.runDrc = runDrc;
      return this;
    }

    /**
     * Configures whether to serialize the final board to Specctra SES format. Defaults to {@code
     * true}.
     */
    public Builder computeSes(boolean computeSes) {
      this.computeSes = computeSes;
      return this;
    }

    /** Builds the immutable {@link HeadlessRoutingRequest}. */
    public HeadlessRoutingRequest build() {
      return new HeadlessRoutingRequest(
          dsnBytes,
          designName,
          rulesBytes,
          rulesName,
          settings,
          cancellationToken,
          progressListener,
          runDrc,
          computeSes,
          sessionBytes,
          sessionName,
          kicadProjectBytes,
          kicadProjectName,
          kicadDesignRulesBytes,
          kicadDesignRulesName,
          kicadBoardBytes,
          kicadBoardName,
          checkpointListener,
          routingScope);
    }
  }
}
