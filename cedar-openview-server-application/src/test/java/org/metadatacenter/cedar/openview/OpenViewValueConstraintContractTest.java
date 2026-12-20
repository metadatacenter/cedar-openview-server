package org.metadatacenter.cedar.openview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.dropwizard.testing.DropwizardTestSupport;
import io.dropwizard.testing.ResourceHelpers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.metadatacenter.model.CedarResourceType;
import org.metadatacenter.util.artifact.ArtifactYamlTranscoder;
import org.metadatacenter.util.json.JsonMapper;
import org.metadatacenter.util.test.EmbeddedCedarNeo4j;
import org.metadatacenter.util.test.OpenApiResponseContract;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Value constraints OpenView relays, as the artifact library renders them and the resource server serves them, satisfy
 * the schema OpenView's generated OpenAPI document gives them: a draft, a published revision and a composed
 * definition, read and downloaded. Every response schema in the document compiles.
 */
@Tag("integration")
class OpenViewValueConstraintContractTest {

  private static final String REPO = "https://repo.metadatacenter.orgx/value-constraints/";
  private static final String DRAFT = "11111111-2222-4333-8444-555555555501";
  private static final String PUBLISHED = "11111111-2222-4333-8444-555555555502";
  private static final String COMPOSED = "11111111-2222-4333-8444-555555555503";
  private static final Map<String, String> DOCUMENTS = new ConcurrentHashMap<>();
  private static HttpServer resource;

  static {
    try {
      resource = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      resource.createContext("/", exchange -> {
        String path = exchange.getRequestURI().getPath();
        String uuid = path.replaceFirst("^/open/value-constraints/", "").replaceFirst("/download$", "");
        String document = DOCUMENTS.get(uuid);
        byte[] bytes = (document == null ? "{\"statusCode\":404}" : document).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(document == null ? 404 : 200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
      });
      resource.start();
      EmbeddedCedarNeo4j.startAndRedirectEnvironment(Map.of(
          "CEDAR_OPENVIEW_HTTP_PORT", "0", "CEDAR_OPENVIEW_ADMIN_PORT", "0",
          "CEDAR_RESOURCE_SERVER_HOST", "127.0.0.1",
          "CEDAR_RESOURCE_HTTP_PORT", Integer.toString(resource.getAddress().getPort()),
          "CEDAR_MONGO_PORT", "1", "CEDAR_REDIS_PERSISTENT_PORT", "1"));
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final DropwizardTestSupport<OpenViewServerConfiguration> SERVER =
      new DropwizardTestSupport<>(OpenViewServerApplication.class, ResourceHelpers.resourceFilePath("test-config.yml"));
  private static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

  @BeforeAll
  static void start() throws Exception {
    ObjectNode draft = stored(DRAFT, "0.0.1", "bibo:draft");
    DOCUMENTS.put(DRAFT, draft.toString());
    DOCUMENTS.put(PUBLISHED, stored(PUBLISHED, "1.0.0", "bibo:published").toString());
    ObjectNode composed = stored(COMPOSED, "2.0.0", "bibo:published");
    composed.put("pav:previousVersion", REPO + PUBLISHED);
    ObjectNode rules = composed.putObject("_valueConstraints").put("datatype", "iri");
    ArrayNode values = rules.putArray("values");
    values.addObject().put("type", "reference").put("id", REPO + PUBLISHED).put("version", "1.0.0");
    ObjectNode intersection = values.addObject().put("type", "intersection");
    intersection.putArray("of").add(classOperand("0000066")).add(classOperand("0000540"));
    rules.putArray("exclude").add(classOperand("0000084"));
    DOCUMENTS.put(COMPOSED, composed.toString());
    SERVER.before();
  }

  @AfterAll
  static void stop() {
    SERVER.after();
    resource.stop(0);
  }

  @Test
  void relayedValueConstraintsSatisfyTheContract() throws Exception {
    OpenApiResponseContract contract = OpenApiResponseContract.ofService(OpenViewValueConstraintContractTest.class);
    contract.assertEveryResponseSchemaCompiles();
    for (String uuid : new String[]{DRAFT, PUBLISHED, COMPOSED}) {
      for (String suffix : new String[]{"", "/download"}) {
        HttpResponse<String> response = CLIENT.send(HttpRequest.newBuilder(URI.create("http://localhost:"
            + SERVER.getLocalPort() + "/value-constraints/" + uuid + suffix)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = JsonMapper.STRICT_MAPPER.readTree(response.body());
        assertEquals(REPO + uuid, body.path("@id").asText());
        contract.assertSatisfied("get", "/value-constraints/{id}" + suffix, 200, body);
      }
    }
    assertNotNull(contract.componentProblem("SchemaArtifactDocument",
        JsonMapper.STRICT_MAPPER.readTree(DOCUMENTS.get(COMPOSED))),
        "a value constraint is not a schema artifact, and the schema-artifact schema refuses it");
  }

  /** A value constraint as the artifact library renders it and the artifact server stores it. */
  private static ObjectNode stored(String uuid, String version, String status) throws Exception {
    ObjectNode document = (ObjectNode) JsonMapper.STRICT_MAPPER.readTree(ArtifactYamlTranscoder.yamlToJsonString("""
        type: value-constraint
        name: Specimen identifier
        description: Study specimen codes begin with SP-.
        datatype: xsd:string
        minLength: 6
        regex: '^SP-[A-Z0-9]+$'
        """, CedarResourceType.VALUE_CONSTRAINT));
    String user = "https://metadatacenter.org/users/11111111-2222-4333-8444-555555555500";
    return document.put("@id", REPO + uuid).put("pav:version", version).put("bibo:status", status)
        .put("pav:createdOn", "2026-12-19T10:00:00-08:00").put("pav:createdBy", user)
        .put("pav:lastUpdatedOn", "2026-12-19T10:00:00-08:00").put("oslc:modifiedBy", user);
  }

  private static ObjectNode classOperand(String code) {
    ObjectNode operand = JsonMapper.STRICT_MAPPER.createObjectNode();
    operand.put("type", "class").put("sourceAcronym", "CL").put("termIri", "http://purl.obolibrary.org/obo/CL_" + code)
        .put("termType", "class").put("termLabel", "cell " + code);
    operand.putObject("version").put("id", "c".repeat(64)).put("effectiveDate", "2026-07-01");
    return operand;
  }
}
