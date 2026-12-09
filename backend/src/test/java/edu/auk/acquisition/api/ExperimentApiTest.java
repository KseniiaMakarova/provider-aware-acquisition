package edu.auk.acquisition.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.experiment.ExperimentRepository;
import edu.auk.acquisition.experiment.ExperimentRun;
import edu.auk.acquisition.experiment.ExperimentService;
import edu.auk.acquisition.experiment.UnitResult;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.session.AcquisitionOrchestrator;
import edu.auk.acquisition.session.AdvanceResult;
import edu.auk.acquisition.session.SessionHistory;
import edu.auk.acquisition.session.SessionService;

/**
 * Batch experiments through the public API, with the fake model of {@link AdvanceTestSupport}:
 * a run gives exactly the results of the same units run as interactive sessions, stores its
 * provenance, and its results, summary and exports contain no feature values or labels.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = TestDataset.FEATURES_DIR_PROPERTY)
@AutoConfigureMockMvc
class ExperimentApiTest extends AdvanceTestSupport {

	static final String RUN = """
			{"name": "small run", "records": {"mode": "ALL"}, "replicates": 2,
			 "scenarioIds": ["default-v1", "unreliable-v1"],
			 "policies": [{"policyId": "ADAPTIVE"}, {"policyId": "FULL_ACQUISITION"}, {"policyId": "REPAYMENT_FIRST"},
			              {"policyId": "RANDOM"}, {"policyId": "COST_FIRST", "budget": {"maxAttempts": 2}}]}
			""";

	@Autowired
	ExperimentService experiments;

	@Autowired
	ExperimentRepository repository;

	@Autowired
	SessionService sessions;

	@Autowired
	AcquisitionOrchestrator orchestrator;

	static Map<String, Double> gains(Set<String> acquired) {
		return acquired.isEmpty() ? Map.of("REPAYMENT_HISTORY", 0.09, "BILLING_HISTORY", 0.007, "PAYMENT_HISTORY", 0.03)
				: Map.of("REPAYMENT_HISTORY", 0.09, "BILLING_HISTORY", 0.004, "PAYMENT_HISTORY", 0.02);
	}

	ResultActions start(String body) throws Exception {
		return mvc.perform(post("/api/v1/experiments").contentType(MediaType.APPLICATION_JSON).content(body));
	}

	UUID started(String body) throws Exception {
		String response = start(body).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
		return UUID.fromString(JsonPath.read(response, "$.id"));
	}

	ExperimentRun waitFor(UUID id) throws InterruptedException {
		for (int i = 0; i < 300; i++) {
			ExperimentRun run = experiments.get(id);
			if (!run.status().active()) {
				return run;
			}
			Thread.sleep(100);
		}
		throw new AssertionError("Experiment did not finish");
	}

	/** The same unit as an ordinary interactive session, without the run's cache. */
	SessionHistory interactive(ExperimentRun run, UnitResult r) {
		PolicyConfiguration policy = run.policies().get(r.policyIndex());
		UUID id = sessions.create(r.recordId(), policy, run.scenarios().get(r.scenarioIndex()), r.replicate())
			.session()
			.id();
		for (int i = 0; i < 5; i++) {
			if (orchestrator.advance(id).outcome() == AdvanceResult.Outcome.STOPPED) {
				break;
			}
		}
		return sessions.get(id);
	}

	/** Exports are streamed, so MockMvc completes them with an async dispatch. */
	String export(UUID id, String format) throws Exception {
		MvcResult started = mvc.perform(get("/api/v1/experiments/" + id + "/export").param("format", format))
			.andExpect(request().asyncStarted())
			.andReturn();
		return mvc.perform(asyncDispatch(started))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString(StandardCharsets.UTF_8);
	}

	@Test
	void aRunGivesExactlyTheResultsOfInteractiveSessions() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		UUID id = started(RUN);
		ExperimentRun run = waitFor(id);

		// default-v1 is deterministic: one replicate except for RANDOM; unreliable-v1 is stochastic: two.
		assertThat(run.status()).isEqualTo(ExperimentRun.Status.COMPLETED);
		assertThat(run.totalUnits()).isEqualTo(2 * ((4 + 2) + 5 * 2));
		assertThat(run.doneUnits()).isEqualTo(run.totalUnits());
		assertThat(run.failedUnits()).isZero();
		assertThat(run.recordIds()).containsExactly("101", "102");
		assertThat(run.modelVersion()).isEqualTo("mask-hgb-test");
		assertThat(run.referenceVersion()).isEqualTo("ref-test");
		assertThat(run.configHash()).hasSize(64);
		assertThat(run.scenarios()).extracting(s -> s.version()).containsExactly("default-v1", "unreliable-v1");

		List<UnitResult> results = repository.results(id, ExperimentRepository.ResultFilter.ALL, 0, 1000);
		assertThat(results).hasSize(run.totalUnits()).allSatisfy(r -> assertThat(r.status()).isEqualTo(UnitResult.Status.OK));
		for (UnitResult r : results) {
			SessionHistory h = interactive(run, r);
			assertThat(r.steps()).extracting(UnitResult.StepTrace::providerId)
				.as("providers of %s", r.key())
				.containsExactlyElementsOf(h.steps().stream().map(s -> s.providerId()).toList());
			assertThat(r.finalProbability()).isEqualTo(h.latestPrediction().probability());
			assertThat(r.totalCost()).isEqualByComparingTo(h.session().totalCost());
			assertThat(r.simulatedMs()).isEqualTo(h.session().accumulatedSimulatedMs());
			assertThat(r.stopReason()).isEqualTo(h.session().stopReason());
			assertThat(r.attempts()).isEqualTo(h.steps().size());
		}
		// The estimates of the first decision: every feasible provider for ADAPTIVE, none for the others.
		assertThat(results).filteredOn(r -> r.policyIndex() == 0).allSatisfy(r -> assertThat(r.firstDecisionEig())
			.isEqualTo(Map.of("REPAYMENT_HISTORY", 0.09, "BILLING_HISTORY", 0.007, "PAYMENT_HISTORY", 0.03)));
		assertThat(results).filteredOn(r -> r.policyIndex() != 0).allSatisfy(r -> assertThat(r.firstDecisionEig()).isNull());
		// The budget and the policies are visible in the results.
		assertThat(results).filteredOn(r -> r.policyIndex() == 2)
			.allSatisfy(r -> assertThat(r.attempts()).isLessThanOrEqualTo(1));
		assertThat(results).filteredOn(r -> r.policyIndex() == 4)
			.allSatisfy(r -> assertThat(r.attempts()).isLessThanOrEqualTo(2));
		assertThat(results).filteredOn(r -> r.scenarioIndex() == 1)
			.anySatisfy(r -> assertThat(r.timeouts() + r.failures()).isPositive());
	}

	@Test
	void summaryResultsAndExportsHaveNoFeatureValuesOrLabels() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		UUID id = started(RUN);
		ExperimentRun run = waitFor(id);

		String summary = mvc.perform(get("/api/v1/experiments/" + id + "/summary"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.groups.length()").value(10))
			.andExpect(jsonPath("$.groups[1].policyKey").value(run.policies().get(0).key()))
			.andExpect(jsonPath("$.groups[1].scenarioId").value("unreliable-v1"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		Map<String, Object> full = JsonPath.read(summary, "$.groups[2].summary");
		assertThat(((Number) ((Map<?, ?>) full.get("cost")).get("mean")).doubleValue()).isEqualTo(3.0);
		assertThat(((Map<?, ?>) full.get("stopReasons")).get("ALL_PROVIDERS_ACQUIRED")).isEqualTo(1.0);

		String page = mvc.perform(get("/api/v1/experiments/" + id + "/results").param("policyIndex", "2")
			.param("scenarioIndex", "0")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat((Integer) JsonPath.read(page, "$.total")).isEqualTo(2);

		String csv = export(id, "csv");
		List<String> lines = csv.lines().toList();
		assertThat(lines).hasSize(run.totalUnits() + 1);
		assertThat(lines.getFirst()).startsWith("experiment_id,policy_index,policy_key");
		String json = export(id, "json");
		assertThat((List<Object>) JsonPath.read(json, "$.results")).hasSize(run.totalUnits());
		assertThat((List<String>) JsonPath.read(json, "$.experiment.recordIds")).containsExactly("101", "102");

		for (String body : List.of(summary, page, csv, json)) {
			for (String feature : config.modelFeatures()) {
				assertThat(body).doesNotContain(feature);
			}
			assertThat(body).doesNotContain(config.targetColumn());
			config.excludedColumns().forEach(c -> assertThat(body).doesNotContain("\"" + c + "\""));
		}
	}

	@Test
	void theFirstDecisionsEstimatesAreKeptAlsoWhenAUnitStopsAtOnce() throws Exception {
		fakeEstimates(acquired -> Map.of("REPAYMENT_HISTORY", 0.004, "BILLING_HISTORY", 0.001, "PAYMENT_HISTORY", 0.003));
		UUID id = started("""
				{"name": "stops at once", "records": {"mode": "ALL"},
				 "scenarioIds": ["default-v1", "repayment-unavailable-v1"], "policies": [{"policyId": "ADAPTIVE"}]}
				""");
		waitFor(id);
		List<UnitResult> results = repository.results(id, ExperimentRepository.ResultFilter.ALL, 0, 1000);
		assertThat(results).hasSize(4).allSatisfy(r -> assertThat(r.attempts()).isZero());
		assertThat(results).filteredOn(r -> r.scenarioIndex() == 0).allSatisfy(r -> assertThat(r.firstDecisionEig())
			.isEqualTo(Map.of("REPAYMENT_HISTORY", 0.004, "BILLING_HISTORY", 0.001, "PAYMENT_HISTORY", 0.003)));
		// An unavailable provider is not estimated, so it is not part of the ranking.
		assertThat(results).filteredOn(r -> r.scenarioIndex() == 1).allSatisfy(r -> assertThat(r.firstDecisionEig())
			.isEqualTo(Map.of("BILLING_HISTORY", 0.001, "PAYMENT_HISTORY", 0.003)));
		assertThat(export(id, "csv").lines().skip(1).toList())
			.allSatisfy(line -> assertThat(line).contains("BILLING_HISTORY:0.001|PAYMENT_HISTORY:0.003"));
	}

	@Test
	void moreReplicatesKeepTheEarlierOnesAndRandomBudgetsShareOneOrder() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		String body = """
				{"name": "replicates", "records": {"mode": "ALL"}, "replicates": REPLICATES,
				 "scenarioIds": ["unreliable-v1"],
				 "policies": [{"policyId": "ADAPTIVE"}, {"policyId": "RANDOM", "budget": {"maxAttempts": 1}},
				              {"policyId": "RANDOM", "budget": {"maxAttempts": 2}}]}
				""";
		UUID two = started(body.replace("REPLICATES", "2"));
		waitFor(two);
		UUID four = started(body.replace("REPLICATES", "4"));
		waitFor(four);
		Map<UnitResult.UnitKey, UnitResult> fewer = new HashMap<>();
		repository.results(two, ExperimentRepository.ResultFilter.ALL, 0, 1000).forEach(r -> fewer.put(r.key(), r));
		Map<UnitResult.UnitKey, UnitResult> more = new HashMap<>();
		repository.results(four, ExperimentRepository.ResultFilter.ALL, 0, 1000).forEach(r -> more.put(r.key(), r));

		// Replicates 1 and 2 have the same simulated outcomes whether the run has 2 or 4 replicates.
		assertThat(more).hasSize(2 * fewer.size());
		fewer.forEach((key, r) -> {
			UnitResult same = more.get(key);
			assertThat(same.steps()).as("steps of %s", key).isEqualTo(r.steps());
			assertThat(same.finalProbability()).isEqualTo(r.finalProbability());
			assertThat(same.simulatedMs()).isEqualTo(r.simulatedMs());
		});
		// RANDOM with one call makes the first call of RANDOM with two calls: one order per record and replicate.
		more.values().stream().filter(r -> r.policyIndex() == 1).forEach(r -> {
			UnitResult twoCalls = more.get(new UnitResult.UnitKey(2, r.scenarioIndex(), r.recordId(), r.replicate()));
			assertThat(r.steps()).hasSize(1);
			assertThat(r.steps().getFirst().providerId()).isEqualTo(twoCalls.steps().getFirst().providerId());
		});
	}

	@Test
	void previewGivesTheExactSizeAndHashWithoutCreatingARun() throws Exception {
		int before = experiments.list(1000).size();
		String preview = mvc.perform(post("/api/v1/experiments/preview").contentType(MediaType.APPLICATION_JSON)
			.content(RUN)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(experiments.list(1000)).hasSize(before);

		ExperimentRun run = waitFor(started(RUN));
		assertThat(((Number) JsonPath.read(preview, "$.totalUnits")).intValue()).isEqualTo(run.totalUnits());
		assertThat((String) JsonPath.read(preview, "$.configHash")).isEqualTo(run.configHash());
		assertThat((String) JsonPath.read(preview, "$.codeVersion")).isEqualTo(run.codeVersion()).isNotBlank();
		assertThat((Integer) JsonPath.read(preview, "$.recordCount")).isEqualTo(run.recordIds().size());
		assertThat((List<String>) JsonPath.read(preview, "$.policies[*].key"))
			.containsExactlyElementsOf(run.policies().stream().map(PolicyConfiguration::key).toList());
		// default-v1: one replicate except RANDOM; unreliable-v1 is stochastic, so every policy gets two.
		int records = run.recordIds().size();
		assertThat((List<Integer>) JsonPath.read(preview, "$.scenarios[*].units"))
			.containsExactly(records * (4 + 2), records * 5 * 2);

		mvc.perform(post("/api/v1/experiments/preview").contentType(MediaType.APPLICATION_JSON)
			.content(RUN.replace("\"replicates\": 2", "\"replicates\": 0")))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_EXPERIMENT"))
			.andExpect(jsonPath("$.details").value(hasItem("replicates: must be between 1 and 100")));
	}

	@Test
	void invalidRunsAreRejectedWithEveryProblem() throws Exception {
		start("""
				{"name": "", "records": {"mode": "LIST", "recordIds": ["101", "999"]}, "replicates": 0,
				 "scenarioIds": ["default-v1", "storm-v9"],
				 "policies": [{"policyId": "ORACLE"}, {"policyId": "ADAPTIVE", "policyParameters": {"sampleSize": 0}},
				              {"policyId": "FIXED_ORDER"}, {"policyId": "FIXED_ORDER"}]}
				""")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_EXPERIMENT"))
			.andExpect(jsonPath("$.details").value(hasItem("name: must have 1 to 200 characters")))
			.andExpect(jsonPath("$.details").value(hasItem("records.recordIds: not in the served split: [999]")))
			.andExpect(jsonPath("$.details").value(hasItem("replicates: must be between 1 and 100")))
			.andExpect(jsonPath("$.details").value(hasItem("scenarioIds: storm-v9 is not a selectable scenario")))
			.andExpect(jsonPath("$.details").value(hasItem("policies[3]: the same configuration as policies[2]")))
			.andExpect(jsonPath("$.details")
				.value(hasItem("policies[1].parameters.sampleSize: must be a whole number between 1 and 1000")));
		start("{\"name\": \"x\", \"records\": {\"mode\": \"ALL\"}, \"labels\": true}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_REQUEST"));
		mvc.perform(get("/api/v1/experiments/" + UUID.randomUUID())).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error").value("EXPERIMENT_NOT_FOUND"));
	}

	@Test
	void interruptedRunsAreMarkedFailedAndCanBeResumedWithoutRepeatingUnits() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		UUID id = started(RUN);
		ExperimentRun done = waitFor(id);
		List<UnitResult> before = repository.results(id, ExperimentRepository.ResultFilter.ALL, 0, 1000);

		// Simulate a crash after half of the units: drop the other results and mark the run as running.
		jdbc.update("DELETE FROM experiment_result WHERE run_id = ? AND record_id = '102'", id);
		jdbc.update("UPDATE experiment_run SET status = 'RUNNING', done_units = done_units / 2 WHERE id = ?", id);
		experiments.failInterruptedRuns();
		assertThat(experiments.get(id).status()).isEqualTo(ExperimentRun.Status.FAILED);
		assertThat(experiments.get(id).error()).contains("restart");

		mvc.perform(post("/api/v1/experiments/" + id + "/resume")).andExpect(status().isOk());
		ExperimentRun resumed = waitFor(id);
		assertThat(resumed.status()).isEqualTo(ExperimentRun.Status.COMPLETED);
		assertThat(resumed.doneUnits()).isEqualTo(done.totalUnits());
		// The resumed units give the same results as before; only the measured real time differs.
		assertThat(repository.results(id, ExperimentRepository.ResultFilter.ALL, 0, 1000).stream()
			.map(r -> withExecution(r, null))
			.toList()).containsExactlyElementsOf(before.stream().map(r -> withExecution(r, null)).toList());
	}

	static UnitResult withExecution(UnitResult r, Long executionUs) {
		return new UnitResult(r.policyIndex(), r.scenarioIndex(), r.recordId(), r.replicate(), r.status(),
				r.initialProbability(), r.finalProbability(), r.totalCost(), r.simulatedMs(), r.attempts(),
				r.acquisitions(), r.failures(), r.timeouts(), r.stopReason(), r.steps(), r.firstDecisionEig(), executionUs,
				r.error());
	}

	@Test
	void finishedRunsCannotBeCancelledOrResumed() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		UUID id = started(RUN);
		waitFor(id);
		mvc.perform(post("/api/v1/experiments/" + id + "/cancel")).andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("EXPERIMENT_STATE"));
		mvc.perform(post("/api/v1/experiments/" + id + "/resume")).andExpect(status().isConflict());
		mvc.perform(get("/api/v1/experiments")).andExpect(status().isOk())
			.andExpect(jsonPath("$.experiments[*].id").value(hasItem(id.toString())));
	}

	@Test
	void evaluationsHoldAggregatesOnlyAndAreReadBack() throws Exception {
		fakeEstimates(ExperimentApiTest::gains);
		UUID id = started(RUN);
		ExperimentRun run = waitFor(id);
		mvc.perform(get("/api/v1/experiments/" + id + "/evaluation")).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.error").value("EVALUATION_NOT_FOUND"));

		String payload = """
				{"evaluatorVersion": "eval-v1", "experimentId": "%s", "configHash": "%s", "labelsSha256": "abc",
				 "records": 2, "groups": [{"policyIndex": 0, "scenarioIndex": 0, "metrics": {"rocAuc": {"value": 0.7}}}]}
				""".formatted(id, run.configHash());
		mvc.perform(put("/api/v1/experiments/" + id + "/evaluation").contentType(MediaType.APPLICATION_JSON)
			.content(payload)).andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/experiments/" + id + "/evaluation")).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("OK"))
			.andExpect(jsonPath("$.evaluation.groups[0].metrics.rocAuc.value").value(0.7))
			.andExpect(jsonPath("$.evaluation.labelsSha256").value("abc"));
		mvc.perform(get("/api/v1/experiments/" + id)).andExpect(jsonPath("$.evaluated").value(true))
			.andExpect(jsonPath("$.evaluationStatus").value("OK"))
			.andExpect(jsonPath("$.evaluationNote").doesNotExist());

		// Per-record values and evaluations of another run are refused; nothing is replaced.
		String perRecord = payload.replace("\"records\": 2", "\"records\": [{\"recordId\": \"101\", \"label\": 1}]");
		mvc.perform(put("/api/v1/experiments/" + id + "/evaluation").contentType(MediaType.APPLICATION_JSON)
			.content(perRecord))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.error").value("INVALID_EXPERIMENT"))
			.andExpect(jsonPath("$.details").value(hasItem("records.recordId: an evaluation holds aggregates only, no"
					+ " per-record values")));
		mvc.perform(put("/api/v1/experiments/" + id + "/evaluation").contentType(MediaType.APPLICATION_JSON)
			.content(payload.replace(run.configHash(), "0".repeat(64))))
			.andExpect(status().isBadRequest());
		mvc.perform(get("/api/v1/experiments/" + id + "/evaluation"))
			.andExpect(jsonPath("$.evaluation.labelsSha256").value("abc"));

		mvc.perform(put("/api/v1/experiments/" + id + "/evaluation").contentType(MediaType.APPLICATION_JSON)
			.content("{\"error\": \"labels missing\"}")).andExpect(status().isNoContent());
		mvc.perform(get("/api/v1/experiments/" + id + "/evaluation")).andExpect(jsonPath("$.status").value("ERROR"))
			.andExpect(jsonPath("$.error").value("labels missing"));
		// The run list shows the state and the evaluator's note without the payload.
		String list = mvc.perform(get("/api/v1/experiments")).andReturn().getResponse().getContentAsString();
		assertThat(JsonPath.<List<String>>read(list, "$.experiments[?(@.id == '" + id + "')].evaluationStatus"))
			.containsExactly("ERROR");
		assertThat(JsonPath.<List<String>>read(list, "$.experiments[?(@.id == '" + id + "')].evaluationNote"))
			.containsExactly("labels missing");
	}

}
