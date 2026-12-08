package edu.auk.acquisition.experiment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import edu.auk.acquisition.session.AcquisitionSession;
import edu.auk.acquisition.session.AcquisitionStep;
import edu.auk.acquisition.session.PredictionSnapshot;
import edu.auk.acquisition.session.SessionExceptions;
import edu.auk.acquisition.session.SessionHistory;
import edu.auk.acquisition.session.SessionRepository;

/**
 * Keeps the sessions of an experiment run in memory while their unit runs, so a run uses the same
 * session service and orchestrator as interactive sessions without writing every session to the
 * database. Each unit's session is removed once its result is taken. Safe for concurrent units.
 */
class InMemorySessionRepository implements SessionRepository {

	private record Stored(AcquisitionSession session, List<PredictionSnapshot> predictions, List<AcquisitionStep> steps,
			UUID claim) {
	}

	private final Map<UUID, Stored> sessions = new ConcurrentHashMap<>();

	@Override
	public void insertNew(AcquisitionSession session, PredictionSnapshot initialPrediction) {
		if (sessions.putIfAbsent(session.id(), new Stored(session, List.of(initialPrediction), List.of(), null)) != null) {
			throw new IllegalStateException("Session " + session.id() + " already exists");
		}
	}

	@Override
	public Optional<SessionHistory> find(UUID sessionId) {
		Stored s = sessions.get(sessionId);
		return s == null ? Optional.empty() : Optional.of(new SessionHistory(s.session(), s.predictions(), s.steps()));
	}

	@Override
	public boolean claim(UUID sessionId, UUID token, Instant now, Instant staleBefore) {
		Stored before = sessions.get(sessionId);
		if (before == null || before.claim() != null) {
			return false;
		}
		return sessions.replace(sessionId, before,
				new Stored(before.session(), before.predictions(), before.steps(), token));
	}

	@Override
	public void release(UUID sessionId, UUID token) {
		sessions.computeIfPresent(sessionId,
				(id, s) -> token.equals(s.claim()) ? new Stored(s.session(), s.predictions(), s.steps(), null) : s);
	}

	@Override
	public void saveAdvance(UUID token, AcquisitionSession updated, AcquisitionStep step, PredictionSnapshot prediction) {
		Stored s = sessions.get(updated.id());
		if (s == null || !token.equals(s.claim())) {
			throw new SessionExceptions.ClaimLostException(updated.id());
		}
		List<PredictionSnapshot> predictions = new ArrayList<>(s.predictions());
		if (prediction != null) {
			predictions.add(prediction);
		}
		List<AcquisitionStep> steps = new ArrayList<>(s.steps());
		if (step != null) {
			steps.add(step);
		}
		sessions.put(updated.id(), new Stored(updated, List.copyOf(predictions), List.copyOf(steps), null));
	}

	/** Takes a finished session out of the store. */
	Optional<SessionHistory> remove(UUID sessionId) {
		Stored s = sessions.remove(sessionId);
		return s == null ? Optional.empty() : Optional.of(new SessionHistory(s.session(), s.predictions(), s.steps()));
	}

	int size() {
		return sessions.size();
	}

}
