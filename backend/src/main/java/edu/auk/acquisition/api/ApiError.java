package edu.auk.acquisition.api;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Error body of every failed request.
 *
 * @param details individual problems, for errors that can have several (for example every invalid
 *                value of a new scenario); omitted otherwise
 */
public record ApiError(String error, String message, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> details) {

	public ApiError(String error, String message) {
		this(error, message, null);
	}

}
