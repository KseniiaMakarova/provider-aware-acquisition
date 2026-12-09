package edu.auk.acquisition.experiment;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import edu.auk.acquisition.config.AcquisitionProperties;
import edu.auk.acquisition.experiment.CachingPredictionClient.VersionChangedException;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.policy.DecisionDetails;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.prediction.PredictionClient;
import edu.auk.acquisition.prediction.PredictionUnavailableException;
import edu.auk.acquisition.provider.ProviderExecutor;
import edu.auk.acquisition.provider.ProviderRegistry;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.session.AcquisitionOrchestrator;
import edu.auk.acquisition.session.AcquisitionStep;
import edu.auk.acquisition.session.AdvanceResult;
import edu.auk.acquisition.session.InitialInformationLoader;
import edu.auk.acquisition.session.PredictionSnapshot;
import edu.auk.acquisition.session.SessionHistory;
import edu.auk.acquisition.session.SessionService;

/**
 * Runs experiment units in the background. A unit is a normal session of one record under one
 * policy configuration, scenario snapshot and replicate, created and advanced by the same
 * {@link SessionService} and {@link AcquisitionOrchestrator} code as interactive sessions; only the
 * session storage (in memory) and the prediction client (cached per run) differ. Units run in
 * parallel on a small pool; results are stored in batches, so a run can be cancelled between
 * batches and resumed later without repeating stored units.
 */
@Component
public class ExperimentRunner {

	private static final Logger log = LoggerFactory.getLogger(ExperimentRunner.class);

