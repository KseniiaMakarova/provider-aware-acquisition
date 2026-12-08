package edu.auk.acquisition.api;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import edu.auk.acquisition.session.InitialInformationLoader;

/**
 * The records sessions can be started for, with their initial information only: the values every
 * session starts from. Provider groups, labels and demographic attributes are never listed. A
 * record has no risk score of its own; probabilities belong to sessions.
 */
@RestController
@RequestMapping("/api/v1/records")
class RecordController {

	private final InitialInformationLoader records;

	RecordController(InitialInformationLoader records) {
		this.records = records;
	}

	/** One page of records in numeric ID order; {@code search} keeps IDs that contain it. */
	@GetMapping
	RecordsResponse list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
			@RequestParam(required = false) String search) {
		Paging paging = Paging.of(page, size);
		List<String> ids = records.recordIds();
		if (search != null && !search.isBlank()) {
			String text = search.strip();
			ids = ids.stream().filter(id -> id.contains(text)).toList();
		}
		List<RecordView> views = ids.stream()
			.skip(paging.offset())
			.limit(paging.size())
			.map(id -> new RecordView(id, records.load(id).values()))
			.toList();
		return new RecordsResponse(records.split(), paging.page(), paging.size(), ids.size(), views);
	}

	/** @param split the served dataset split ({@code validation} during development) */
	record RecordsResponse(String split, int page, int size, int total, List<RecordView> records) {
	}

	/** @param initialFeatures the initial information only */
	record RecordView(String recordId, Map<String, Double> initialFeatures) {
	}

}
