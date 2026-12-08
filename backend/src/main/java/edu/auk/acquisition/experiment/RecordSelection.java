package edu.auk.acquisition.experiment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Which records of the served split a run uses.
 *
 * @param mode       {@code ALL} records, a reproducible random {@code SAMPLE}, or an explicit {@code LIST}
 * @param sampleSize records in a sample
 * @param seed       seed of the sample (default 0)
 * @param recordIds  records of a list
 */
public record RecordSelection(Mode mode, Integer sampleSize, Long seed, List<String> recordIds) {

	public enum Mode {
		ALL, SAMPLE, LIST
	}

	public static final int MAX_LIST = 50_000;

	/**
	 * The record IDs of the selection, in the order of {@code served}.
	 *
	 * @param served   every record of the served split, in numeric order
	 * @param problems where problems are added
	 */
	List<String> resolve(List<String> served, List<String> problems) {
		if (mode == null) {
			problems.add("records.mode: must be ALL, SAMPLE or LIST");
			return List.of();
		}
		return switch (mode) {
			case ALL -> served;
			case SAMPLE -> {
				if (sampleSize == null || sampleSize < 1 || sampleSize > served.size()) {
					problems.add("records.sampleSize: must be between 1 and " + served.size());
					yield List.of();
				}
				// A fixed-seed shuffle; the chosen records are then kept in numeric order.
				List<Integer> positions = new ArrayList<>();
				for (int i = 0; i < served.size(); i++) {
					positions.add(i);
				}
				Collections.shuffle(positions, new Random(seed == null ? 0 : seed));
				yield positions.subList(0, sampleSize).stream().sorted().map(served::get).toList();
			}
			case LIST -> {
				if (recordIds == null || recordIds.isEmpty() || recordIds.size() > MAX_LIST) {
					problems.add("records.recordIds: must list between 1 and " + MAX_LIST + " records");
					yield List.of();
				}
				LinkedHashSet<String> unique = new LinkedHashSet<>(recordIds);
				if (unique.size() != recordIds.size()) {
					problems.add("records.recordIds: contains duplicates");
				}
				Set<String> available = new HashSet<>(served);
				List<String> unknown = unique.stream().filter(id -> !available.contains(id)).limit(10).toList();
				if (!unknown.isEmpty()) {
					problems.add("records.recordIds: not in the served split: " + unknown);
				}
				yield served.stream().filter(unique::contains).toList();
			}
		};
	}

}
