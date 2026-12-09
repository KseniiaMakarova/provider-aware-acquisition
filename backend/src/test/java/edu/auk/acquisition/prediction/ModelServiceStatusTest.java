package edu.auk.acquisition.prediction;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import edu.auk.acquisition.config.AcquisitionProperties;
import edu.auk.acquisition.prediction.ModelServiceStatus.ModelInfo;

/** Reads the loaded versions from the ML service's health endpoint over real HTTP. */
class ModelServiceStatusTest {

	HttpServer server;

	@AfterEach
	void stop() {
		if (server != null) {
			server.stop(0);
		}
	}

	int serve(int status, String body) throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext(ModelServiceStatus.HEALTH_PATH, exchange -> {
			byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
		});
		server.start();
		return server.getAddress().getPort();
	}

	static ModelServiceStatus statusFor(int port) {
		var settings = new AcquisitionProperties.MlService(URI.create("http://127.0.0.1:" + port),
				Duration.ofMillis(500), Duration.ofSeconds(2));
		return new ModelServiceStatus(PredictionClientConfig.mlServiceRestClient(settings));
	}

	@Test
	void readsTheLoadedVersions() throws IOException {
		int port = serve(200, """
				{"status": "UP", "modelVersion": "mask-hgb-test", "featureConfigVersion": "fg-2",
				 "valueReferenceVersion": "ref-test", "extra": 1}
				""");

		assertThat(statusFor(port).current())
			.contains(new ModelInfo("mask-hgb-test", "fg-2", "ref-test"));
	}

	@Test
	void aServiceWithoutValueReferenceIsStillAvailable() throws IOException {
		int port = serve(200, """
				{"status": "UP", "modelVersion": "mask-hgb-test", "featureConfigVersion": "fg-2"}
				""");

		assertThat(statusFor(port).current()).contains(new ModelInfo("mask-hgb-test", "fg-2", null));
	}

	@Test
	void anErrorOrUnreachableServiceIsUnavailable() throws IOException {
		int port = serve(500, "{}");
		assertThat(statusFor(port).current()).isEmpty();
		server.stop(0);
		server = null;

		assertThat(statusFor(port).current()).isEmpty();
	}

}
