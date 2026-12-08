package edu.auk.acquisition.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;

import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.experiment.ExperimentRepository;
import edu.auk.acquisition.experiment.ExperimentRun;
import edu.auk.acquisition.experiment.ExperimentService;
import edu.auk.acquisition.experiment.UnitResult;
import edu.auk.acquisition.prediction.PredictionUnavailableException;

/**
 * Run control with one-unit batches: only one active run, cancellation between batches, and an
 * ML outage that stops a run which can then be resumed without repeating stored units.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { TestDataset.FEATURES_DIR_PROPERTY, "acquisition.experiments.batch-size=1",
		"acquisition.experiments.threads=1" })
@AutoConfigureMockMvc
class ExperimentControlTest extends AdvanceTestSupport {

	static final String RUN = """
			{"name": "control", "records": {"mode": "ALL"}, "scenarioIds": ["default-v1"],
			 "policies": [{"policyId": "FULL_ACQUISITION"}, {"policyId": "FIXED_ORDER", "budget": {"maxAttempts": 1}}]}
			""";

	@Autowired
	ExperimentService experiments;

	@Autowired
	ExperimentRepository repository;

	UUID started() throws Exception {
		String body = mvc.perform(post("/api/v1/experiments").contentType(MediaType.APPLICATION_JSON).content(RUN))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return UUID.fromString(JsonPath.read(body, "$.id"));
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

	@Test
	void onlyOneRunAtATimeAndCancelKeepsFinishedUnits() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		doAnswer(call -> {
			release.await(20, TimeUnit.SECONDS);
			return prediction(call.getArgument(0));
		}).when(predictionClient).predict(any());
		UUID id = started();

		mvc.perform(post("/api/v1/experiments").contentType(MediaType.APPLICATION_JSON).content(RUN))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.error").value("EXPERIMENT_IN_PROGRESS"));
		mvc.perform(post("/api/v1/experiments/" + id + "/cancel")).andExpect(status().isOk())
			.andExpect(jsonPath("$.cancelRequested").value(true));
		release.countDown();

		ExperimentRun cancelled = waitFor(id);
		assertThat(cancelled.status()).isEqualTo(ExperimentRun.Status.CANCELLED);
		assertThat(cancelled.doneUnits()).isBetween(1, cancelled.totalUnits() - 1);

		mvc.perform(post("/api/v1/experiments/" + id + "/resume")).andExpect(status().isOk());
		ExperimentRun resumed = waitFor(id);
		assertThat(resumed.status()).isEqualTo(ExperimentRun.Status.COMPLETED);
		List<UnitResult> results = repository.results(id, ExperimentRepository.ResultFilter.ALL, 0, 100);
		assertThat(results).hasSize(resumed.totalUnits()).hasSize(4);
		assertThat(new HashSet<>(results.stream().map(UnitResult::key).toList())).hasSize(4);
		assertThat(resumed.doneUnits()).isEqualTo(4);
	}

	@Test
	void anMlOutageStopsTheRunAndItCanBeResumedLater() throws Exception {
		AtomicBoolean down = new AtomicBoolean(true);
		doAnswer(call -> {
			if (down.get()) {
				throw new PredictionUnavailableException("connection refused", null);
			}
			return prediction(call.getArgument(0));
		}).when(predictionClient).predict(any());
		UUID id = started();

		ExperimentRun failed = waitFor(id);
		assertThat(failed.status()).isEqualTo(ExperimentRun.Status.FAILED);
		assertThat(failed.error()).contains("ML service is unavailable").contains("resume");
		assertThat(failed.doneUnits()).isZero();

		down.set(false);
		mvc.perform(post("/api/v1/experiments/" + id + "/resume")).andExpect(status().isOk());
		ExperimentRun resumed = waitFor(id);
		assertThat(resumed.status()).isEqualTo(ExperimentRun.Status.COMPLETED);
		assertThat(resumed.doneUnits()).isEqualTo(4);
		assertThat(resumed.failedUnits()).isZero();
	}

}
