package edu.auk.acquisition.api;

/**
 * Page and size of a list request: pages start at 0, sizes are 1 to 200.
 *
 * @throws InvalidPagingException for other values
 */
record Paging(int page, int size) {

	static final int MAX_SIZE = 200;

	static Paging of(int page, int size) {
		if (page < 0 || size < 1 || size > MAX_SIZE) {
			throw new InvalidPagingException("page must be 0 or more and size between 1 and " + MAX_SIZE);
		}
		return new Paging(page, size);
	}

	int offset() {
		return page * size;
	}

	static class InvalidPagingException extends RuntimeException {

		InvalidPagingException(String message) {
			super(message);
		}

	}

}
