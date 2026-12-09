package edu.auk.acquisition.api;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.experiment.ExperimentRepository;
import edu.auk.acquisition.experiment.ExperimentRepository.EvaluationState;
import edu.auk.acquisition.experiment.ExperimentRepository.ResultFilter;
import edu.auk.acquisition.experiment.ExperimentRequest;
import edu.auk.acquisition.experiment.ExperimentRun;
import edu.auk.acquisition.experiment.ExperimentService;
import edu.auk.acquisition.experiment.ExperimentSummary;
import edu.auk.acquisition.experiment.RecordSelection;
import edu.auk.acquisition.experiment.UnitResult;
import edu.auk.acquisition.policy.Budget;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.scenario.ProviderScenario;

/**
 * Batch experiments: start a run, follow its progress, cancel or resume it, and read its results.
 * Results and summaries contain probabilities, costs, times and provider calls, never feature
 * values or labels; label-based quality metrics are computed offline by the evaluator.
 */
@RestController
@RequestMapping("/api/v1/experiments")
class ExperimentController {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final ExperimentService experiments;

	private final ExperimentRepository repository;

	ExperimentController(ExperimentService experiments, ExperimentRepository repository) {
		this.experiments = experiments;
		this.repository = repository;
	}

	/** A run to start; unknown fields are rejected. */
	record CreateExperimentRequest(String name, RecordSelection records, List<PolicyRequest> policies,
			List<String> scenarioIds, Integer replicates) {
	}

	record PolicyRequest(String policyId, Map<String, Object> policyParameters,
			CreateSessionRequest.BudgetRequest budget) {
	}

	/** Validates and queues a run, which starts at once in the background; 409 if another run is active. */
	@PostMapping
	ResponseEntity<RunView> create(@RequestBody CreateExperimentRequest request) {
		ExperimentRun run = experiments.create(toRequest(request));
		return ResponseEntity.status(HttpStatus.CREATED).body(view(run, false));
	}

	/**
	 * Validates a run request like {@link #create} and returns its exact size and configuration hash,
	 * without storing or starting anything (also while another run is active).
	 */
	@PostMapping("/preview")
	PreviewView preview(@RequestBody CreateExperimentRequest request) {
		return PreviewView.of(experiments.plan(toRequest(request)));
	}

	private static ExperimentRequest toRequest(CreateExperimentRequest request) {
		List<ExperimentRequest.PolicyRequest> policies = request.policies() == null ? null
				: request.policies()
					.stream()
					.map(p -> p == null ? null
							: new ExperimentRequest.PolicyRequest(p.policyId(), p.policyParameters(),
									p.budget() == null ? null : p.budget().toBudget()))
					.toList();
		return new ExperimentRequest(request.name(), request.records(), policies, request.scenarioIds(),
				request.replicates());
	}

	record PreviewView(String name, int recordCount, int replicates, long totalUnits, String configHash,
			String codeVersion, List<PreviewPolicy> policies, List<PreviewScenario> scenarios) {

		static PreviewView of(ExperimentService.Plan plan) {
			List<PreviewPolicy> policies = new ArrayList<>();
			for (int i = 0; i < plan.policies().size(); i++) {
				policies.add(new PreviewPolicy(i, plan.policies().get(i).key()));
			}
			List<PreviewScenario> scenarios = new ArrayList<>();
			for (int i = 0; i < plan.scenarios().size(); i++) {
				ProviderScenario s = plan.scenarios().get(i);
				scenarios.add(new PreviewScenario(i, s.version(), plan.unitsOf(s)));
			}
			return new PreviewView(plan.name(), plan.recordIds().size(), plan.replicates(), plan.units(),
					plan.configHash(), plan.codeVersion(), policies, scenarios);
		}

	}

	record PreviewPolicy(int index, String key) {
	}

	record PreviewScenario(int index, String id, long units) {
	}

	/** Runs, newest first. */
	@GetMapping
	RunsResponse list(@RequestParam(defaultValue = "50") int limit) {
		Paging paging = Paging.of(0, limit);
		List<ExperimentRun> runs = experiments.list(paging.size());
		Map<UUID, EvaluationState> states = repository.evaluationStates(runs.stream().map(ExperimentRun::id).toList());
		return new RunsResponse(runs.stream().map(r -> RunView.of(r, false, states.get(r.id()))).toList());
	}

	record RunsResponse(List<RunView> experiments) {
	}

	/** A run with its evaluation state. */
	private RunView view(ExperimentRun run, boolean withRecordIds) {
		return RunView.of(run, withRecordIds, repository.evaluationStates(List.of(run.id())).get(run.id()));
	}

	/** A run with its configuration and progress. */
	@GetMapping("/{id}")
	RunView get(@PathVariable UUID id) {
		return view(experiments.get(id), false);
	}

