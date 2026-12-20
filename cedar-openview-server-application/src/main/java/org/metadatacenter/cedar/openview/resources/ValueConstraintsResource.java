package org.metadatacenter.cedar.openview.resources;

import com.codahale.metrics.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.metadatacenter.util.http.CedarError;
import org.metadatacenter.util.artifact.ValueConstraintDocument;
import org.metadatacenter.config.CedarConfig;
import org.metadatacenter.exception.CedarException;
import org.metadatacenter.model.CedarResourceType;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.metadatacenter.constant.CedarPathParameters.PP_ID;
import static org.metadatacenter.constant.CedarQueryParameters.QP_LANG;
import static org.metadatacenter.constant.CedarQueryParameters.QP_LIMIT;
import static org.metadatacenter.constant.CedarQueryParameters.QP_OFFSET;

@Path("/value-constraints")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Value constraints")
public class ValueConstraintsResource extends AbstractOpenViewResource {

  private static final String QP_FILTER = "filter";
  private static final String QP_COUNT = "count";
  private static final String QP_ACTIVE_ONLY = "activeOnly";

  public ValueConstraintsResource(CedarConfig cedarConfig) {
    super(cedarConfig);
  }

  @GET
  @Timed
  @Path("/{id}")
  @Operation(summary = "Get an open value constraint",
      description = "Return a value constraint that is open to everyone. An artifact is served when it is marked open, or when it sits under a folder that is. No credentials are involved, and none are forwarded. The resource server decides openness and serves the artifact from its `/open` route; this route relays that answer under OpenView's URL, so that a published OpenView link keeps resolving. "
          + "Artifact storage's internal `_id` is removed before the artifact is returned.")
  @ApiResponses({
      @ApiResponse(responseCode = "200", description = "The value constraint",
          content = @Content(schema = @Schema(implementation = ValueConstraintDocument.class))),
      @ApiResponse(responseCode = "401", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "The value constraint exists but is not open, and neither is any folder above it"),
      @ApiResponse(responseCode = "404", content = @Content(schema = @Schema(implementation = CedarError.class)), description = "No such value constraint"),
      @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "A required backend is unavailable")
  })
  public Response findValueConstraint(
      @Parameter(description = "Artifact identifier. Either the bare identifier or the full IRI is "
          + "accepted; a bare one is resolved to the IRI before lookup.", required = true)
      @PathParam(PP_ID) String id) throws CedarException {
    return resolveArtifact(id, CedarResourceType.VALUE_CONSTRAINT);
  }

  @GET @Timed @Path("/{id}/download")
  @Operation(summary = "Download an open value constraint as JSON")
  @ApiResponses({
      @ApiResponse(responseCode = "200", description = "The open value constraint",
          content = @Content(schema = @Schema(implementation = ValueConstraintDocument.class))),
      @ApiResponse(responseCode = "401", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "The value constraint exists but is not open, and neither is any folder above it"),
      @ApiResponse(responseCode = "404", content = @Content(schema = @Schema(implementation = CedarError.class)), description = "No such value constraint"),
      @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "A required backend is unavailable")
  })
  public Response downloadValueConstraint(@PathParam(PP_ID) String id) throws CedarException {
    return resolveArtifact(id, CedarResourceType.VALUE_CONSTRAINT, "/download");
  }

  @GET @Timed @Path("/{id}/expand")
  @Operation(summary = "List the terms an open coded value constraint admits",
      description = "Return one page of the terms an open coded value constraint admits. The resource server decides "
          + "openness, resolves every value constraint the open one references, and asks the terminology server to "
          + "expand the rules; this route relays that answer under OpenView's URL. Only the parameters this route "
          + "declares are forwarded, as sent, so the resource server decides openness before it judges any of them: "
          + "a closed value constraint answers 401 whatever its parameters, and an open one refuses a malformed one "
          + "with 400. No credential is involved or forwarded. The answer holds only terms, never the identity or "
          + "metadata of a value constraint the open one references, and it is never cached.")
  @ApiResponses({
      @ApiResponse(responseCode = "200", description = "One page of the expansion, or why it is unavailable",
          content = @Content(schema = @Schema(ref = "#/components/schemas/ValueConstraintExpansion"))),
      @ApiResponse(responseCode = "400", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "The value constraint is open, and it is not coded, a value constraint it references does not "
              + "resolve, limit, count or offset is not an integer, activeOnly is not true or false, limit or count is "
              + "outside 1 to 200, limit and count differ, offset is negative, or lang is malformed"),
      @ApiResponse(responseCode = "401", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "The value constraint exists but is not open, and neither is any folder above it"),
      @ApiResponse(responseCode = "403", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "A value constraint the open one references is not available"),
      @ApiResponse(responseCode = "404", content = @Content(schema = @Schema(implementation = CedarError.class)), description = "No such value constraint"),
      @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = CedarError.class)),
          description = "A required backend is unavailable")
  })
  public Response expandValueConstraint(
      @Parameter(description = "Artifact identifier. Either the bare identifier or the full IRI is accepted.",
          required = true)
      @PathParam(PP_ID) String id,
      @Parameter(description = "Keeps only the terms whose displayed label, IRI or code contains this text, "
          + "ignoring case.")
      @QueryParam(QP_FILTER) Optional<String> filter,
      @Parameter(description = "The most members to return, from 1 to 200. Defaults to 50.",
          schema = @Schema(type = "integer", minimum = "1", maximum = "200", defaultValue = "50"))
      @QueryParam(QP_LIMIT) Optional<String> limit,
      @Parameter(description = "Another name for limit, from 1 to 200. A request that sends both must give them "
          + "the same value.", schema = @Schema(type = "integer", minimum = "1", maximum = "200"))
      @QueryParam(QP_COUNT) Optional<String> count,
      @Parameter(description = "How many members of the ordered expansion to skip. Defaults to 0.",
          schema = @Schema(type = "integer", minimum = "0", defaultValue = "0"))
      @QueryParam(QP_OFFSET) Optional<String> offset,
      @Parameter(description = "Leaves out every term its source marks obsolete. It only narrows what the value "
          + "constraint admits. Defaults to false.", schema = @Schema(type = "boolean", defaultValue = "false"))
      @QueryParam(QP_ACTIVE_ONLY) Optional<String> activeOnly,
      @Parameter(description = "A BCP-47 language tag, such as fr. Each member displays its label in that language "
          + "when its release holds one.")
      @QueryParam(QP_LANG) Optional<String> lang) throws CedarException {
    // Only the parameters this route declares are forwarded, each as sent. The numbers and the flag are not parsed
    // here: the resource server decides openness first and only then refuses a malformed value, so a closed value
    // constraint answers 401 whatever its parameters say.
    Map<String, String> query = new LinkedHashMap<>();
    filter.ifPresent(v -> query.put(QP_FILTER, v));
    limit.ifPresent(v -> query.put(QP_LIMIT, v));
    count.ifPresent(v -> query.put(QP_COUNT, v));
    offset.ifPresent(v -> query.put(QP_OFFSET, v));
    activeOnly.ifPresent(v -> query.put(QP_ACTIVE_ONLY, v));
    lang.ifPresent(v -> query.put(QP_LANG, v));
    return resolveArtifact(id, CedarResourceType.VALUE_CONSTRAINT, "/expand", query);
  }
}
