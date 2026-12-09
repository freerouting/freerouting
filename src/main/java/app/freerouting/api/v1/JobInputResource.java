package app.freerouting.api.v1;

import static app.freerouting.util.gson.GsonProvider.GSON;

import app.freerouting.analytics.FRTelemetry;
import app.freerouting.api.BaseController;
import app.freerouting.api.dto.BoardFilePayload;
import app.freerouting.core.RoutingJob;
import app.freerouting.core.RoutingJobState;
import app.freerouting.core.Session;
import app.freerouting.io.FileFormat;
import app.freerouting.management.jobs.RoutingJobScheduler;
import app.freerouting.management.sessions.SessionManager;
import app.freerouting.settings.RouterSettings;
import app.freerouting.util.TextManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Base64;
import java.util.UUID;

/**
 * JAX-RS resource for the routing job API.
 *
 * <p>This resource is intentionally split from the compatibility façade {@link JobControllerV1} so
 * that the public endpoint contract remains unchanged while the API surface is easier to maintain.
 */
@Path("/v1/jobs")
@Tag(
    name = "Jobs",
    description =
        "Routing job management endpoints for creating, monitoring, and controlling PCB routing"
            + " jobs")
public class JobInputResource extends BaseController {

  private static final int MAX_INPUT_PAYLOAD_BYTES = 100 * 1024 * 1024; // 100 MB max payload limit

  /** Default constructor for JobInputResource. */
  public JobInputResource() {}

