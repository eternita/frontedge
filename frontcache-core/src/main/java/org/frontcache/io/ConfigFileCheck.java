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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.frontcache.FCConfig;
import org.frontcache.FrontCacheEngine;
import org.frontcache.bots.BotClassifier;
import org.frontcache.bots.VisitorTypes;
import org.frontcache.core.EdgeToken;
import org.frontcache.core.EvidenceCookies;
import org.frontcache.core.TlsFingerprint;
import org.frontcache.guard.GuardConfigException;
import org.frontcache.guard.GuardRule;
import org.frontcache.guard.GuardRulesCheck;
import org.frontcache.guard.RulesCheck;
import org.frontcache.guard.RulesCheck.Place;

/**
 * One of the five config files checked and not written: on a node, with a node's {@code conf/} and no node, or with
 * neither. Three places, one line loop per file - what differs is what can be asked there, and a check says what it could
 * not ({@link RulesCheck#notChecked}).
 */
public final class ConfigFileCheck {

	private static final String PLACEHOLDER = "a-placeholder-of-the-config-check-sent-nowhere";

	private final Place place;
	private final VisitorTypes types;

	private ConfigFileCheck(Place place, VisitorTypes types) {
		this.place = place;
		this.types = types;
	}

	/** As this node would load it. <b>With no engine guard rules cannot be checked</b>, which the caller asks first. */
	public static ConfigFileCheck onNode() {
		return new ConfigFileCheck(Place.NODE, null);
	}

	/**
	 * As the node whose home this is would load it. Makes it this JVM's home, so before anything reads {@link FCConfig},
	 * whose properties are read once.
	 *
	 * @throws IllegalArgumentException when it has no {@code conf/frontcache.properties}: the class path's would be read
	 *                                  instead, silently
	 */
	public static ConfigFileCheck withHome(File home) {
		refuseBesideAnEngine();
		if (!new File(home, "conf/frontcache.properties").isFile())
			throw new IllegalArgumentException("no conf/frontcache.properties under " + home + " - a home is a FRONTCACHE_HOME, or"
					+ " a copy of one's conf/");
		System.setProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY, home.getAbsolutePath());
		// before the rules, as the engine does: client-type: is checked against its @type declarations
		BotClassifier.getInstance();
		return new ConfigFileCheck(Place.HOME, null);
	}

	/**
	 * The file's lines alone. Gives this JVM placeholders for a node's secrets, without which the parser refuses
	 * {@code cookie-hmac:} and {@code edge-token} whatever the node has.
	 *
	 * @param types what the {@code bots.conf} beside the guard rules declares; null - not known
	 */
	public static ConfigFileCheck withoutHome(VisitorTypes types) {
		refuseBesideAnEngine();
		FCConfig.setProperty(EvidenceCookies.SECRET_PROPERTY, PLACEHOLDER);
		FCConfig.setProperty(EdgeToken.EDGE_TOKEN_PROPERTY, PLACEHOLDER);
		// a FRONTCACHE_HOME in the environment is another node's: its header must not decide this file
		FCConfig.setProperty(TlsFingerprint.HEADER_PROPERTY, "");
		return new ConfigFileCheck(Place.NOWHERE, types);
	}

	private static void refuseBesideAnEngine() {
		if (null != FrontCacheEngine.existingInstance())
			throw new IllegalStateException("a Frontcache engine runs in this JVM");
	}

	/** @param content the whole file, {@link ConfigFileStore#normalize normalized} */
	public RulesCheck check(ConfigFile file, String content) {
		return switch (file) {
		case GUARD_RULES -> guardRules(content);
		case BOTS -> bots(content);
		// no load says anything at WARN of these that is known before it is applied
		case RESILIENCE, DYNAMIC_URLS, FALLBACKS -> found(ConfigFileValidator.validate(file, content));
		};
	}

	static RulesCheck found(List<String> errors) {
		return new RulesCheck(List.copyOf(errors), List.of(), List.of(), List.of());
	}

	/** Whether {@link RulesCheck#rules} counts something for this file. */
	static boolean hasRules(ConfigFile file) {
		return ConfigFile.GUARD_RULES == file || ConfigFile.BOTS == file;
	}

	private RulesCheck guardRules(String content) {
		return switch (place) {
		case NODE -> null == engine() ? found(List.of()) : engine().getGuardRuleEngine().check(content);
		case HOME -> GuardRulesCheck.withHome(content);
		case NOWHERE -> GuardRulesCheck.withoutHome(content, types);
		};
	}

	/** @return the engine whose guard rules run here, or null */
	static FrontCacheEngine engine() {
		FrontCacheEngine engine = FrontCacheEngine.existingInstance();
		return (null == engine || null == engine.getGuardRuleEngine()) ? null : engine;
	}

	private RulesCheck bots(String content) {
		RulesCheck check = BotClassifier.check(content, place);
		Set<String> undeclared = new TreeSet<>(GuardRulesCheck.typesNamed(guardRulesBeside()));
		undeclared.removeAll(typesOf(content).declared().keySet());
		if (undeclared.isEmpty())
			return check;
		// the other file is not read again when this one is written: nothing would say so until its next load
		List<String> notChecked = new ArrayList<>(check.notChecked());
		for (String type : undeclared)
			notChecked.add("client-type:" + type + ": a guard rule names it and this file does not declare it - the next load of"
					+ " guard-rules.conf refuses that rule");
		return new RulesCheck(check.errors(), check.warnings(), List.copyOf(notChecked), check.rules());
	}

	private String[] guardRulesBeside() {
		if (Place.NODE == place && null != engine())
			return engine().getGuardRuleEngine().getRules().stream().map(GuardRule::getCondition).toArray(String[]::new);
		if (Place.HOME == place) {
			File file = FCConfig.getWritableConfigFile(ConfigFile.GUARD_RULES.getFileName());
			try {
				return ConfigFileStore.readOnDisk(file).split("\n");
			} catch (java.io.IOException e) {
				// its own check says so
			}
		}
		return new String[0];
	}

	/** The types a {@code bots.conf} declares; a line the node would skip is skipped. */
	public static VisitorTypes typesOf(String bots) {
		VisitorTypes.Builder types = VisitorTypes.builder();
		ConfigFileStore.normalize(bots).lines().map(String::trim).filter(VisitorTypes::isDeclaration).forEach(line -> {
			try {
				types.add(line);
			} catch (GuardConfigException e) {
				// skipped
			}
		});
		return types.build();
	}
}
