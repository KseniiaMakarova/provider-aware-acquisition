package edu.auk.acquisition.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;

/** Browsing, creating and deleting catalog scenarios, and using custom scenarios in sessions. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
@AutoConfigureMockMvc
class ScenarioApiTest extends AdvanceTestSupport {

	/** Repayment History slow with a timeout and jitter, Billing History unavailable, Payment History always fails. */
	static final String VALID = """
			{"displayName": "Slow repayment", "description": "Copy of the neutral scenario", "providers": {
			  "REPAYMENT_HISTORY": {"cost": 2.5, "latencyMs": 600, "latencyJitterMs": 800, "timeoutMs": 1000,
			                        "failureRate": 0.1, "available": true},
			  "BILLING_HISTORY": {"cost": 1, "latencyMs": 200, "failureRate": 0, "available": false},
			  "PAYMENT_HISTORY": {"cost": 0, "latencyMs": 0, "failureRate": 1, "available": true}}}
			""";

	ResultActions create(String body) throws Exception {
		return mvc.perform(post("/api/v1/scenarios").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	String createdId() throws Exception {
		String body = create(VALID).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.id");
	}

	@Test
	void presetsShowTheirCatalogInformationAndDerivedValues() throws Exception {
		mvc.perform(get("/api/v1/scenarios/unreliable-v1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.displayName").value("Unreliable providers"))
			.andExpect(jsonPath("$.kind").value("PRESET"))
			.andExpect(jsonPath("$.isDefault").value(false))
			.andExpect(jsonPath("$.seed").value(42))
			.andExpect(jsonPath("$.archivedAt").doesNotExist())
			.andExpect(jsonPath("$.providers[0].id").value("REPAYMENT_HISTORY"))
			.andExpect(jsonPath("$.providers[0].timeoutProbability").value(400.0 / 801))
			.andExpect(jsonPath("$.providers[0].successProbability").value(0.9 * (1 - 400.0 / 801)));
		mvc.perform(get("/api/v1/scenarios"))
			.andExpect(jsonPath("$.scenarios[0].id").value("default-v1"))
			.andExpect(jsonPath("$.scenarios[0].isDefault").value(true))
			.andExpect(jsonPath("$.scenarios[0].displayName").value("Neutral providers"));
	}

	@Test
	void aCreatedScenarioIsListedAndReadable() throws Exception {
		String body = create(VALID).andExpect(status().isCreated())
			.andExpect(jsonPath("$.id").value(startsWith("custom-")))
			.andExpect(jsonPath("$.kind").value("CUSTOM"))
			.andExpect(jsonPath("$.displayName").value("Slow repayment"))
			.andExpect(jsonPath("$.seed").value(42))
			.andExpect(jsonPath("$.providers[0].cost").value(2.5))
			.andExpect(jsonPath("$.providers[0].latencyJitterMs").value(800))
			.andExpect(jsonPath("$.providers[1].available").value(false))
			.andExpect(jsonPath("$.providers[1].latencyJitterMs").value(0))
			.andExpect(jsonPath("$.providers[2].successProbability").value(0.0))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String id = JsonPath.read(body, "$.id");

		mvc.perform(get("/api/v1/scenarios")).andExpect(jsonPath("$.scenarios[*].id").value(hasItem(id)));
		mvc.perform(get("/api/v1/scenarios/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
		mvc.perform(get("/api/v1/providers").param("scenarioId", id))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.providers[0].timeoutMs").value(1000));
	}

	@Test
	void invalidScenariosAreRejectedWithEveryProblemAndNothingIsStored() throws Exception {
		Integer before = jdbc.queryForObject("SELECT count(*) FROM provider_scenario", Integer.class);
		create("""
				{"displayName": "", "providers": {
				  "REPAYMENT_HISTORY": {"cost": -1, "latencyMs": 200, "failureRate": 2, "available": true},
				  "BILLING_HISTORY": {"cost": 1, "latencyMs": -3, "timeoutMs": 0, "failureRate": 0}}}
				""")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_SCENARIO"))
			.andExpect(jsonPath("$.details").value(hasItem("displayName: is required")))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("providers: must define exactly"))))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("REPAYMENT_HISTORY: cost"))))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("REPAYMENT_HISTORY: failureRate"))))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("BILLING_HISTORY: latencyMs"))))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("BILLING_HISTORY: timeoutMs"))))
			.andExpect(jsonPath("$.details").value(hasItem(startsWith("BILLING_HISTORY: available"))));
		create("{\"displayName\": \"x\", \"providers\": {}, \"id\": \"default-v1\"}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
		create("{\"displayName\": \"x\", \"providers\": {\"REPAYMENT_HISTORY\": {\"cost\": \"cheap\"}}}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_scenario", Integer.class)).isEqualTo(before);
	}

	@Test
	void presetsCannotBeDeletedAndUnknownScenariosAreNotFound() throws Exception {
		for (String preset : List.of("default-v1", "costly-repayment-v1", "repayment-unavailable-v1", "unreliable-v1")) {
			mvc.perform(delete("/api/v1/scenarios/" + preset))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error").value("SCENARIO_PROTECTED"));
		}
		mvc.perform(delete("/api/v1/scenarios/custom-00000000"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error").value("SCENARIO_NOT_FOUND"));
		mvc.perform(get("/api/v1/scenarios/custom-00000000")).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/scenarios")).andExpect(jsonPath("$.scenarios[*].id").value(hasItem("unreliable-v1")));
	}

	@Test
	void aDeletedScenarioKeepsItsSessionsButCannotStartNewOnes() throws Exception {
		String scenario = createdId();
		String session = createSession("101", "FULL_ACQUISITION", scenario);

		mvc.perform(delete("/api/v1/scenarios/" + scenario)).andExpect(status().isNoContent());
		mvc.perform(delete("/api/v1/scenarios/" + scenario)).andExpect(status().isNoContent());

		mvc.perform(get("/api/v1/scenarios")).andExpect(jsonPath("$.scenarios[*].id").value(not(hasItem(scenario))));
		mvc.perform(get("/api/v1/scenarios/" + scenario))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.archivedAt").exists());

		// The session keeps running with its snapshot: Billing unavailable, Payment always fails.
		List<String> providers = List.of(
				JsonPath.read(advanceBody(session), "$.step.providerId"),
				JsonPath.read(advanceBody(session), "$.step.providerId"));
		assertThat(providers).containsExactly("REPAYMENT_HISTORY", "PAYMENT_HISTORY");
		String history = getSession(session);
		assertThat((String) JsonPath.read(history, "$.scenarioVersion")).isEqualTo(scenario);
		assertThat((Boolean) JsonPath.read(history, "$.providers[1].available")).isFalse();

		mvc.perform(post("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON)
			.content("{\"recordId\": \"101\", \"policyId\": \"FULL_ACQUISITION\", \"scenarioId\": \"" + scenario + "\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("UNSUPPORTED_SCENARIO"));
	}

}