  /**
   * Enqueues a new routing job within the given session.
   *
   * <p>The job is created in {@code QUEUED} state. Both an input file and router settings must be
   * uploaded before the job can be transitioned to {@code READY_TO_START} via {@code PUT
   * /v1/jobs/{jobId}/start}.
   */
  @Operation(
      summary = "Enqueue new routing job",
      description =
          "Creates and enqueues a new PCB routing job within a session. This is Step 2 of the"
              + " routing pipeline. Next, call upload_job_input_file using the returned jobId.")
  @RequestBody(
      description = "Routing job configuration",
      required = true,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = RoutingJob.class)))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Job enqueued successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(
            responseCode = "400",
            description = "Invalid job data or session ID",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    examples = @ExampleObject(value = "{\"error\":\"The job data is invalid.\"}")))
      })
  @POST
  @Path("/enqueue")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response enqueueJob(String requestBody) {
    // Authenticate the user
    final UUID userId = authenticateUser();

    RoutingJob job;
    try {
      job = GSON.fromJson(requestBody, RoutingJob.class);
    } catch (JsonParseException e) {
      // Malformed JSON, or a session_id that is not a UUID
      job = null;
    }
    if (job == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job data is invalid.\"}")
          .build();
    }
    if (job.sessionId == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session_id field is required.\"}")
          .build();
    }

    // Check if the sessionId references a valid session
    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    job.userId = session.userId;
    job.apiKeyHash = session.apiKeyHash;

    var request = GSON.toJson(job);
    try {
      // Enqueue the job
      job = RoutingJobScheduler.getInstance().enqueueJob(job);
      RoutingJobScheduler.getInstance().saveJob(job);

      // Save the job when the settings, input or output was updated
      job.addSettingsUpdatedEventListener(
          e -> RoutingJobScheduler.getInstance().saveJob(e.getJob()));
      job.addInputUpdatedEventListener(e -> RoutingJobScheduler.getInstance().saveJob(e.getJob()));
      job.addOutputUpdatedEventListener(e -> RoutingJobScheduler.getInstance().saveJob(e.getJob()));
    } catch (Exception e) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"" + e.getMessage() + "\"}")
          .build();
    }

    // Return the job object
    var response = GSON.toJson(job);
    FRTelemetry.apiEndpointCalled("POST v1/jobs/enqueue", request, response, userId);
    return Response.ok(response).build();
  }

  /**
   * Updates the {@link RouterSettings} for a job that is still in {@code QUEUED} state.
   *
   * <p>The body is deserialized as a partial {@code RouterSettings} object; only the fields present
   * in the JSON are applied via the settings merger pipeline.
   */
  @Operation(
      summary = "Update job settings",
      description =
          "Updates the router settings for a queued job. This is optional Step 3.5 before"
              + " starting. Next, call start_job.")
  @RequestBody(
      description = "Router settings configuration",
      required = true,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = RouterSettings.class)))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings updated successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(responseCode = "400", description = "Invalid settings or job already started")
      })
  @POST
  @Path("/{jobId}/settings")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response changeSettings(
      @Parameter(
              description = "Unique identifier of the job",
              example = "550e8400-e29b-41d4-a716-446655440000")
          @PathParam("jobId")
          String jobId,
      String requestBody) {
    // Authenticate the user
    UUID userId = authenticateUser();

    // Get the job based on the jobId
    var job = RoutingJobScheduler.getInstance().getJob(jobId);

    // If the job does not exist, return a 404 response
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    // Check if the sessionId references a valid session
    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    // Check if the job is queued and have not started yet
    if (job.state != RoutingJobState.QUEUED) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job is already started and cannot be changed.\"}")
          .build();
    }

    RouterSettings routerSettings;
    try {
      routerSettings = GSON.fromJson(requestBody, RouterSettings.class);
    } catch (JsonParseException e) {
      // Malformed JSON, or a value of the wrong type
      routerSettings = null;
    }
    if (routerSettings == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The router settings are invalid.\"}")
          .build();
    }

    // Change the settings of the job
    job.setSettings(routerSettings);
    if (job.board != null) {
      job.routerSettings.applyBoardSpecificOptimizations(job.board);
      job.routerSettings.applyNetClassExclusions(job.board);
    }

    // Return the job object
    var response = GSON.toJson(job);
    FRTelemetry.apiEndpointCalled(
        "POST v1/jobs/" + jobId + "/settings", GSON.toJson(routerSettings), response, userId);
    return Response.ok(response).build();
  }

  /**
   * Retrieves the effective merged router settings for a job, including board-specific
   * optimizations and validation warnings (unknown net classes, clamped values).
   */
  @Operation(
      summary = "Get effective router settings",
      description =
          "Returns the effective merged router settings for a job after resolving all"
              + " configuration layers (defaults, DSN, rules, CLI, and API overrides),"
              + " board-specific optimizations, and preflight validation warnings.")
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Effective router settings retrieved successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RouterSettings.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(responseCode = "400", description = "Invalid request or session")
      })
  @GET
  @Path("/{jobId}/settings")
  @Produces(MediaType.APPLICATION_JSON)
  public Response getEffectiveSettings(
      @Parameter(description = "ID of the job to inspect", required = true) @PathParam("jobId")
          String jobId) {
    UUID userId = authenticateUser();

    var job = RoutingJobScheduler.getInstance().getJob(jobId);
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    RouterSettings effectiveSettings;
    if (job.board != null) {
      effectiveSettings =
          job.routerSettings != null ? job.routerSettings.clone() : new RouterSettings();
      effectiveSettings.applyBoardSpecificOptimizations(job.board);
      effectiveSettings.validateAgainstBoard(job.board);
    } else if (job.input != null && job.input.getData() != null) {
      try {
        var tempJob = new RoutingJob(job.sessionId);
        if (job.routerSettings != null) {
          tempJob.routerSettings = job.routerSettings.clone();
        }
        var compositeInput = new app.freerouting.management.CompositeBoardInput();
        compositeInput.setDesign(job.input.getData().readAllBytes(), job.input.getFilename());
        if (job.rules != null && job.rules.getData() != null) {
          compositeInput.setRules(job.rules.getData().readAllBytes(), job.rules.getFilename());
        }
        compositeInput.assembleBoard(tempJob);
        effectiveSettings = tempJob.routerSettings;
        if (effectiveSettings == null) {
          effectiveSettings = new RouterSettings();
        }
        effectiveSettings.applyBoardSpecificOptimizations(tempJob.board);
        effectiveSettings.validateAgainstBoard(tempJob.board);
      } catch (Exception e) {
        effectiveSettings =
            job.routerSettings != null ? job.routerSettings.clone() : new RouterSettings();
        effectiveSettings.validate();
      }
    } else {
      effectiveSettings =
          job.routerSettings != null ? job.routerSettings.clone() : new RouterSettings();
      effectiveSettings.validate();
    }

    effectiveSettings.populateEffectiveLayerCosts();
    var response = GSON.toJson(effectiveSettings);
    FRTelemetry.apiEndpointCalled("GET v1/jobs/" + jobId + "/settings", null, response, userId);
    return Response.ok(response).build();
  }

  /**
   * Upload the input of the job, typically in Specctra DSN format. Note: the input file limit
   * depends on the server configuration, but it is at least 1MB and typically 30MBs if hosted by
   * ASP.NET Core web server.
   */
  @Operation(
      summary = "Upload job input file",
      description =
          "Uploads the input PCB design file for a routing job, typically in Specctra DSN format."
              + " The file must be Base64-encoded. For MCP/LLM clients, it is recommended to use"
              + " the local 'encode_base64' tool to perform this conversion rather than running"
              + " terminal commands (like powershell or base64). Note: File size limit depends on"
              + " server configuration (typically 1-30MB).")
  @RequestBody(
      description = "Board file payload with Base64-encoded data",
      required = true,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = BoardFilePayload.class)))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Input uploaded successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(
            responseCode = "400",
            description = "Invalid input data or job already started")
      })
  @POST
  @Path("/{jobId}/input")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response uploadInput(
      @Parameter(
              description = "Unique identifier of the job",
              example = "550e8400-e29b-41d4-a716-446655440000")
          @PathParam("jobId")
          String jobId,
      String requestBody) {
    // Authenticate the user
    UUID userId = authenticateUser();

    // Get the job based on the jobId
    var job = RoutingJobScheduler.getInstance().getJob(jobId);

    // If the job does not exist, return a 404 response
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    // Check if the sessionId references a valid session
    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    // Check if the job is queued and have not started yet
    if (job.state != RoutingJobState.QUEUED) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job is already started and cannot be changed.\"}")
          .build();
    }

    BoardFilePayload input;
    try {
      input = GSON.fromJson(requestBody, BoardFilePayload.class);
    } catch (JsonParseException e) {
      input = null;
    }
    if (input == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The input data is invalid.\"}")
          .build();
    }

    if ((input.dataBase64 == null) || (input.dataBase64.isEmpty())) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(
              "{\"error\":\"The input data must be base-64 encoded and put into the"
                  + " \\\"data\\\" field.\"}")
          .build();
    }

    if (input.dataBase64.length() > (long) MAX_INPUT_PAYLOAD_BYTES * 4 / 3 + 1024) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"Input file exceeds maximum allowed size of 100MB.\"}")
          .build();
    }

    // Decode the base64 encoded input data to a byte array
    byte[] inputByteArray;
    try {
      inputByteArray = Base64.getDecoder().decode(input.dataBase64);
    } catch (IllegalArgumentException e) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"Invalid base64 encoding for input file.\"}")
          .build();
    }

    if (inputByteArray.length > MAX_INPUT_PAYLOAD_BYTES) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"Input file exceeds maximum allowed size of 100MB.\"}")
          .build();
    }

    if (!job.setInput(inputByteArray)) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The input data is invalid.\"}")
          .build();
    } else {
      if (job.input.getFilename().isEmpty()) {
        job.input.setFilename(job.name);
      }

      if (job.routerSettings == null) {
        job.routerSettings = new RouterSettings();
      }
      job.routerSettings.setLayerCount(job.input.statistics.layers.totalCount);
      job.fireSettingsUpdatedEvent();

      var request =
          GSON.toJson(input)
              .replace(input.dataBase64, TextManager.shortenString(input.dataBase64, 4));
      var response = GSON.toJson(job);
      FRTelemetry.apiEndpointCalled("POST v1/jobs/" + jobId + "/input", request, response, userId);
      return Response.ok(response).build();
    }
  }

  /** Upload design rules for the job in Specctra RULES format (.rules). */
  @Operation(
      summary = "Upload job design rules file",
      description =
          "Uploads a Specctra design rules (.rules) file for a routing job. The file must be"
              + " Base64-encoded. For MCP/LLM clients, it is recommended to use the local"
              + " 'encode_base64' tool to perform this conversion rather than running terminal"
              + " commands.")
  @RequestBody(
      description = "Board file payload with Base64-encoded rules data",
      required = true,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = BoardFilePayload.class)))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "Rules uploaded successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(
            responseCode = "400",
            description = "Invalid rules data or job already started")
      })
  @POST
  @Path("/{jobId}/rules")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response uploadRules(
      @Parameter(
              description = "Unique identifier of the job",
              example = "550e8400-e29b-41d4-a716-446655440000")
          @PathParam("jobId")
          String jobId,
      String requestBody) {
    UUID userId = authenticateUser();

    var job = RoutingJobScheduler.getInstance().getJob(jobId);
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    if (job.state != RoutingJobState.QUEUED) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job is already started and cannot be changed.\"}")
          .build();
    }

    BoardFilePayload payload;
    try {
      payload = GSON.fromJson(requestBody, BoardFilePayload.class);
    } catch (JsonParseException e) {
      payload = null;
    }
    if (payload == null || payload.dataBase64 == null || payload.dataBase64.isEmpty()) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(
              "{\"error\":\"The rules data must be base-64 encoded and put into the \\\"data\\\""
                  + " field.\"}")
          .build();
    }

    byte[] rulesByteArray;
    try {
      rulesByteArray = Base64.getDecoder().decode(payload.dataBase64);
    } catch (IllegalArgumentException e) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"Invalid base64 encoding for rules file.\"}")
          .build();
    }

    if (rulesByteArray.length > MAX_INPUT_PAYLOAD_BYTES) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"Rules file exceeds maximum allowed size of 100MB.\"}")
          .build();
    }

    if (!job.setRules(rulesByteArray)) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The rules data is invalid.\"}")
          .build();
    }

    if (payload.getFilename() != null && !payload.getFilename().isEmpty()) {
      job.rules.setFilename(payload.getFilename());
    } else {
      job.rules.setFilename(job.name != null ? job.name + ".rules" : "design.rules");
    }

    var request =
        GSON.toJson(payload)
            .replace(payload.dataBase64, TextManager.shortenString(payload.dataBase64, 4));
    var response = GSON.toJson(job);
    FRTelemetry.apiEndpointCalled("POST v1/jobs/" + jobId + "/rules", request, response, userId);
    return Response.ok(response).build();
  }

  /**
   * Upload a KiCad file of the design for the job: its custom design rules ({@code .kicad_dru}),
   * its project ({@code .kicad_pro}) or its board ({@code .kicad_pcb}), as {@code -de} takes them.
   */
  @Operation(
      summary = "Upload a KiCad file of the design",
      description =
          "Uploads a KiCad file that goes with a Specctra DSN design, as the -de command line"
              + " argument takes it: the custom design rules (.kicad_dru), the project"
              + " (.kicad_pro) or the board (.kicad_pcb). The 'filename' field is required, and its"
              + " extension says which file it is. The file must be Base64-encoded. It is read"
              + " when it is uploaded: a file that cannot be read is refused with 400, and the job"
              + " keeps the file of the same kind it had. Uploading a file of the same kind again"
              + " replaces it. Nothing is read from the disk of the server:"
              + " a file that is not uploaded is not used.")
  @RequestBody(
      description = "Board file payload with the Base64-encoded file and its file name",
      required = true,
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = BoardFilePayload.class)))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "KiCad file uploaded and read successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(
            responseCode = "400",
            description =
                "Missing or unknown file name, invalid or unreadable file, or job already started")
      })
  @POST
  @Path("/{jobId}/kicad")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response uploadKiCadFile(
      @Parameter(
              description = "Unique identifier of the job",
              example = "550e8400-e29b-41d4-a716-446655440000")
          @PathParam("jobId")
          String jobId,
      String requestBody) {
    UUID userId = authenticateUser();

    var job = RoutingJobScheduler.getInstance().getJob(jobId);
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    if (job.state != RoutingJobState.QUEUED) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job is already started and cannot be changed.\"}")
          .build();
    }

    BoardFilePayload payload;
    try {
      payload = GSON.fromJson(requestBody, BoardFilePayload.class);
    } catch (RuntimeException e) {
      payload = null;
    }
    if (payload == null || payload.dataBase64 == null || payload.dataBase64.isEmpty()) {
      return badRequest("The KiCad file must be base-64 encoded and put into the \"data\" field.");
    }
    String filename = payload.getFilename();
    if (filename == null || filename.isBlank()) {
      return badRequest(
          "The \"filename\" field is required: its extension (.kicad_dru, .kicad_pro or"
              + " .kicad_pcb) says which KiCad file this is.");
    }
    if (payload.dataBase64.length() > (long) MAX_INPUT_PAYLOAD_BYTES * 4 / 3 + 1024) {
      return badRequest("The KiCad file exceeds the maximum allowed size of 100MB.");
    }

    byte[] content;
    try {
      content = Base64.getDecoder().decode(payload.dataBase64);
    } catch (IllegalArgumentException e) {
      return badRequest("Invalid base64 encoding for the KiCad file.");
    }
    if (content.length > MAX_INPUT_PAYLOAD_BYTES) {
      return badRequest("The KiCad file exceeds the maximum allowed size of 100MB.");
    }

    try {
      job.setKiCadFile(content, filename);
    } catch (IllegalArgumentException e) {
      return badRequest(e.getMessage());
    }

    var request =
        GSON.toJson(payload)
            .replace(payload.dataBase64, TextManager.shortenString(payload.dataBase64, 4));
    var response = GSON.toJson(job);
    FRTelemetry.apiEndpointCalled("POST v1/jobs/" + jobId + "/kicad", request, response, userId);
    return Response.ok(response).build();
  }

  private static Response badRequest(String message) {
    JsonObject error = new JsonObject();
    error.addProperty("error", message);
    return Response.status(Response.Status.BAD_REQUEST).entity(error.toString()).build();
  }

  /**
   * Upload the input of the job in KiCad JSON format. The JSON payload is sent as the raw request
   * body (not Base64-encoded), which is more efficient for the IPC bridge workflow where the Python
   * plugin serializes the KiCad board directly to JSON.
   */
  @Operation(
      summary = "Upload job input in KiCad JSON format",
      description =
          """
          Uploads the input PCB design file in KiCad JSON format. The JSON is sent as the raw
          request body (not Base64-encoded). This endpoint is optimized for the KiCad IPC bridge
          workflow.
          """)
  @RequestBody(
      description = "KiCad JSON board data (raw JSON, not Base64-encoded)",
      required = true,
      content = @Content(mediaType = MediaType.APPLICATION_JSON))
  @ApiResponses(
      value = {
        @ApiResponse(
            responseCode = "200",
            description = "JSON input uploaded successfully",
            content =
                @Content(
                    mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = RoutingJob.class))),
        @ApiResponse(responseCode = "404", description = "Job not found"),
        @ApiResponse(responseCode = "400", description = "Invalid JSON data or job already started")
      })
  @POST
  @Path("/{jobId}/input/json")
  @Produces(MediaType.APPLICATION_JSON)
  @Consumes(MediaType.APPLICATION_JSON)
  public Response uploadInputJson(
      @Parameter(
              description = "Unique identifier of the job",
              example = "550e8400-e29b-41d4-a716-446655440000")
          @PathParam("jobId")
          String jobId,
      String jsonBody) {
    UUID userId = authenticateUser();

    var job = RoutingJobScheduler.getInstance().getJob(jobId);
    if (job == null) {
      return Response.status(Response.Status.NOT_FOUND)
          .entity("{\"error\":\"Job not found.\"}")
          .build();
    }

    Session session = SessionManager.getInstance().getSession(job.sessionId.toString(), userId);
    if (session == null) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The session ID '" + job.sessionId + "' is invalid.\"}")
          .build();
    }

    if (job.state != RoutingJobState.QUEUED) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The job is already started and cannot be changed.\"}")
          .build();
    }

    if (jsonBody == null || jsonBody.isBlank()) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The JSON input data must not be empty.\"}")
          .build();
    }

    if (jsonBody.length() > MAX_INPUT_PAYLOAD_BYTES) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"JSON payload exceeds maximum allowed size of 100MB.\"}")
          .build();
    }

    // Store the raw JSON bytes as the input, marking format as JSON
    byte[] jsonBytes = jsonBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    if (!job.setInput(jsonBytes)) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("{\"error\":\"The JSON input data is invalid.\"}")
          .build();
    }

    // Force the format to JSON (setInput may auto-detect, but be explicit)
    job.input.format = FileFormat.KICAD_DESIGN_JSON;
    if (job.input.getFilename().isEmpty()) {
      job.input.setFilename(job.name);
    }

    if (job.routerSettings == null) {
      job.routerSettings = new RouterSettings();
    }
    job.routerSettings.setLayerCount(job.input.statistics.layers.totalCount);
    job.fireSettingsUpdatedEvent();

    var request = TextManager.shortenString(jsonBody, 200);
    var response = GSON.toJson(job);
    FRTelemetry.apiEndpointCalled(
        "POST v1/jobs/" + jobId + "/input/json", request, response, userId);
    return Response.ok(response).build();
  }
}
