package edu.auk.acquisition.prediction;

import java.util.Optional;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The versions the ML service has loaded, read from its {@code GET /health}. Only versions are returned, never
 * data. Used to show the deployed model on the overview; predictions do not depend on it.
 */
public class ModelServiceStatus {

	static final String HEALTH_PATH = "/health";

	private final RestClient restClient;

	public ModelServiceStatus(RestClient restClient) {
		this.restClient = restClient;
	}

	/** The loaded versions, or empty if the service cannot be reached or does not answer properly. */
	public Optional<ModelInfo> current() {
		try {
			HealthResponse response = restClient.get().uri(HEALTH_PATH).retrieve().body(HealthResponse.class);
			if (response == null || !"UP".equals(response.status()) || response.modelVersion() == null) {
				return Optional.empty();
			}
			return Optional.of(new ModelInfo(response.modelVersion(), response.featureConfigVersion(),
					response.valueReferenceVersion()));
		}
		catch (RestClientException e) {
			return Optional.empty();
		}
	}

	/**
	 * @param valueReferenceVersion the reference used for expected-value estimates, or {@code null} if none is
	 *                              loaded
	 */
	public record ModelInfo(String modelVersion, String featureConfigVersion, String valueReferenceVersion) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	record HealthResponse(String status, String modelVersion, String featureConfigVersion,
			String valueReferenceVersion) {
	}

}