	/** Stops a queued or running run after its current batch; finished units are kept. */
	@PostMapping("/{id}/cancel")
	RunView cancel(@PathVariable UUID id) {
		return view(experiments.cancel(id), false);
	}

	/** Continues a failed or cancelled run with the units that have no result yet. */
	@PostMapping("/{id}/resume")
	RunView resume(@PathVariable UUID id) {
		return view(experiments.resume(id), false);
	}

	/**
	 * Stores an evaluation computed offline by the evaluator from held-out labels: aggregates only
	 * (per-record values are refused). Only completed validation runs; replaces an earlier one.
	 */
	@PutMapping("/{id}/evaluation")
	ResponseEntity<Void> storeEvaluation(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
		experiments.storeEvaluation(id, body);
		return ResponseEntity.noContent().build();
	}

	/** The run's label-based quality metrics with intervals, as computed by the offline evaluator. */
	@GetMapping(value = "/{id}/evaluation", produces = MediaType.APPLICATION_JSON_VALUE)
	String evaluation(@PathVariable UUID id) {
		ExperimentRepository.StoredEvaluation e = experiments.evaluation(id);
		Map<String, Object> head = new LinkedHashMap<>();
		head.put("experimentId", id);
		head.put("status", e.status());
		head.put("evaluatedAt", e.evaluatedAt().toString());
		head.put("error", e.error());
		String json = JSON.writeValueAsString(head);
		return e.payloadJson() == null ? json
				: json.substring(0, json.length() - 1) + ",\"evaluation\":" + e.payloadJson() + "}";
	}

	/** Operational aggregates (cost, simulated time, calls, stop reasons) per policy and scenario. */
	@GetMapping("/{id}/summary")
	SummaryResponse summary(@PathVariable UUID id) {
		ExperimentRun run = experiments.get(id);
		return new SummaryResponse(id, run.status(), run.doneUnits(), run.totalUnits(),
				repository.summary(id).stream().map(g -> GroupView.of(run, g)).toList());
	}

	record SummaryResponse(UUID experimentId, ExperimentRun.Status status, int doneUnits, int totalUnits,
			List<GroupView> groups) {
	}

	record GroupView(int policyIndex, String policyKey, int scenarioIndex, String scenarioId,
			ExperimentSummary.Group summary) {

		static GroupView of(ExperimentRun run, ExperimentSummary.Group g) {
			return new GroupView(g.policyIndex(), run.policies().get(g.policyIndex()).key(), g.scenarioIndex(),
					run.scenarios().get(g.scenarioIndex()).version(), g);
		}

	}

