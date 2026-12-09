package edu.auk.acquisition.experiment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentNotFoundException;
import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentStateException;
import edu.auk.acquisition.experiment.ExperimentExceptions.InvalidExperimentException;
import edu.auk.acquisition.feature.FeatureConfiguration;
import edu.auk.acquisition.policy.PolicyCatalog;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.policy.PolicyExceptions.InvalidPolicyException;
import edu.auk.acquisition.policy.PolicyExceptions.UnknownPolicyException;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.scenario.ScenarioCatalog;
import edu.auk.acquisition.session.InitialInformationLoader;

/**
 * Creates, lists, cancels and resumes experiment runs. A run is validated completely before it is
 * stored; it then runs in the background ({@link ExperimentRunner}). Only one run can be queued or
 * running at a time; interactive sessions keep working meanwhile.
 */
@Service
public class ExperimentService {

	private static final Logger log = LoggerFactory.getLogger(ExperimentService.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	public static final int MAX_POLICIES = 200;

	public static final int MAX_SCENARIOS = 100;

	public static final int MAX_REPLICATES = 100;

	private final ExperimentRepository repository;
	private final ExperimentRunner runner;
	private final PolicyCatalog policies;
	private final ScenarioCatalog scenarios;
	private final InitialInformationLoader records;
	private final FeatureConfiguration config;
	private final ExperimentProperties properties;
	private final Clock clock;

	public ExperimentService(ExperimentRepository repository, ExperimentRunner runner, PolicyCatalog policies,
			ScenarioCatalog scenarios, InitialInformationLoader records, FeatureConfiguration config,
			ExperimentProperties properties, Clock clock) {
		this.repository = repository;
		this.runner = runner;
		this.policies = policies;
		this.scenarios = scenarios;
		this.records = records;
		this.config = config;
		this.properties = properties;
		this.clock = clock;
	}

	/** Runs that were queued or running when the application stopped cannot continue by themselves. */
	@EventListener(ApplicationReadyEvent.class)
	public void failInterruptedRuns() {
		int failed = repository.failInterrupted("Interrupted by a restart of the backend; resume the run to continue",
				clock.instant());
		if (failed > 0) {
			log.warn("{} experiment run(s) were interrupted by a restart and marked as failed", failed);
		}
	}

	/**
	 * A validated run request: what {@link #create} would store, with its exact unit count, configuration
	 * hash and the code version this backend records with its runs.
	 */
	public record Plan(String name, List<String> recordIds, List<PolicyConfiguration> policies,
			List<ProviderScenario> scenarios, int replicates, long units, String configHash, String codeVersion) {

		/** Units of one scenario over all policies, by the same rule as {@link #totalUnits}. */
		public long unitsOf(ProviderScenario scenario) {
			return totalUnits(recordIds.size(), policies, List.of(scenario), replicates);
		}

	}

	/**
	 * Validates a run request exactly as {@link #create} does, without storing or starting anything.
	 *
	 * @throws InvalidExperimentException listing every problem
	 */
	public Plan plan(ExperimentRequest request) {
		List<String> problems = new ArrayList<>();
		String name = request.name() == null ? "" : request.name().strip();
		if (name.isEmpty() || name.length() > 200) {
			problems.add("name: must have 1 to 200 characters");
		}
		List<String> recordIds = request.records() == null ? List.of()
				: request.records().resolve(records.recordIds(), problems);
		if (request.records() == null) {
			problems.add("records: required");
		}
		List<PolicyConfiguration> configurations = policies(request, problems);
		List<ProviderScenario> snapshots = scenarios(request, problems);
		int replicates = request.replicates() == null ? 1 : request.replicates();
		if (replicates < 1 || replicates > MAX_REPLICATES) {
			problems.add("replicates: must be between 1 and " + MAX_REPLICATES);
		}
		long units = problems.isEmpty() ? totalUnits(recordIds.size(), configurations, snapshots, replicates) : 0;
		if (units > properties.maxUnits()) {
			problems.add("the run would have " + units + " units; at most " + properties.maxUnits() + " are allowed");
		}
		if (!problems.isEmpty()) {
			throw new InvalidExperimentException(problems);
		}
		return new Plan(name, recordIds, configurations, snapshots, replicates, units,
				configHash(records.split(), recordIds, configurations, snapshots, replicates), properties.codeVersion());
	}

	/**
	 * Validates and stores a run, then starts it in the background.
	 *
	 * @throws InvalidExperimentException listing every problem
	 * @throws ExperimentExceptions.ExperimentInProgressException if another run is queued or running
	 */
	public ExperimentRun create(ExperimentRequest request) {
		Plan plan = plan(request);
		ExperimentRun run = new ExperimentRun(UUID.randomUUID(), plan.name(), ExperimentRun.Status.QUEUED,
				records.split(), records.accessMode(), request.records(), plan.recordIds(), plan.replicates(),
				plan.policies(), plan.scenarios(), config.version(), null, null, plan.codeVersion(),
				plan.configHash(), (int) plan.units(), 0, 0, false, null, clock.instant(), null, null);
		repository.insert(run);
		log.info("Experiment {} '{}' queued: {} records, {} policies, {} scenarios, {} replicates, {} units", run.id(),
				plan.name(), plan.recordIds().size(), plan.policies().size(), plan.scenarios().size(), plan.replicates(),
				plan.units());
		runner.start(run.id());
		return run;
	}

	private List<PolicyConfiguration> policies(ExperimentRequest request, List<String> problems) {
		List<PolicyConfiguration> configurations = new ArrayList<>();
		if (request.policies() == null || request.policies().isEmpty() || request.policies().size() > MAX_POLICIES) {
			problems.add("policies: must list between 1 and " + MAX_POLICIES + " policies");
			return configurations;
		}
		Map<String, Integer> keys = new LinkedHashMap<>();
		for (int i = 0; i < request.policies().size(); i++) {
			int index = i;
			ExperimentRequest.PolicyRequest p = request.policies().get(i);
			try {
				if (p == null || p.policyId() == null) {
					throw new UnknownPolicyException(null, policies.presetIds());
				}
				PolicyConfiguration c = policies.configure(p.policyId(), p.parameters(), p.budget());
				Integer earlier = keys.putIfAbsent(c.key(), i);
				if (earlier != null) {
					problems.add("policies[" + i + "]: the same configuration as policies[" + earlier + "]");
				}
				configurations.add(c);
			}
			catch (InvalidPolicyException e) {
				e.problems().forEach(problem -> problems.add("policies[" + index + "]." + problem));
			}
			catch (UnknownPolicyException e) {
				problems.add("policies[" + i + "]: " + e.getMessage());
			}
		}
		return configurations;
	}

	private List<ProviderScenario> scenarios(ExperimentRequest request, List<String> problems) {
		List<ProviderScenario> snapshots = new ArrayList<>();
		if (request.scenarioIds() == null || request.scenarioIds().isEmpty()
				|| request.scenarioIds().size() > MAX_SCENARIOS) {
			problems.add("scenarioIds: must list between 1 and " + MAX_SCENARIOS + " scenarios");
			return snapshots;
		}
		Set<String> seen = new HashSet<>();
		for (String id : request.scenarioIds()) {
			if (!seen.add(id)) {
				problems.add("scenarioIds: " + id + " is listed twice");
				continue;
			}
			scenarios.find(id).ifPresentOrElse(snapshots::add,
					() -> problems.add("scenarioIds: " + id + " is not a selectable scenario"));
		}
		return snapshots;
	}

	/**
	 * Whether outcomes can differ between replicates: some available provider fails with a
	 * probability strictly between 0 and 1, or has latency jitter.
	 */
	static boolean stochastic(ProviderScenario scenario) {
		return scenario.providers().values().stream().filter(ProviderSettings::available)
			.anyMatch(s -> (s.failureRate() > 0 && s.failureRate() < 1) || s.latencyJitterMs() > 0);
	}

	/** Replicates of one policy and scenario: all for stochastic scenarios and the random policy, else one. */
	static int replicatesFor(PolicyConfiguration policy, ProviderScenario scenario, int replicates) {
		return stochastic(scenario) || PolicyCatalog.RANDOM.equals(policy.family()) ? replicates : 1;
	}

	static long totalUnits(int records, List<PolicyConfiguration> policies, List<ProviderScenario> scenarios,
			int replicates) {
		long units = 0;
		for (PolicyConfiguration p : policies) {
			for (ProviderScenario s : scenarios) {
				units += (long) records * replicatesFor(p, s, replicates);
			}
		}
		return units;
	}

	static String configHash(String split, List<String> recordIds, List<PolicyConfiguration> policies,
			List<ProviderScenario> scenarios, int replicates) {
		Map<String, Object> canonical = new LinkedHashMap<>();
		canonical.put("split", split);
		canonical.put("records", recordIds);
		canonical.put("policies", policies.stream().map(PolicyConfiguration::key).toList());
		canonical.put("scenarios", scenarios.stream().map(ProviderScenario::toJson).toList());
		canonical.put("replicates", replicates);
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
				.digest(JSON.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** @throws ExperimentNotFoundException if there is no such run */
	public ExperimentRun get(UUID id) {
		return repository.find(id).orElseThrow(() -> new ExperimentNotFoundException(id));
	}

	public List<ExperimentRun> list(int limit) {
		return repository.list(limit);
	}

	/** JSON keys that would carry per-record data; an evaluation holds aggregates only. */
	static final Set<String> PER_RECORD_KEYS = Set.of("recordId", "recordIds", "label", "labels",
			"finalProbability", "probabilities");

	/**
	 * Stores the offline evaluation of a completed validation run (or why it could not be evaluated),
	 * replacing an earlier one. Test runs are refused until the freeze manifest exists.
	 *
	 * @param body the evaluator's payload, or {@code {"error": "..."}}
	 */
	public void storeEvaluation(UUID id, Map<String, Object> body) {
		ExperimentRun run = get(id);
		if (run.status() != ExperimentRun.Status.COMPLETED) {
			throw new ExperimentStateException("Experiment " + id + " is " + run.status() + "; only completed runs"
					+ " are evaluated");
		}
		if (!"validation".equals(run.datasetSplit())) {
			throw new ExperimentStateException("Test runs are evaluated only with the freeze manifest");
		}
		if (body.containsKey("error")) {
			repository.storeEvaluation(id, new ExperimentRepository.StoredEvaluation("ERROR", null, null, null,
					String.valueOf(body.get("error")), clock.instant()));
			return;
		}
		List<String> problems = new ArrayList<>();
		if (!id.toString().equals(body.get("experimentId"))) {
			problems.add("experimentId: must be " + id);
		}
		if (!run.configHash().equals(body.get("configHash"))) {
			problems.add("configHash: does not match the run");
		}
		if (!(body.get("evaluatorVersion") instanceof String) || !(body.get("labelsSha256") instanceof String)
				|| !(body.get("groups") instanceof List<?>)) {
			problems.add("evaluatorVersion, labelsSha256 and groups are required");
		}
		perRecordKeys(body, "", problems);
		if (!problems.isEmpty()) {
			throw new InvalidExperimentException(problems);
		}
		repository.storeEvaluation(id, new ExperimentRepository.StoredEvaluation("OK",
				(String) body.get("evaluatorVersion"), (String) body.get("labelsSha256"), JSON.writeValueAsString(body),
				null, clock.instant()));
		log.info("Stored the evaluation of experiment {}", id);
	}

	private static void perRecordKeys(Object value, String path, List<String> problems) {
		if (value instanceof Map<?, ?> map) {
			map.forEach((k, v) -> {
				if (PER_RECORD_KEYS.contains(String.valueOf(k))) {
					problems.add(path + k + ": an evaluation holds aggregates only, no per-record values");
				}
				perRecordKeys(v, path + k + ".", problems);
			});
		}
		else if (value instanceof List<?> list) {
			list.forEach(v -> perRecordKeys(v, path, problems));
		}
	}

	/** @throws ExperimentStateException if the run has no evaluation yet */
	public ExperimentRepository.StoredEvaluation evaluation(UUID id) {
		get(id);
		return repository.evaluation(id)
			.orElseThrow(() -> new ExperimentExceptions.EvaluationNotFoundException(id));
	}

	/** Asks a queued or running run to stop after its current batch; finished units are kept. */
	public ExperimentRun cancel(UUID id) {
		ExperimentRun run = get(id);
		if (!run.status().active()) {
			throw new ExperimentStateException("Experiment " + id + " is " + run.status() + " and cannot be cancelled");
		}
		repository.requestCancel(id);
		return get(id);
	}

	/** Continues a failed or cancelled run: only units without a result are run. */
	public ExperimentRun resume(UUID id) {
		ExperimentRun run = get(id);
		if (run.status() != ExperimentRun.Status.FAILED && run.status() != ExperimentRun.Status.CANCELLED) {
			throw new ExperimentStateException("Experiment " + id + " is " + run.status() + "; only a failed or"
					+ " cancelled run can be resumed");
		}
		if (!repository.requeue(id)) {
			throw new ExperimentStateException("Experiment " + id + " could not be resumed");
		}
		log.info("Experiment {} resumed: {} of {} units done", id, run.doneUnits(), run.totalUnits());
		runner.start(id);
		return get(id);
	}

}
