package edu.auk.acquisition.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import edu.auk.acquisition.scenario.CatalogScenario;
import edu.auk.acquisition.scenario.ProviderScenario;
import edu.auk.acquisition.scenario.ProviderSettings;
import edu.auk.acquisition.scenario.ScenarioKind;
import edu.auk.acquisition.scenario.ScenarioRepository;

/**
 * Stores the scenario catalog with plain SQL. The database itself refuses to change or delete a
 * stored scenario (triggers in V6); only archiving a custom scenario is allowed.
 */
@Repository
class JdbcScenarioRepository implements ScenarioRepository {

	private final JdbcClient jdbc;

	JdbcScenarioRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(readOnly = true)
	public List<CatalogScenario> findAll() {
		Map<String, Map<String, ProviderSettings>> settings = new HashMap<>();
		jdbc.sql("SELECT * FROM provider_scenario_setting")
			.query(rs -> {
				settings.computeIfAbsent(rs.getString("scenario_id"), id -> new TreeMap<>())
					.put(rs.getString("provider_id"), settings(rs));
			});
		List<CatalogScenario> scenarios = new ArrayList<>();
		jdbc.sql("SELECT * FROM provider_scenario ORDER BY id")
			.query(rs -> {
				scenarios.add(scenario(rs, settings.getOrDefault(rs.getString("id"), Map.of())));
			});
		return scenarios;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<CatalogScenario> find(String id) {
		Map<String, ProviderSettings> settings = new TreeMap<>();
		jdbc.sql("SELECT * FROM provider_scenario_setting WHERE scenario_id = :id")
			.param("id", id)
			.query(rs -> {
				settings.put(rs.getString("provider_id"), settings(rs));
			});
		return jdbc.sql("SELECT * FROM provider_scenario WHERE id = :id")
			.param("id", id)
			.query((rs, n) -> scenario(rs, settings))
			.optional();
	}

	@Override
	@Transactional
	public void insert(CatalogScenario s) {
		ProviderScenario scenario = s.scenario();
		jdbc.sql("""
				INSERT INTO provider_scenario (id, display_name, description, kind, seed, created_at, archived_at)
				VALUES (:id, :name, :description, :kind, :seed, :createdAt, :archivedAt)
				""")
			.param("id", scenario.version())
			.param("name", s.displayName())
			.param("description", scenario.description())
			.param("kind", s.kind().name())
			.param("seed", scenario.seed())
			.param("createdAt", utc(s.createdAt()))
			.param("archivedAt", s.archivedAt() == null ? null : utc(s.archivedAt()))
			.update();
		scenario.providers()
			.forEach((provider, p) -> jdbc.sql("""
					INSERT INTO provider_scenario_setting (scenario_id, provider_id, cost, latency_ms, latency_jitter_ms,
					    timeout_ms, failure_rate, available)
					VALUES (:id, :provider, :cost, :latency, :jitter, :timeout, :failureRate, :available)
					""")
				.param("id", scenario.version())
				.param("provider", provider)
				.param("cost", p.cost())
				.param("latency", p.latencyMs())
				.param("jitter", p.latencyJitterMs())
				.param("timeout", p.timeoutMs())
				.param("failureRate", p.failureRate())
				.param("available", p.available())
				.update());
	}

	@Override
	public boolean archive(String id, Instant at) {
		return jdbc.sql("""
				UPDATE provider_scenario SET archived_at = :at
				WHERE id = :id AND kind = 'CUSTOM' AND archived_at IS NULL
				""").param("at", utc(at)).param("id", id).update() == 1;
	}

	private static ProviderSettings settings(ResultSet rs) throws SQLException {
		Long timeout = (Long) rs.getObject("timeout_ms");
		return new ProviderSettings(rs.getBigDecimal("cost"), rs.getLong("latency_ms"), rs.getBoolean("available"),
				rs.getDouble("failure_rate"), timeout, rs.getLong("latency_jitter_ms"));
	}

	private static CatalogScenario scenario(ResultSet rs, Map<String, ProviderSettings> settings) throws SQLException {
		OffsetDateTime archived = rs.getObject("archived_at", OffsetDateTime.class);
		return new CatalogScenario(
				new ProviderScenario(rs.getString("id"), rs.getString("description"), rs.getLong("seed"), settings),
				rs.getString("display_name"), ScenarioKind.valueOf(rs.getString("kind")),
				rs.getObject("created_at", OffsetDateTime.class).toInstant(),
				archived == null ? null : archived.toInstant());
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
