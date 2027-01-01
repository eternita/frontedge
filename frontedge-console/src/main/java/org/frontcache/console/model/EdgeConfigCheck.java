/*
 * Copyright 2018 Eternita
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.frontcache.console.model;

import java.util.List;

import org.frontcache.io.ActionResponse;
import org.frontcache.io.ValidateConfigActionResponse;

/**
 * What one edge said of a config file it was asked to check, as the editor's script reads it.
 *
 * @param refusal why there is no verdict - the edge did not answer, is too old, would not check; null when there is one.
 *                <b>Read before {@code valid}</b>, which is false then and says nothing about the file
 */
public record EdgeConfigCheck(String edge, String file, String refusal, boolean valid, List<String> errors,
		List<String> warnings, List<String> notChecked, String release, String writeRefusal) {

	public static EdgeConfigCheck none(String edge, String file, String refusal) {
		return new EdgeConfigCheck(edge, file, refusal, false, List.of(), List.of(), List.of(), null, null);
	}

	public static EdgeConfigCheck of(String edge, String file, ValidateConfigActionResponse answer) {
		if (!ActionResponse.RESPONSE_STATUS_OK.equals(answer.getResponseStatus()))
			return none(edge, file, answer.getErrorDescription());
		return new EdgeConfigCheck(edge, file, null, answer.isValid(), answer.getValidationErrors(), answer.getWarnings(),
				answer.getNotChecked(), answer.getRelease(), answer.getWriteRefusal());
	}
}
