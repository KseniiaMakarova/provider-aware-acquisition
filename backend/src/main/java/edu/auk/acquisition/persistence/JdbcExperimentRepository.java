package edu.auk.acquisition.persistence;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import edu.auk.acquisition.experiment.ExperimentExceptions.ExperimentInProgressException;
import edu.auk.acquisition.experiment.ExperimentRepository;
import edu.auk.acquisition.experiment.ExperimentRun;
import edu.auk.acquisition.experiment.ExperimentSummary;
import edu.auk.acquisition.experiment.RecordSelection;
import edu.auk.acquisition.experiment.UnitResult;
import edu.auk.acquisition.policy.PolicyConfiguration;
import edu.auk.acquisition.scenario.ProviderScenario;

/** Stores experiment runs and unit results with plain SQL. Results hold no feature values or labels. */
@Repository
class JdbcExperimentRepository implements ExperimentRepository {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
	};

	private static final TypeReference<List<PolicyConfiguration>> POLICIES = new TypeReference<>() {
	};

	private static final TypeReference<List<ProviderScenario>> SCENARIOS = new TypeReference<>() {
	};

	private static final TypeReference<List<UnitResult.StepTrace>> STEPS = new TypeReference<>() {
	};

	private static final TypeReference<LinkedHashMap<String, Double>> EIG = new TypeReference<>() {
	};

	private static final String EVALUATED =
			"EXISTS (SELECT 1 FROM experiment_evaluation e WHERE e.run_id = r.id) AS evaluated";

	/** Results read per query when exporting a whole run. */
	static final int EXPORT_CHUNK = 5000;

	private final JdbcClient jdbc;
	private final JdbcTemplate template;

	JdbcExperimentRepository(JdbcClient jdbc, JdbcTemplate template) {
		this.jdbc = jdbc;
		this.template = template;
	}

	@Override
	public void insert(ExperimentRun run) {
		try {
			jdbc.sql("""
					INSERT INTO experiment_run (id, name, status, dataset_split, access_mode, record_selection, record_ids,
					    replicates, policies, scenarios, feature_config_version, model_version, reference_version,
					    code_version, config_hash, total_units, done_units, failed_units, cancel_requested, error,
					    created_at, started_at, finished_at)
					VALUES (:id, :name, :status, :split, :accessMode, CAST(:selection AS jsonb), CAST(:records AS jsonb),
					    :replicates, CAST(:policies AS jsonb), CAST(:scenarios AS jsonb), :featureConfig, :model,
					    :reference, :code, :hash, :total, 0, 0, false, NULL, :createdAt, NULL, NULL)
					""")
				.param("id", run.id())
				.param("name", run.name())
				.param("status", run.status().name())
				.param("split", run.datasetSplit())
				.param("accessMode", run.accessMode())
				.param("selection", JSON.writeValueAsString(run.recordSelection()))
				.param("records", JSON.writeValueAsString(run.recordIds()))
				.param("replicates", run.replicates())
				.param("policies", JSON.writeValueAsString(run.policies()))
				.param("scenarios", JSON.writeValueAsString(run.scenarios()))
				.param("featureConfig", run.featureConfigVersion())
				.param("model", run.modelVersion())
				.param("reference", run.referenceVersion())
				.param("code", run.codeVersion())
				.param("hash", run.configHash())
				.param("total", run.totalUnits())
				.param("createdAt", utc(run.createdAt()))
				.update();
		}
		catch (DuplicateKeyException e) {
			throw new ExperimentInProgressException();
		}
	}

	@Override
	public Optional<ExperimentRun> find(UUID id) {
		return jdbc.sql("SELECT r.*, " + EVALUATED + " FROM experiment_run r WHERE r.id = :id")
			.param("id", id)
			.query(this::mapRun)
			.optional();
	}

	@Override
	public List<ExperimentRun> list(int limit) {
		return jdbc.sql("SELECT r.*, " + EVALUATED + " FROM experiment_run r ORDER BY r.created_at DESC LIMIT :limit")
			.param("limit", limit)
			.query(this::mapRun)
			.list();
	}

	@Override
	public void markRunning(UUID id, Instant at) {
		jdbc.sql("""
				UPDATE experiment_run SET status = 'RUNNING', started_at = COALESCE(started_at, :at), error = NULL
				WHERE id = :id
				""").param("at", utc(at)).param("id", id).update();
	}

	@Override
	public boolean requeue(UUID id) {
		try {
			return jdbc.sql("""
					UPDATE experiment_run SET status = 'QUEUED', cancel_requested = false, error = NULL, finished_at = NULL
					WHERE id = :id AND status IN ('FAILED', 'CANCELLED')
					""").param("id", id).update() == 1;
		}
		catch (DuplicateKeyException e) {
			throw new ExperimentInProgressException();
		}
	}

	@Override
	public void finish(UUID id, ExperimentRun.Status status, String error, Instant at) {
		jdbc.sql("UPDATE experiment_run SET status = :status, error = :error, finished_at = :at WHERE id = :id")
			.param("status", status.name())
			.param("error", error)
			.param("at", utc(at))
			.param("id", id)
			.update();
	}

	@Override
	public void requestCancel(UUID id) {
		jdbc.sql("UPDATE experiment_run SET cancel_requested = true WHERE id = :id AND status IN ('QUEUED', 'RUNNING')")
			.param("id", id)
			.update();
	}

	@Override
	public boolean cancelRequested(UUID id) {
		return jdbc.sql("SELECT cancel_requested FROM experiment_run WHERE id = :id")
			.param("id", id)
			.query(Boolean.class)
			.optional()
			.orElse(false);
	}

	@Override
	public void setVersions(UUID id, String modelVersion, String referenceVersion) {
		jdbc.sql("""
				UPDATE experiment_run SET model_version = COALESCE(model_version, :model),
				    reference_version = COALESCE(reference_version, :reference)
				WHERE id = :id
				""").param("model", modelVersion).param("reference", referenceVersion).param("id", id).update();
	}

	@Override
	public Set<UnitResult.UnitKey> storedUnits(UUID runId) {
		Set<UnitResult.UnitKey> keys = new HashSet<>();
		jdbc.sql("SELECT policy_index, scenario_index, record_id, replicate FROM experiment_result WHERE run_id = :id")
			.param("id", runId)
			.query(rs -> {
				keys.add(new UnitResult.UnitKey(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getInt(4)));
			});
		return keys;
	}

	@Override
	@Transactional
	public void addResults(UUID runId, List<UnitResult> results) {
		if (results.isEmpty()) {
			return;
		}
		int[] inserted = template.batchUpdate("""
				INSERT INTO experiment_result (run_id, policy_index, scenario_index, record_id, replicate, status,
				    initial_probability, final_probability, total_cost, simulated_ms, attempts, acquisitions, failures,
				    timeouts, stop_reason, steps, execution_us, error, first_decision_eig)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, CAST(? AS jsonb))
				ON CONFLICT DO NOTHING
				""", new BatchPreparedStatementSetter() {

			@Override
			public void setValues(PreparedStatement ps, int i) throws SQLException {
				UnitResult r = results.get(i);
				ps.setObject(1, runId);
				ps.setInt(2, r.policyIndex());
				ps.setInt(3, r.scenarioIndex());
				ps.setString(4, r.recordId());
				ps.setInt(5, r.replicate());
				ps.setString(6, r.status().name());
				ps.setObject(7, r.initialProbability(), Types.DOUBLE);
				ps.setObject(8, r.finalProbability(), Types.DOUBLE);
				ps.setBigDecimal(9, r.totalCost());
				ps.setObject(10, r.simulatedMs(), Types.BIGINT);
				ps.setObject(11, r.attempts(), Types.INTEGER);
				ps.setObject(12, r.acquisitions(), Types.INTEGER);
				ps.setObject(13, r.failures(), Types.INTEGER);
				ps.setObject(14, r.timeouts(), Types.INTEGER);
				ps.setString(15, r.stopReason());
				ps.setString(16, r.steps() == null ? null : JSON.writeValueAsString(r.steps()));
				ps.setObject(17, r.executionUs(), Types.BIGINT);
				ps.setString(18, r.error());
				ps.setString(19, r.firstDecisionEig() == null ? null : JSON.writeValueAsString(r.firstDecisionEig()));
			}

			@Override
			public int getBatchSize() {
				return results.size();
			}

		});
		int done = 0;
		int failed = 0;
		for (int i = 0; i < inserted.length; i++) {
			if (inserted[i] != 0) {
				done++;
				if (results.get(i).status() == UnitResult.Status.ERROR) {
					failed++;
				}
			}
		}
		jdbc.sql("UPDATE experiment_run SET done_units = done_units + :done, failed_units = failed_units + :failed"
				+ " WHERE id = :id").param("done", done).param("failed", failed).param("id", runId).update();
	}

	@Override
	public void storeEvaluation(UUID runId, StoredEvaluation e) {
		jdbc.sql("""
				INSERT INTO experiment_evaluation (run_id, status, evaluator_version, labels_sha256, payload, error,
				    evaluated_at)
				VALUES (:id, :status, :version, :sha, CAST(:payload AS jsonb), :error, :at)
				ON CONFLICT (run_id) DO UPDATE SET status = EXCLUDED.status,
				    evaluator_version = EXCLUDED.evaluator_version, labels_sha256 = EXCLUDED.labels_sha256,
				    payload = EXCLUDED.payload, error = EXCLUDED.error, evaluated_at = EXCLUDED.evaluated_at
				""")
			.param("id", runId)
			.param("status", e.status())
			.param("version", e.evaluatorVersion())
			.param("sha", e.labelsSha256())
			.param("payload", e.payloadJson())
			.param("error", e.error())
			.param("at", utc(e.evaluatedAt()))
			.update();
	}

	@Override
	public Optional<StoredEvaluation> evaluation(UUID runId) {
		return jdbc.sql("SELECT * FROM experiment_evaluation WHERE run_id = :id")
			.param("id", runId)
			.query((rs, n) -> new StoredEvaluation(rs.getString("status"), rs.getString("evaluator_version"),
					rs.getString("labels_sha256"), rs.getString("payload"), rs.getString("error"),
					instant(rs, "evaluated_at")))
			.optional();
	}

	@Override
	public Map<UUID, EvaluationState> evaluationStates(Collection<UUID> runIds) {
		Map<UUID, EvaluationState> states = new HashMap<>();
		if (runIds.isEmpty()) {
			return states;
		}
		jdbc.sql("SELECT run_id, status, error FROM experiment_evaluation WHERE run_id IN (:ids)")
			.param("ids", List.copyOf(runIds))
			.query((rs, n) -> states.put(rs.getObject("run_id", UUID.class),
					new EvaluationState(rs.getString("status"), rs.getString("error"))))
			.list();
		return states;
	}

	@Override
	public int failInterrupted(String error, Instant at) {
		return jdbc.sql("""
				UPDATE experiment_run SET status = 'FAILED', error = :error, finished_at = :at
				WHERE status IN ('QUEUED', 'RUNNING')
				""").param("error", error).param("at", utc(at)).update();
	}

	@Override
	public List<UnitResult> results(UUID runId, ResultFilter filter, int offset, int limit) {
		return jdbc.sql("SELECT * FROM experiment_result WHERE run_id = :id" + where(filter)
				+ " ORDER BY policy_index, scenario_index, record_id, replicate LIMIT :limit OFFSET :offset")
			.params(filterParams(runId, filter))
			.param("limit", limit)
			.param("offset", offset)
			.query((rs, n) -> mapResult(rs))
			.list();
	}

	@Override
	public int countResults(UUID runId, ResultFilter filter) {
		return jdbc.sql("SELECT count(*) FROM experiment_result WHERE run_id = :id" + where(filter))
			.params(filterParams(runId, filter))
			.query(Integer.class)
			.single();
	}

	private static String where(ResultFilter f) {
		return (f.policyIndex() == null ? "" : " AND policy_index = :policy")
				+ (f.scenarioIndex() == null ? "" : " AND scenario_index = :scenario")
				+ (f.recordId() == null ? "" : " AND record_id = :record");
	}

	private static Map<String, Object> filterParams(UUID runId, ResultFilter f) {
		Map<String, Object> params = new HashMap<>();
		params.put("id", runId);
		if (f.policyIndex() != null) {
			params.put("policy", f.policyIndex());
		}
		if (f.scenarioIndex() != null) {
			params.put("scenario", f.scenarioIndex());
		}
		if (f.recordId() != null) {
			params.put("record", f.recordId());
		}
		return params;
	}

	@Override
	public void forEachResult(UUID runId, Consumer<UnitResult> consumer) {
		// Keyset pagination in primary-key order, so a large run is never loaded at once.
		UnitResult last = null;
		while (true) {
			List<UnitResult> chunk = last == null
					? jdbc.sql("SELECT * FROM experiment_result WHERE run_id = :id"
							+ " ORDER BY policy_index, scenario_index, record_id, replicate LIMIT :limit")
						.param("id", runId)
						.param("limit", EXPORT_CHUNK)
						.query((rs, n) -> mapResult(rs))
						.list()
					: jdbc.sql("SELECT * FROM experiment_result WHERE run_id = :id AND (policy_index, scenario_index,"
							+ " record_id, replicate) > (:p, :s, :r, :rep)"
							+ " ORDER BY policy_index, scenario_index, record_id, replicate LIMIT :limit")
						.param("id", runId)
						.param("p", last.policyIndex())
						.param("s", last.scenarioIndex())
						.param("r", last.recordId())
						.param("rep", last.replicate())
						.param("limit", EXPORT_CHUNK)
						.query((rs, n) -> mapResult(rs))
						.list();
			chunk.forEach(consumer);
			if (chunk.size() < EXPORT_CHUNK) {
				return;
			}
			last = chunk.getLast();
		}
	}

	@Override
	public List<ExperimentSummary.Group> summary(UUID runId) {
		Map<List<Integer>, Map<String, Double>> stops = new HashMap<>();
		jdbc.sql("""
				SELECT policy_index, scenario_index, stop_reason, count(*) AS n FROM experiment_result
				WHERE run_id = :id AND status = 'OK' GROUP BY 1, 2, 3
				""").param("id", runId).query(rs -> {
			stops.computeIfAbsent(List.of(rs.getInt(1), rs.getInt(2)), k -> new LinkedHashMap<>())
				.put(rs.getString(3), rs.getDouble(4));
		});
		Map<List<Integer>, Map<String, double[]>> uses = new HashMap<>();
		jdbc.sql("""
				SELECT r.policy_index, r.scenario_index, s ->> 'providerId' AS provider, count(*) AS attempted,
				    count(*) FILTER (WHERE s ->> 'outcome' = 'SUCCESS') AS acquired
				FROM experiment_result r, jsonb_array_elements(r.steps) s
				WHERE r.run_id = :id AND r.status = 'OK' GROUP BY 1, 2, 3
				""").param("id", runId).query(rs -> {
			uses.computeIfAbsent(List.of(rs.getInt(1), rs.getInt(2)), k -> new LinkedHashMap<>())
				.put(rs.getString(3), new double[] { rs.getDouble(4), rs.getDouble(5) });
		});
		return jdbc.sql("""
				SELECT policy_index, scenario_index,
				    count(*) FILTER (WHERE status = 'OK') AS units,
				    count(*) FILTER (WHERE status = 'ERROR') AS errors,
				    count(DISTINCT record_id) AS records, max(replicate) AS replicates,
				    avg(total_cost) FILTER (WHERE status = 'OK') AS cost_mean,
				    percentile_cont(0.5) WITHIN GROUP (ORDER BY total_cost) FILTER (WHERE status = 'OK') AS cost_median,
				    percentile_cont(0.95) WITHIN GROUP (ORDER BY total_cost) FILTER (WHERE status = 'OK') AS cost_p95,
				    min(total_cost) FILTER (WHERE status = 'OK') AS cost_min,
				    max(total_cost) FILTER (WHERE status = 'OK') AS cost_max,
				    avg(simulated_ms) FILTER (WHERE status = 'OK') AS time_mean,
				    percentile_cont(0.5) WITHIN GROUP (ORDER BY simulated_ms) FILTER (WHERE status = 'OK') AS time_median,
				    percentile_cont(0.95) WITHIN GROUP (ORDER BY simulated_ms) FILTER (WHERE status = 'OK') AS time_p95,
				    min(simulated_ms) FILTER (WHERE status = 'OK') AS time_min,
				    max(simulated_ms) FILTER (WHERE status = 'OK') AS time_max,
				    avg(attempts) FILTER (WHERE status = 'OK') AS attempts,
				    avg(acquisitions) FILTER (WHERE status = 'OK') AS acquisitions,
				    avg(failures) FILTER (WHERE status = 'OK') AS failures,
				    avg(timeouts) FILTER (WHERE status = 'OK') AS timeouts,
				    avg(execution_us) FILTER (WHERE status = 'OK') AS execution_us
				FROM experiment_result WHERE run_id = :id GROUP BY policy_index, scenario_index
				ORDER BY policy_index, scenario_index
				""").param("id", runId).query((rs, n) -> {
			List<Integer> key = List.of(rs.getInt("policy_index"), rs.getInt("scenario_index"));
			int units = rs.getInt("units");
			Map<String, Double> stopShares = new LinkedHashMap<>();
			stops.getOrDefault(key, Map.of()).forEach((reason, count) -> stopShares.put(reason, count / units));
			Map<String, ExperimentSummary.ProviderUse> providerUse = new LinkedHashMap<>();
			uses.getOrDefault(key, Map.of())
				.forEach((p, c) -> providerUse.put(p, new ExperimentSummary.ProviderUse(c[0] / units, c[1] / units)));
			return new ExperimentSummary.Group(key.get(0), key.get(1), units, rs.getInt("errors"), rs.getInt("records"),
					rs.getInt("replicates"), stats(rs, "cost"), stats(rs, "time"), rs.getDouble("attempts"),
					rs.getDouble("acquisitions"), rs.getDouble("failures"), rs.getDouble("timeouts"), stopShares,
					providerUse, rs.getDouble("execution_us"));
		}).list();
	}

	private static ExperimentSummary.Stats stats(ResultSet rs, String prefix) throws SQLException {
		return new ExperimentSummary.Stats(rs.getDouble(prefix + "_mean"), rs.getDouble(prefix + "_median"),
				rs.getDouble(prefix + "_p95"), rs.getDouble(prefix + "_min"), rs.getDouble(prefix + "_max"));
	}

	private ExperimentRun mapRun(ResultSet rs, int rowNum) throws SQLException {
		return new ExperimentRun(rs.getObject("id", UUID.class), rs.getString("name"),
				ExperimentRun.Status.valueOf(rs.getString("status")), rs.getString("dataset_split"),
				rs.getString("access_mode"), JSON.readValue(rs.getString("record_selection"), RecordSelection.class),
				JSON.readValue(rs.getString("record_ids"), STRINGS), rs.getInt("replicates"),
				JSON.readValue(rs.getString("policies"), POLICIES), JSON.readValue(rs.getString("scenarios"), SCENARIOS),
				rs.getString("feature_config_version"), rs.getString("model_version"), rs.getString("reference_version"),
				rs.getString("code_version"), rs.getString("config_hash"), rs.getInt("total_units"),
				rs.getInt("done_units"), rs.getInt("failed_units"), rs.getBoolean("cancel_requested"),
				rs.getString("error"), instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "finished_at"),
				rs.getBoolean("evaluated"));
	}

	private static UnitResult mapResult(ResultSet rs) throws SQLException {
		String steps = rs.getString("steps");
		String firstEig = rs.getString("first_decision_eig");
		BigDecimal cost = rs.getBigDecimal("total_cost");
		return new UnitResult(rs.getInt("policy_index"), rs.getInt("scenario_index"), rs.getString("record_id"),
				rs.getInt("replicate"), UnitResult.Status.valueOf(rs.getString("status")),
				(Double) rs.getObject("initial_probability"), (Double) rs.getObject("final_probability"),
				cost == null ? null : cost.stripTrailingZeros(), (Long) rs.getObject("simulated_ms"),
				(Integer) rs.getObject("attempts"), (Integer) rs.getObject("acquisitions"),
				(Integer) rs.getObject("failures"), (Integer) rs.getObject("timeouts"), rs.getString("stop_reason"),
				steps == null ? null : JSON.readValue(steps, STEPS), firstEig == null ? null : JSON.readValue(firstEig, EIG),
				(Long) rs.getObject("execution_us"), rs.getString("error"));
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

}
