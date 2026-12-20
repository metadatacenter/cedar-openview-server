package org.metadatacenter.cedar.openview;

import com.sun.net.httpserver.HttpServer;
import io.dropwizard.testing.DropwizardTestSupport;
import io.dropwizard.testing.ResourceHelpers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.metadatacenter.util.test.EmbeddedCedarNeo4j;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots the real OpenView application against a controlled resource HTTP peer, which decides whether a value
 * constraint is open and expands it. OpenView relays the expansion, forwarding only the parameters its route declares,
 * encoded, and no credential, and never lets the answer be cached.
 */
@Tag("integration")
class OpenViewValueConstraintExpandProxyTest {
  private static final String UUID = "11111111-2222-3333-4444-555555555555";
  private static final String UPSTREAM_PATH = "/open/value-constraints/" + UUID + "/expand";
  private static final String EXPANSION = "{\"status\":\"complete\",\"total\":1,\"totalCapped\":false,\"offset\":0,"
      + "\"limit\":50,\"members\":[{\"iri\":\"http://purl.obolibrary.org/obo/CL_0000066\",\"inactive\":false}],"
      + "\"diagnostics\":[]}";
  private static HttpServer resource;
  private static final List<URI> requests = new ArrayList<>();
  private static final List<Map<String, List<String>>> headers = new ArrayList<>();
  private static final AtomicInteger status = new AtomicInteger(200);
  private static volatile String body = EXPANSION;

  static {
    try {
      resource = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      resource.createContext("/", exchange -> {
        requests.add(exchange.getRequestURI());
        headers.add(new HashMap<>(exchange.getRequestHeaders()));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=86400");
        exchange.sendResponseHeaders(status.get(), bytes.length);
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

  @BeforeAll static void start() throws Exception { SERVER.before(); }
  @AfterAll static void stop() { SERVER.after(); resource.stop(0); }

  @Test void relaysTheExpansionWithOnlyDeclaredParametersEncodedAndNoCredential() throws Exception {
    status.set(200);
    body = EXPANSION;
    for (String id : List.of(UUID, "https://repo.metadatacenter.orgx/value-constraints/" + UUID)) {
      int before = requests.size();
      var response = get("/value-constraints/" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "/expand"
          + "?filter=" + URLEncoder.encode("T cell & B=cell", StandardCharsets.UTF_8) + "&limit=20&count=20&offset=40"
          + "&activeOnly=true&lang=pt-BR&url=http://untrusted.example/&apiKey=secret&format=yaml", true);

      assertEquals(200, response.statusCode(), response.body());
      assertEquals(EXPANSION, response.body(), "the expansion is relayed unchanged");
      assertEquals(List.of("no-store"), response.headers().allValues("Cache-Control"));
      assertEquals(before + 1, requests.size());
      URI upstream = requests.get(before);
      assertEquals(UPSTREAM_PATH, upstream.getRawPath());
      assertEquals(Map.of("filter", "T cell & B=cell", "limit", "20", "count", "20", "offset", "40",
          "activeOnly", "true", "lang", "pt-BR"), query(upstream),
          "only the declared parameters travel, never the caller's raw query");
      assertTrue(headers.get(before).keySet().stream().noneMatch(name ->
          name.equalsIgnoreCase("Authorization") || name.equalsIgnoreCase("Cookie")
              || name.equalsIgnoreCase("X-CEDAR-Artifact-Service-Key")), "no credential is forwarded");
    }
  }

  @Test void forwardsNoQueryWhenTheCallerSendsNoDeclaredParameter() throws Exception {
    status.set(200);
    body = EXPANSION;
    int before = requests.size();
    var response = get("/value-constraints/" + UUID + "/expand?unknown=1&page=2", false);
    assertEquals(200, response.statusCode(), response.body());
    assertEquals(UPSTREAM_PATH, requests.get(before).getRawPath());
    assertNull(requests.get(before).getRawQuery(), "an undeclared parameter is dropped");

    get("/value-constraints/" + UUID + "/expand?count=7&activeOnly=FALSE", false);
    assertEquals(Map.of("count", "7", "activeOnly", "FALSE"), query(requests.get(before + 1)),
        "each declared value travels as sent, for the resource server to judge");
  }

  @Test void relaysRefusalsUnchangedWithoutRetry() throws Exception {
    body = "{\"statusCode\":400,\"errorKey\":\"invalidInput\",\"message\":\"limit must be an integer from 1 to 200\"}";
    for (int code : List.of(400, 401, 403, 404, 503)) {
      status.set(code);
      int before = requests.size();
      var response = get("/value-constraints/" + UUID + "/expand?limit=500", false);
      assertEquals(code, response.statusCode(), response.body());
      assertEquals(body, response.body());
      assertEquals(List.of("no-store"), response.headers().allValues("Cache-Control"));
      assertEquals(before + 1, requests.size(), "a refusal is relayed once, never retried");
      assertEquals(Map.of("limit", "500"), query(requests.get(before)),
          "the resource server, not OpenView, judges the page");
    }
  }

  /**
   * A malformed number or flag is relayed as sent rather than refused here, so the resource server decides openness
   * first: a closed value constraint answers 401 and an open one 400, whatever OpenView could have judged.
   */
  @Test void relaysAMalformedParameterSoOpennessIsDecidedFirst() throws Exception {
    for (int code : List.of(401, 400)) {
      status.set(code);
      body = "{\"statusCode\":" + code + "}";
      int before = requests.size();
      var response = get("/value-constraints/" + UUID + "/expand?activeOnly=yes&limit=abc&offset=x&count=1.5", false);
      assertEquals(code, response.statusCode(), response.body());
      assertEquals(List.of("no-store"), response.headers().allValues("Cache-Control"));
      assertEquals(before + 1, requests.size(), "the resource server judges the parameters");
      assertEquals(Map.of("activeOnly", "yes", "limit", "abc", "offset", "x", "count", "1.5"),
          query(requests.get(before)));
    }
    body = EXPANSION;
    status.set(200);
  }

  private static Map<String, String> query(URI upstream) {
    Map<String, String> forwarded = new TreeMap<>();
    if (upstream.getRawQuery() == null) return forwarded;
    for (String pair : upstream.getRawQuery().split("&")) {
      String[] parts = pair.split("=", 2);
      forwarded.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
          URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
    }
    return forwarded;
  }

  private static HttpResponse<String> get(String path, boolean credentials) throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + SERVER.getLocalPort() + path));
    if (credentials) request.header("Authorization", "apiKey deliberately-invalid")
        .header("Cookie", "session=private").header("X-CEDAR-Artifact-Service-Key", "caller-secret");
    return CLIENT.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
  }
}