	private final ExperimentRepository repository;
	private final PredictionClient predictionClient;
	private final InitialInformationLoader initialLoader;
	private final ProviderRegistry providers;
	private final ProviderExecutor executor;
	private final ScenarioCatalog scenarios;
	private final PolicyCatalog policies;
	private final FeatureConfiguration config;
	private final Clock clock;
	private final AcquisitionProperties acquisitionProperties;
	private final ExperimentProperties properties;
	private final ExecutorService runs = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "experiment-runner");
		t.setDaemon(true);
		return t;
	});

	public ExperimentRunner(ExperimentRepository repository, PredictionClient predictionClient,
			InitialInformationLoader initialLoader, ProviderRegistry providers, ProviderExecutor executor,
			ScenarioCatalog scenarios, PolicyCatalog policies, FeatureConfiguration config, Clock clock,
			AcquisitionProperties acquisitionProperties, ExperimentProperties properties) {
		this.repository = repository;
		this.predictionClient = predictionClient;
		this.initialLoader = initialLoader;
		this.providers = providers;
		this.executor = executor;
		this.scenarios = scenarios;
		this.policies = policies;
		this.config = config;
		this.clock = clock;
		this.acquisitionProperties = acquisitionProperties;
		this.properties = properties;
	}

	/** Runs the queued run in the background; runs are executed one after another. */
	public Future<?> start(UUID runId) {
		return runs.submit(() -> execute(runId));
	}

	/** Thrown to stop a run that cannot continue (for example the ML service stays unavailable). */
	static class RunAbortedException extends RuntimeException {

		RunAbortedException(String message, Throwable cause) {
			super(message, cause);
		}

	}

	void execute(UUID runId) {
		ExperimentRun run = repository.find(runId).orElse(null);
		if (run == null || run.status() != ExperimentRun.Status.QUEUED) {
			return;
		}
		repository.markRunning(runId, clock.instant());
		CachingPredictionClient cache = new CachingPredictionClient(predictionClient);
		InMemorySessionRepository memory = new InMemorySessionRepository();
		Engine engine = new Engine(memory, new SessionService(initialLoader, cache, memory, providers, scenarios, policies,
				config, clock, false),
				new AcquisitionOrchestrator(memory, policies, providers, scenarios, executor, cache, config, clock,
						acquisitionProperties, false));
		List<UnitResult.UnitKey> todo = pending(run, repository.storedUnits(runId));
		log.info("Experiment {} running: {} of {} units to do", runId, todo.size(), run.totalUnits());
		ExecutorService pool = Executors.newFixedThreadPool(properties.threads(), r -> {
			Thread t = new Thread(r, "experiment-unit");
			t.setDaemon(true);
			return t;
		});
		try {
			for (int from = 0; from < todo.size(); from += properties.batchSize()) {
				if (repository.cancelRequested(runId)) {
					repository.finish(runId, ExperimentRun.Status.CANCELLED, null, clock.instant());
					log.info("Experiment {} cancelled", runId);
					return;
				}
				List<UnitResult.UnitKey> batch = todo.subList(from, Math.min(todo.size(), from + properties.batchSize()));
				List<Future<UnitResult>> futures = new ArrayList<>();
				for (UnitResult.UnitKey key : batch) {
					futures.add(pool.submit(() -> runUnit(engine, run, key)));
				}
				List<UnitResult> results = new ArrayList<>();
				RunAbortedException abort = null;
				for (Future<UnitResult> future : futures) {
					try {
						results.add(future.get());
					}
					catch (ExecutionException e) {
						if (e.getCause() instanceof RunAbortedException a) {
							abort = abort == null ? a : abort;
						}
						else {
							throw new IllegalStateException(e.getCause());
						}
					}
				}
				repository.addResults(runId, results);
				CachingPredictionClient.Versions versions = cache.versions();
				repository.setVersions(runId, versions.modelVersion(), versions.referenceVersion());
				if (abort != null) {
					throw abort;
				}
				log.info("Experiment {}: {} of {} units done", runId, Math.min(todo.size(), from + batch.size()),
						todo.size());
			}
			repository.finish(runId, ExperimentRun.Status.COMPLETED, null, clock.instant());
			log.info("Experiment {} completed", runId);
		}
		catch (RuntimeException | InterruptedException e) {
			String message = e instanceof RunAbortedException ? e.getMessage()
					: "Unexpected error: " + e.getClass().getSimpleName() + ": " + e.getMessage();
			log.error("Experiment {} failed: {}", runId, message, e);
			repository.finish(runId, ExperimentRun.Status.FAILED, message + " (finished units are kept; resume to"
					+ " continue)", clock.instant());
			if (e instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
		}
		finally {
			pool.shutdownNow();
		}
	}

	/** Every unit of the run without a stored result, in policy, scenario, replicate and record order. */
	static List<UnitResult.UnitKey> pending(ExperimentRun run, Set<UnitResult.UnitKey> stored) {
		List<UnitResult.UnitKey> keys = new ArrayList<>();
		for (int p = 0; p < run.policies().size(); p++) {
			for (int s = 0; s < run.scenarios().size(); s++) {
				int replicates = ExperimentService.replicatesFor(run.policies().get(p), run.scenarios().get(s),
						run.replicates());
				for (int r = 1; r <= replicates; r++) {
					for (String record : run.recordIds()) {
						UnitResult.UnitKey key = new UnitResult.UnitKey(p, s, record, r);
						if (!stored.contains(key)) {
							keys.add(key);
						}
					}
				}
			}
		}
		return keys;
	}

	private record Engine(InMemorySessionRepository memory, SessionService sessions,
			AcquisitionOrchestrator orchestrator) {
	}

	private UnitResult runUnit(Engine engine, ExperimentRun run, UnitResult.UnitKey key) {
		PolicyConfiguration policy = run.policies().get(key.policyIndex());
		ProviderScenario scenario = run.scenarios().get(key.scenarioIndex());
		for (int attempt = 1;; attempt++) {
			UUID sessionId = null;
			try {
				long start = System.nanoTime();
				sessionId = engine.sessions().create(key.recordId(), policy, scenario, key.replicate()).session().id();
				int limit = config.providerIds().size() + 2;
				boolean stopped = false;
				for (int i = 0; i < limit && !stopped; i++) {
					stopped = engine.orchestrator().advance(sessionId).outcome() == AdvanceResult.Outcome.STOPPED;
				}
				SessionHistory history = engine.memory().remove(sessionId).orElseThrow();
				sessionId = null;
				if (!stopped) {
					return UnitResult.error(key, "The session did not stop within " + limit + " decisions");
				}
				return toResult(key, history, (System.nanoTime() - start) / 1_000);
			}
			catch (PredictionUnavailableException e) {
				if (attempt >= properties.retries()) {
					throw new RunAbortedException("The ML service is unavailable: " + e.getMessage(), e);
				}
				sleep(200L * attempt);
			}
			catch (VersionChangedException e) {
				throw new RunAbortedException(e.getMessage(), e);
			}
			catch (RuntimeException e) {
				return UnitResult.error(key, e.getClass().getSimpleName() + ": " + e.getMessage());
			}
			finally {
				if (sessionId != null) {
					engine.memory().remove(sessionId);
				}
			}
		}
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RunAbortedException("Interrupted", e);
		}
	}

	/** The result of a finished unit session: probabilities, costs, times and calls, no feature values. */
	static UnitResult toResult(UnitResult.UnitKey key, SessionHistory history, long executionUs) {
		List<PredictionSnapshot> predictions = history.predictions();
		List<UnitResult.StepTrace> steps = new ArrayList<>();
		int acquisitions = 0;
		int failures = 0;
		int timeouts = 0;
		for (AcquisitionStep step : history.steps()) {
			String outcome = "SUCCESS".equals(step.status()) ? "SUCCESS" : step.failureType();
			switch (outcome) {
				case "SUCCESS" -> acquisitions++;
				case "TIMEOUT" -> timeouts++;
				default -> failures++;
			}
			Double after = step.predictionSequenceNumber() == null ? null
					: predictions.get(step.predictionSequenceNumber()).probability();
			DecisionDetails.Candidate chosen = step.decisionDetails() == null ? null
					: step.decisionDetails()
						.candidates()
						.stream()
						.filter(DecisionDetails.Candidate::selected)
						.findFirst()
						.orElse(null);
			steps.add(new UnitResult.StepTrace(step.providerId(), outcome, after, step.chargedCost(),
					step.simulatedLatencyMs(), chosen == null ? null : chosen.expectedInformationGainBits(),
					chosen == null ? null : chosen.score()));
		}
		var s = history.session();
		return new UnitResult(key.policyIndex(), key.scenarioIndex(), key.recordId(), key.replicate(),
				UnitResult.Status.OK, predictions.getFirst().probability(), history.latestPrediction().probability(),
				s.totalCost(), s.accumulatedSimulatedMs(), steps.size(), acquisitions, failures, timeouts, s.stopReason(),
				steps, firstDecisionEig(history), executionUs, null);
	}

	/**
	 * Expected information gain of every provider estimated at the unit's first decision: the decision of
	 * the first call, or the stop decision if the session stopped before any call. Unavailable or
	 * infeasible providers are not estimated and do not appear. {@code null} if nothing was estimated.
	 */
	static Map<String, Double> firstDecisionEig(SessionHistory history) {
		DecisionDetails first = history.steps().isEmpty() ? history.session().stopDecision()
				: history.steps().getFirst().decisionDetails();
		if (first == null) {
			return null;
		}
		Map<String, Double> eig = new LinkedHashMap<>();
		first.candidates()
			.stream()
			.filter(c -> c.expectedInformationGainBits() != null)
			.forEach(c -> eig.put(c.providerId(), c.expectedInformationGainBits()));
		return eig.isEmpty() ? null : eig;
	}

}
