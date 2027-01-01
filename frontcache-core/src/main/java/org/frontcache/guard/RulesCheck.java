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
package org.frontcache.guard;

import java.util.List;

/**
 * What a check of a candidate {@code guard-rules.conf} or {@code bots.conf} found. Three lists, never two: an empty
 * {@link #notChecked} is a claim, and a check that cannot make it says so.
 *
 * @param errors     what a node refuses, {@code line N: ...}, in file order
 * @param warnings   it would load, and the load would say this in the log
 * @param notChecked what this check could not know
 * @param rules      the lines that parsed, in file order
 */
public record RulesCheck(List<String> errors, List<String> warnings, List<String> notChecked, List<Line> rules) {

	/** Where a file is checked - what is known there beside the file. */
	public enum Place {
		/** On a running node: its properties, lists, pages, plugins and types. */
		NODE,
		/** With a node's {@code conf/} and no node: no plugin runs, the rest is known. */
		HOME,
		/** With neither. */
		NOWHERE
	}

	/**
	 * One line that parsed.
	 *
	 * @param number  its number in the file, from 1
	 * @param text    as written
	 * @param meaning what it does, however it is spaced
	 * @param guard   the parsed rule; null for a line of {@code bots.conf}
	 */
	public record Line(int number, String name, String text, String meaning, GuardRule guard) {
	}
}
