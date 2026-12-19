package io.github.pratham2105.maitre;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * End to end through the real filters, scheduler, Redis and Postgres (in throwaway containers),
 * with a fake llama.cpp, so it runs anywhere Docker runs, including CI.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"MAITRE_ADMIN_TOKEN=" + MaitreApplicationTests.ADMIN_TOKEN,
		"POSTGRES_PASSWORD=unused-the-container-supplies-it",
		"maitre.rate-limit.capacity=3",
		"maitre.rate-limit.refill-per-second=0.01"
})
class MaitreApplicationTests {

	static final String ADMIN_TOKEN = "test-admin-token-0123456789abcdef0123456789abcdef";

	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7");

	@Container
	@ServiceConnection(name = "redis")
	static GenericContainer<?> redis = new GenericContainer<>("redis:8.12.0").withExposedPorts(6379);

	static final FakeLlamaServer llama = FakeLlamaServer.start();

	@DynamicPropertySource
	static void pointAtFakeLlama(DynamicPropertyRegistry registry) {
		registry.add("maitre.llama-cpp.base-url", llama::baseUrl);
	}

	@AfterAll
	static void stopFakeLlama() {
		llama.stop();
	}

	@Value("${local.server.port}")
	int port;

	@Autowired
	JsonMapper json;

	@Autowired
	JdbcTemplate jdbc;

	private final HttpClient http = HttpClient.newHttpClient();

	@Test
	void healthIsOpenButChatNeedsAKey() throws Exception {
		assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
		assertThat(chat(null, false).statusCode()).isEqualTo(401);
	}

	@Test
	void keyThenCompletionThenStreamThenLogRowsThenRateLimit() throws Exception {
		JsonNode created = json.readTree(post("/admin/keys", ADMIN_TOKEN, "{\"name\":\"it\"}").body());
		String key = created.path("key").stringValue();
		long keyId = created.path("id").longValue();

		HttpResponse<String> once = chat(key, false);
		assertThat(once.statusCode()).isEqualTo(200);
		assertThat(once.body()).contains("Hello from fake llama");

		HttpResponse<String> streamed = chat(key, true);
		assertThat(streamed.statusCode()).isEqualTo(200);
		assertThat(streamed.body()).contains("[DONE]");

		awaitRows(keyId, 2); // rows are written off the request thread
		Integer streamTokens = jdbc.queryForObject(
				"SELECT output_tokens FROM request_log WHERE api_key_id = ? AND streaming", Integer.class, keyId);
		assertThat(streamTokens).isEqualTo(2); // exact count from the final chunk's timings

		assertThat(chat(key, false).statusCode()).isEqualTo(200); // third and last coin in the bucket
		HttpResponse<String> limited = chat(key, false);
		assertThat(limited.statusCode()).isEqualTo(429);
		assertThat(limited.headers().firstValue("Retry-After")).isPresent();
	}

	@Test
	void databaseStoresOnlyTheKeyHash() throws Exception {
		JsonNode created = json.readTree(post("/admin/keys", ADMIN_TOKEN, "{\"name\":\"hash-check\"}").body());
		String storedHash = jdbc.queryForObject(
				"SELECT key_hash FROM api_keys WHERE id = ?", String.class, created.path("id").longValue());

		assertThat(storedHash).hasSize(64).doesNotContain(created.path("key").stringValue());
	}

	private HttpResponse<String> chat(String key, boolean stream) throws Exception {
		String body = "{\"model\":\"fake\",\"stream\":" + stream
				+ ",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}";
		return post("/v1/chat/completions", key, body);
	}

	private HttpResponse<String> post(String path, String bearer, String body) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
				.timeout(Duration.ofSeconds(10))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body));
		if (bearer != null) {
			request.header("Authorization", "Bearer " + bearer);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> get(String path) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	// 127.0.0.1, not "localhost": the gateway binds 127.0.0.1, and localhost can resolve to IPv6 ::1.
	private URI uri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

	private void awaitRows(long keyId, int expected) throws InterruptedException {
		long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
		while (rowCount(keyId) < expected) {
			if (System.nanoTime() > deadline) {
				throw new AssertionError("expected " + expected + " request_log rows, got " + rowCount(keyId));
			}
			Thread.sleep(50);
		}
	}

	private int rowCount(long keyId) {
		return jdbc.queryForObject("SELECT count(*) FROM request_log WHERE api_key_id = ?", Integer.class, keyId);
	}
}