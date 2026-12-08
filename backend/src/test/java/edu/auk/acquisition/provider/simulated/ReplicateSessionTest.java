package edu.auk.acquisition.provider.simulated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import edu.auk.acquisition.SharedFeatureConfig;
import edu.auk.acquisition.TestDataset;
import edu.auk.acquisition.TestScenarios;
import edu.auk.acquisition.TestcontainersConfiguration;
import edu.auk.acquisition.feature.ObservedFeatures;
import edu.auk.acquisition.prediction.Prediction;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.session.AcquisitionOrchestrator;
import edu.auk.acquisition.session.AcquisitionStep;
import edu.auk.acquisition.session.AdvanceResult;
import edu.auk.acquisition.session.SessionRepository;
import edu.auk.acquisition.session.SessionService;

/**
 * A session's replicate is stored and decides its simulated provider outcomes; replicate 0 is
 * what every session had before replicates existed. Each provider takes 100-1100 ms and fails
 * half of the time, so the expected outcome of every call can be computed from the seed.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { TestDataset.FEATURES_DIR_PROPERTY,
		TestScenarios.CATALOG_WITH_TEST_SCENARIOS, "acquisition.default-scenario=test-jitter" })
class ReplicateSessionTest {

	static final long SCENARIO_SEED = 42;

	@Autowired
	SessionService sessions;

	@Autowired
	AcquisitionOrchestrator orchestrator;

	@Autowired
	SessionRepository repository;

	@MockitoBean
	PredictionClient predictionClient;

	@BeforeEach
	void fakeModel() {
		doAnswer(call -> {
			ObservedFeatures observed = call.getArgument(0);
			return new Prediction(0.05 + 0.1 * observed.acquiredProviders().size(), "mask-hgb-test",
					SharedFeatureConfig.CONFIG.version());
		}).when(predictionClient).predict(any());
	}

	@Test
	void everyCallFollowsTheSeedOfTheSessionsReplicate() {
		for (String record : List.of("101", "102")) {
			for (int replicate = 0; replicate <= 3; replicate++) {
				UUID id = sessions.create(record, "FULL_ACQUISITION", null, replicate).session().id();
				assertThat(repository.find(id).orElseThrow().session().replicate()).isEqualTo(replicate);

				long seed = SimulatedProvider.outcomeSeed(SCENARIO_SEED, replicate);
				for (int call = 0; call < 3; call++) {
					AcquisitionStep step = orchestrator.advance(id).step();
					String provider = step.providerId();
					assertThat(step.simulatedLatencyMs())
						.isEqualTo(100 + SimulatedProvider.jitter(seed, record, provider, 1000));
					assertThat(step.status())
						.isEqualTo(SimulatedProvider.fails(seed, record, provider, 0.5) ? "FAILED" : "SUCCESS");
				}
				AdvanceResult stop = orchestrator.advance(id);
				assertThat(stop.outcome()).isEqualTo(AdvanceResult.Outcome.STOPPED);
				assertThat(stop.history().session().replicate()).isEqualTo(replicate);
			}
		}
	}

	@Test
	void sessionsWithoutAReplicateUseReplicateZero() {
		UUID implicit = sessions.create("101", "FULL_ACQUISITION", null).session().id();
		UUID explicit = sessions.create("101", "FULL_ACQUISITION", null, 0).session().id();
		for (int call = 0; call < 3; call++) {
			AcquisitionStep a = orchestrator.advance(implicit).step();
			AcquisitionStep b = orchestrator.advance(explicit).step();
			assertThat(a.status()).isEqualTo(b.status());
			assertThat(a.simulatedLatencyMs()).isEqualTo(b.simulatedLatencyMs());
		}
		assertThat(repository.find(implicit).orElseThrow().session().replicate()).isZero();
	}

	@Test
	void realProviderTimeIsStoredApartFromTheSimulatedLatency() {
		UUID id = sessions.create("102", "FULL_ACQUISITION", null).session().id();
		orchestrator.advance(id);

		AcquisitionStep stored = repository.find(id).orElseThrow().steps().getFirst();
		assertThat(stored.providerExecutionMicros()).isNotNull().isNotNegative();
		// The simulated latency is never waited for, so the real time is far below it.
		assertThat(stored.providerExecutionMicros()).isLessThan(stored.simulatedLatencyMs() * 1_000);
	}

}
