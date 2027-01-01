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
package org.frontedge.mcp.config;

import java.util.List;

import org.frontcache.bots.VisitorTypes;
import org.frontcache.guard.GuardRule;
import org.frontcache.guard.RulesCheck;
import org.frontcache.io.ConfigFile;
import org.frontcache.io.ConfigFileCheck;
import org.frontcache.io.ConfigFileStore;

/**
 * A candidate config file read by the core's own check ({@link ConfigFileCheck#withoutHome}), in a JVM that runs no node.
 * What a node would refuse for the line itself is an error; what depends on the node - its secrets, its files, its plugins -
 * cannot be known here, and is said in {@link #notChecked}: a check that stays silent about it reads as "valid".
 *
 * @param errors     one message per line the parser refuses, {@code line N: ...}
 * @param warnings   what a node would log while loading it
 * @param notChecked what only a node can tell
 * @param rules      the lines that parsed, in file order - for {@code guard-rules} and {@code bots}
 */
public record ConfigCheck(List<String> errors, List<String> warnings, List<String> notChecked, List<Rule> rules) {

	/**
	 * One rule.
	 *
	 * @param line    as written
	 * @param meaning what it does, however it is spaced
	 * @param guard   the parsed rule; null for one of {@code bots.conf}
	 */
	record Rule(String name, String line, String meaning, GuardRule guard) {
	}

	/**
	 * @param types the visitor types the edge's {@code bots.conf} declares; null when no edge was asked, and a type a
	 *              guard rule names is then taken as declared, and said to be
	 */
	public static ConfigCheck of(ConfigFile file, String content, VisitorTypes types) {
		RulesCheck check = ConfigFileCheck.withoutHome(types).check(file, ConfigFileStore.normalize(content));
		return new ConfigCheck(check.errors(), check.warnings(), check.notChecked(), check.rules().stream()
				.map(rule -> new Rule(rule.name(), rule.text(), rule.meaning(), rule.guard())).toList());
	}

	/** The types a {@code bots.conf} declares; a line the node would skip is skipped. */
	public static VisitorTypes typesOf(String bots) {
		return ConfigFileCheck.typesOf(bots);
	}
}
