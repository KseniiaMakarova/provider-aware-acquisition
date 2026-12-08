package edu.auk.acquisition.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;

/**
 * Policy presets, budgets and the simple comparison strategies through the public API. The fake
 * model predicts 0.05 + 0.1 per acquired provider.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
@AutoConfigureMockMvc
class BaselinePolicyApiTest extends AdvanceTestSupport {

	ResultActions start(String body) throws Exception {
		return mvc.perform(post("/api/v1/sessions").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	String started(String body) throws Exception {
		return JsonPath.read(start(body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(),
				"$.sessionId");
	}

	/** Advances until the session stops; returns the providers attempted and the final state. */
	List<String> runToEnd(String id) throws Exception {
		for (int i = 0; i < 5; i++) {
			if ("STOPPED".equals(JsonPath.read(advanceBody(id), "$.outcome"))) {
				return JsonPath.read(getSession(id), "$.steps[*].providerId");
			}
		}
		throw new AssertionError("session did not stop");
	}

	String stopReason(String id) throws Exception {
		return JsonPath.read(getSession(id), "$.stopReason");
	}

	@Test
	void policiesEndpointListsEveryPresetWithItsConfiguration() throws Exception {
		mvc.perform(get("/api/v1/policies"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.policies[*].id").value(contains("ADAPTIVE", "FIXED_ORDER", "FULL_ACQUISITION",
					"STATIC_IMPORTANCE", "REPAYMENT_FIRST", "COST_FIRST", "LATENCY_FIRST", "RANDOM", "SIMPLE_THRESHOLD",
					"INITIAL_ONLY")))
			.andExpect(jsonPath("$.policies[0].usesValueEstimates").value(true))
			.andExpect(jsonPath("$.policies[0].parameters.sampleSize").value(100))
			.andExpect(jsonPath("$.policies[0].budget").doesNotExist())
			.andExpect(jsonPath("$.policies[4].family").value("STATIC_IMPORTANCE"))
			.andExpect(jsonPath("$.policies[4].budget.maxAttempts").value(1))
			.andExpect(jsonPath("$.policies[4].key").value(
					"STATIC_IMPORTANCE@static-importance-v1[order=(REPAYMENT_HISTORY|PAYMENT_HISTORY|BILLING_HISTORY),"
							+ "maxAttempts=1]"))
			.andExpect(jsonPath("$.families").value(hasItem("SIMPLE_THRESHOLD")));
	}

	@Test
	void repaymentFirstCallsOneProviderAndStopsOnItsBudget() throws Exception {
		String id = createSession("101", "REPAYMENT_FIRST");
		assertThat((String) JsonPath.read(advanceBody(id), "$.step.providerId")).isEqualTo("REPAYMENT_HISTORY");

		String stop = advanceBody(id);
		assertThat((String) JsonPath.read(stop, "$.session.stopReason")).isEqualTo("BUDGET_EXHAUSTED");
		assertThat((Integer) JsonPath.read(stop, "$.decision.budget.maxAttempts")).isEqualTo(1);
		assertThat((List<String>) JsonPath.read(stop, "$.decision.candidates[*].status"))
			.containsExactly("ACQUIRED", "OVER_BUDGET", "OVER_BUDGET");
		String session = getSession(id);
		assertThat((String) JsonPath.read(session, "$.policyId")).isEqualTo("REPAYMENT_FIRST");
		assertThat((String) JsonPath.read(session, "$.policy.family")).isEqualTo("STATIC_IMPORTANCE");
		assertThat((Integer) JsonPath.read(session, "$.policy.budget.maxAttempts")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT policy_config->>'family' FROM acquisition_session WHERE id = CAST(? AS uuid)",
				String.class, id)).isEqualTo("STATIC_IMPORTANCE");
	}

	@Test
	void aBudgetMakesFixedOrderDifferentFromFullAcquisition() throws Exception {
		String fixed = started("""
				{"recordId": "101", "policyId": "FIXED_ORDER", "budget": {"maxAttempts": 2}}""");
		String full = createSession("101", "FULL_ACQUISITION");
		assertThat(runToEnd(fixed)).containsExactly("REPAYMENT_HISTORY", "BILLING_HISTORY");
		assertThat(stopReason(fixed)).isEqualTo("BUDGET_EXHAUSTED");
		assertThat(runToEnd(full)).containsExactly("REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY");
		assertThat(stopReason(full)).isEqualTo("ALL_PROVIDERS_ACQUIRED");
	}

	@Test
	void costAndTimeBudgetsStopBeforeTheLimitWouldBeExceeded() throws Exception {
		String cost = started("""
				{"recordId": "101", "policyId": "FULL_ACQUISITION", "budget": {"maxCost": 2}}""");
		assertThat(runToEnd(cost)).hasSize(2);
		assertThat(stopReason(cost)).isEqualTo("BUDGET_EXHAUSTED");
		assertThat(((Number) JsonPath.read(getSession(cost), "$.totalCost")).doubleValue()).isEqualTo(2.0);

		String time = started("""
				{"recordId": "101", "policyId": "COST_FIRST", "budget": {"maxSimulatedMs": 500}}""");
		assertThat(runToEnd(time)).hasSize(2);
		assertThat(((Number) JsonPath.read(getSession(time), "$.accumulatedSimulatedMs")).longValue()).isEqualTo(400);
	}

	@Test
	void theAdaptivePolicyIsOnlyOfferedProvidersWithinTheBudget() throws Exception {
		fakeEstimates(acquired -> Map.of("REPAYMENT_HISTORY", 0.09, "BILLING_HISTORY", 0.03, "PAYMENT_HISTORY", 0.04));
		String id = started("""
				{"recordId": "101", "policyId": "ADAPTIVE", "scenarioId": "costly-repayment-v1",
				 "budget": {"maxCost": 5}}""");
		String body = advanceBody(id);
		assertThat((String) JsonPath.read(body, "$.step.providerId")).isEqualTo("PAYMENT_HISTORY");
		assertThat((String) JsonPath.read(body, "$.decision.candidates[0].status")).isEqualTo("OVER_BUDGET");
		ArgumentCaptor<List<String>> candidates = ArgumentCaptor.captor();
		verify(predictionClient).estimateValue(any(), candidates.capture(), anyInt());
		assertThat(candidates.getValue()).containsExactly("BILLING_HISTORY", "PAYMENT_HISTORY");
	}

	@Test
	void adaptiveParametersCanBeChangedForOneSession() throws Exception {
		fakeEstimates(acquired -> Map.of("REPAYMENT_HISTORY", 0.09, "BILLING_HISTORY", 0.03, "PAYMENT_HISTORY", 0.04));
		// With 0.1 bits per cost unit no provider is worth its price.
		String id = started("""
				{"recordId": "101", "policyId": "ADAPTIVE", "policyParameters": {"costWeightBitsPerUnit": 0.1}}""");
		String stop = advanceBody(id);
		assertThat((String) JsonPath.read(stop, "$.session.stopReason")).isEqualTo("INSUFFICIENT_EXPECTED_BENEFIT");
		assertThat((Double) JsonPath.read(stop, "$.decision.parameters.costWeightBitsPerUnit")).isEqualTo(0.1);
		assertThat((String) JsonPath.read(getSession(id), "$.policy.key")).contains("costWeightBitsPerUnit=0.1");
	}

	@Test
	void simpleThresholdStopsWhenThePredictionIsCertainEnough() throws Exception {
		// Initial prediction 0.05: entropy 0.29 bits, below the default threshold 0.7.
		String confident = createSession("101", "SIMPLE_THRESHOLD");
		assertThat(runToEnd(confident)).isEmpty();
		assertThat(stopReason(confident)).isEqualTo("CONFIDENT_ENOUGH");
		// With threshold 0.2 every prediction (0.05 to 0.35) is uncertain: all providers in the importance order.
		String uncertain = started("""
				{"recordId": "101", "policyId": "SIMPLE_THRESHOLD", "policyParameters": {"entropyThresholdBits": 0.2}}""");
		assertThat(runToEnd(uncertain)).containsExactly("REPAYMENT_HISTORY", "PAYMENT_HISTORY", "BILLING_HISTORY");
	}

	@Test
	void initialOnlyAndRandomBehaveAsDescribed() throws Exception {
		String initial = createSession("101", "INITIAL_ONLY");
		assertThat(runToEnd(initial)).isEmpty();
		assertThat(stopReason(initial)).isEqualTo("INITIAL_INFORMATION_ONLY");

		List<String> first = runToEnd(createSession("102", "RANDOM"));
		assertThat(first).hasSize(3);
		assertThat(runToEnd(createSession("102", "RANDOM"))).isEqualTo(first);
		assertThat(runToEnd(createSession("102", "RANDOM", "repayment-unavailable-v1")))
			.isEqualTo(first.stream().filter(p -> !p.equals("REPAYMENT_HISTORY")).toList());
	}

	@Test
	void invalidPoliciesAndBudgetsAreRejected() throws Exception {
		Integer before = jdbc.queryForObject("SELECT count(*) FROM acquisition_session", Integer.class);
		start("""
				{"recordId": "101", "policyId": "ADAPTIVE", "policyParameters": {"sampleSize": 0, "oracle": 1},
				 "budget": {"maxAttempts": -1}}""")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_POLICY"))
			.andExpect(jsonPath("$.details").value(hasItem("parameters.oracle: not a parameter of ADAPTIVE")))
			.andExpect(jsonPath("$.details").value(hasItem("budget.maxAttempts: must be between 0 and 1000")));
		start("{\"recordId\": \"101\", \"policyId\": \"ORACLE\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("UNSUPPORTED_POLICY"));
		start("{\"recordId\": \"101\", \"policyId\": \"FIXED_ORDER\", \"budget\": {\"maxLabels\": 1}}")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM acquisition_session", Integer.class)).isEqualTo(before);
	}

	@Test
	void sessionsStoredBeforeConfigurationsRunWithTheirPreset() throws Exception {
		String id = createSession("101", "FIXED_ORDER");
		jdbc.update("UPDATE acquisition_session SET policy_config = NULL WHERE id = CAST(? AS uuid)", id);
		assertThat(runToEnd(id)).containsExactly("REPAYMENT_HISTORY", "BILLING_HISTORY", "PAYMENT_HISTORY");
		assertThat((String) JsonPath.read(getSession(id), "$.policy.version")).isEqualTo("fixed-order-v1");
	}

}
