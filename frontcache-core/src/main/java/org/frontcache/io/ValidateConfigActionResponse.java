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
package org.frontcache.io;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What {@code validate-config} found. <b>{@code responseStatus} says whether there is a verdict, {@link #isValid} says what
 * it is</b>: {@code OK} with {@code valid: false} is a check that ran and found refused lines, {@code ERROR} is no check at
 * all (an un-keyed node, a check already running, no such file) and says nothing about the content.
 */
public class ValidateConfigActionResponse extends ActionResponse {

	/** The file's name on disk, e.g. {@code bots.conf} - not the logical id the caller sent. */
	private String file;

	/** False until a check said otherwise: a ping parses into any response as an {@code OK}, and must not read as valid. */
	private boolean valid = false;

	/** {@code set-config}'s list for the same content. */
	private List<String> validationErrors = new ArrayList<String>();

	/** What loading this content would log - not what a write would say, which is {@code set-config}'s own. */
	private List<String> warnings = new ArrayList<String>();

	/** What the check could not know. */
	private List<String> notChecked = new ArrayList<String>();

	/** How many lines parsed; absent for a file that holds no rules. */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Integer rules;

	/** Of the node that checked: another release reads another grammar. */
	private String release;

	/** Why {@code set-config} would refuse any content on this node; null when it would not. */
	private String writeRefusal;

	public ValidateConfigActionResponse() { // for JSON mapper
		setAction(FrontcacheAction.VALIDATE_CONFIG);
		setResponseStatus(RESPONSE_STATUS_OK);
	}

	/** There is no verdict. */
	public ValidateConfigActionResponse noVerdict(String reason)
	{
		setResponseStatus(RESPONSE_STATUS_ERROR);
		setErrorDescription(reason);
		this.valid = false;
		return this;
	}

	public String getFile() {
		return file;
	}

	public void setFile(String file) {
		this.file = file;
	}

	public boolean isValid() {
		return valid;
	}

	public void setValid(boolean valid) {
		this.valid = valid;
	}

	public List<String> getValidationErrors() {
		return validationErrors;
	}

	public void setValidationErrors(List<String> validationErrors) {
		this.validationErrors = (null == validationErrors) ? new ArrayList<String>() : validationErrors;
	}

	public List<String> getWarnings() {
		return warnings;
	}

	public void setWarnings(List<String> warnings) {
		this.warnings = (null == warnings) ? new ArrayList<String>() : warnings;
	}

	public List<String> getNotChecked() {
		return notChecked;
	}

	public void setNotChecked(List<String> notChecked) {
		this.notChecked = (null == notChecked) ? new ArrayList<String>() : notChecked;
	}

	public Integer getRules() {
		return rules;
	}

	public void setRules(Integer rules) {
		this.rules = rules;
	}

	public String getRelease() {
		return release;
	}

	public void setRelease(String release) {
		this.release = release;
	}

	public String getWriteRefusal() {
		return writeRefusal;
	}

	public void setWriteRefusal(String writeRefusal) {
		this.writeRefusal = writeRefusal;
	}

}