	/** One page of unit results, optionally of one policy, scenario or record. */
	@GetMapping("/{id}/results")
	ResultsResponse results(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "50") int size, @RequestParam(required = false) Integer policyIndex,
			@RequestParam(required = false) Integer scenarioIndex, @RequestParam(required = false) String recordId) {
		experiments.get(id);
		Paging paging = Paging.of(page, size);
		ResultFilter filter = new ResultFilter(policyIndex, scenarioIndex, recordId);
		return new ResultsResponse(paging.page(), paging.size(), repository.countResults(id, filter),
				repository.results(id, filter, paging.offset(), paging.size()));
	}

	record ResultsResponse(int page, int size, int total, List<UnitResult> results) {
	}

	/**
	 * Every result of the run as CSV (one line per unit) or JSON (the run with all its record IDs and
	 * results, including the steps of every unit).
	 */
	@GetMapping("/{id}/export")
	ResponseEntity<StreamingResponseBody> export(@PathVariable UUID id,
			@RequestParam(defaultValue = "csv") String format) {
		ExperimentRun run = experiments.get(id);
		boolean csv = switch (format) {
			case "csv" -> true;
			case "json" -> false;
			default -> throw new Paging.InvalidPagingException("format must be csv or json");
		};
		StreamingResponseBody body = out -> {
			Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
			if (csv) {
				writer.write(String.join(",", CSV_HEADER) + "\n");
				repository.forEachResult(id, r -> write(writer, csvLine(run, r)));
			}
			else {
				String head = JSON.writeValueAsString(view(run, true));
				writer.write("{\"experiment\":" + head + ",\"results\":[");
				boolean[] first = { true };
				repository.forEachResult(id, r -> {
					write(writer, (first[0] ? "" : ",") + JSON.writeValueAsString(r));
					first[0] = false;
				});
				writer.write("]}");
			}
			writer.flush();
		};
		String file = "experiment-" + id + (csv ? ".csv" : ".json");
		return ResponseEntity.ok()
			.contentType(csv ? new MediaType("text", "csv", StandardCharsets.UTF_8) : MediaType.APPLICATION_JSON)
			.header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
			.body(body);
	}

	static final List<String> CSV_HEADER = List.of("experiment_id", "policy_index", "policy_key", "scenario_index",
			"scenario_id", "record_id", "replicate", "status", "initial_probability", "final_probability", "total_cost",
			"simulated_ms", "attempts", "acquisitions", "failures", "timeouts", "stop_reason", "providers",
			"first_decision_eig", "execution_us", "error");

	/** Provider:EIG pairs of the first decision, sorted by provider ID. */
	private static String firstEig(UnitResult r) {
		return r.firstDecisionEig() == null ? ""
				: r.firstDecisionEig()
					.entrySet()
					.stream()
					.sorted(Map.Entry.comparingByKey())
					.map(e -> e.getKey() + ":" + e.getValue())
					.collect(Collectors.joining("|"));
	}

	static String csvLine(ExperimentRun run, UnitResult r) {
		String providers = r.steps() == null ? ""
				: r.steps().stream().map(s -> s.providerId() + ":" + s.outcome()).collect(Collectors.joining("|"));
		List<String> cells = new ArrayList<>(List.of(run.id().toString(), String.valueOf(r.policyIndex()),
				run.policies().get(r.policyIndex()).key(), String.valueOf(r.scenarioIndex()),
				run.scenarios().get(r.scenarioIndex()).version(), r.recordId(), String.valueOf(r.replicate()),
				r.status().name(), text(r.initialProbability()), text(r.finalProbability()),
				r.totalCost() == null ? "" : r.totalCost().toPlainString(), text(r.simulatedMs()), text(r.attempts()),
				text(r.acquisitions()), text(r.failures()), text(r.timeouts()), text(r.stopReason()), providers,
				firstEig(r), text(r.executionUs()), text(r.error())));
		return cells.stream().map(ExperimentController::quoted).collect(Collectors.joining(",")) + "\n";
	}

	private static String text(Object value) {
		return value == null ? "" : value.toString();
	}

	private static String quoted(String value) {
		return value.contains(",") || value.contains("\"") || value.contains("\n")
				? "\"" + value.replace("\"", "\"\"") + "\"" : value;
	}

	private static void write(Writer writer, String text) {
		try {
			writer.write(text);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * A run: its configuration, versions and progress.
	 *
	 * @param recordCount records evaluated
	 * @param recordIds   the record IDs (only in the JSON export)
	 * @param progress    share of units with a result
	 * @param evaluationStatus {@code OK}, {@code ERROR} (could not or should not be evaluated), or {@code null} if
	 *                    the evaluator has stored nothing yet
	 * @param evaluationNote the evaluator's reason for {@code ERROR}, e.g. that a run is not evaluated by design
	 */
	record RunView(UUID id, String name, ExperimentRun.Status status, String datasetSplit, String accessMode,
			RecordSelection recordSelection, int recordCount, List<String> recordIds, int replicates,
			List<PolicyView> policies, List<ScenarioView> scenarios, String featureConfigVersion, String modelVersion,
			String referenceVersion, String codeVersion, String configHash, int totalUnits, int doneUnits,
			int failedUnits, double progress, boolean cancelRequested, String error, Instant createdAt,
			Instant startedAt, Instant finishedAt, boolean evaluated, String evaluationStatus, String evaluationNote) {

		static RunView of(ExperimentRun r, boolean withRecordIds, EvaluationState evaluation) {
			List<PolicyView> policies = new ArrayList<>();
			for (int i = 0; i < r.policies().size(); i++) {
				policies.add(PolicyView.of(i, r.policies().get(i)));
			}
			List<ScenarioView> scenarios = new ArrayList<>();
			for (int i = 0; i < r.scenarios().size(); i++) {
				scenarios.add(new ScenarioView(i, r.scenarios().get(i)));
			}
			return new RunView(r.id(), r.name(), r.status(), r.datasetSplit(), r.accessMode(), r.recordSelection(),
					r.recordIds().size(), withRecordIds ? r.recordIds() : null, r.replicates(), policies, scenarios,
					r.featureConfigVersion(), r.modelVersion(), r.referenceVersion(), r.codeVersion(), r.configHash(),
					r.totalUnits(), r.doneUnits(), r.failedUnits(),
					r.totalUnits() == 0 ? 1.0 : (double) r.doneUnits() / r.totalUnits(), r.cancelRequested(), r.error(),
					r.createdAt(), r.startedAt(), r.finishedAt(), r.evaluated(),
					evaluation == null ? null : evaluation.status(), evaluation == null ? null : evaluation.note());
		}

	}

	record PolicyView(int index, String presetId, String family, String version, Map<String, Object> parameters,
			Budget budget, String key) {

		static PolicyView of(int index, PolicyConfiguration c) {
			return new PolicyView(index, c.presetId(), c.family(), c.version(), c.parameters(),
					c.budget().unlimited() ? null : c.budget(), c.key());
		}

	}

	/** @param scenario the snapshot the run uses (settings of every provider and the seed) */
	record ScenarioView(int index, ProviderScenario scenario) {
	}

}
