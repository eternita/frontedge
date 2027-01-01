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
package org.frontcache.guard.lab;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.frontcache.FCConfig;
import org.frontcache.bots.BotClassifier;
import org.frontcache.core.EvidenceCookies;
import org.frontcache.guard.GuardHold;
import org.frontcache.guard.ratelimit.GuardRateLimiterRegistry;

/**
 * The node whose rules are tried: its {@code conf/} - which decides how a candidate parses (the edge token, the cookie
 * secret, {@code bots.conf}'s {@code @type}s, the {@code @file}s and {@code @pages/}) - read, never written.
 */
final class LabHome {

	private static final int DEFAULT_MAX_URI_LENGTH = 4096; // FrontCacheEngine's

	private final File directory;

	private LabHome(File directory) {
		this.directory = directory;
	}

	/**
	 * Makes {@code directory} the home of this JVM. Before anything reads {@link FCConfig}, whose properties are read once.
	 *
	 * @throws LabException when it has no {@code conf/frontcache.properties} - the class path's or another home's would be
	 *                      read instead, silently
	 */
	static LabHome use(File directory) {
		if (!new File(directory, "conf/frontcache.properties").isFile())
			throw new LabException("no conf/frontcache.properties under " + directory + " - --home is a FRONTCACHE_HOME, or a copy"
					+ " of one's conf/");
		System.setProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY, directory.getAbsolutePath());
		// before the rules parse, as the engine does: client-type: is checked against its @type declarations
		BotClassifier.getInstance();
		return new LabHome(directory);
	}

	File directory() {
		return directory;
	}

	String publicHost() {
		String domain = FCConfig.getProperty("front-cache.default-domain", FCConfig.DEFAULT_DOMAIN).trim();
		return (domain.isEmpty() || FCConfig.DEFAULT_DOMAIN.equals(domain)) ? null : domain;
	}

	String publicScheme() {
		String scheme = FCConfig.getProperty("front-cache.public-scheme", "").trim().toLowerCase(java.util.Locale.ROOT);
		return ("http".equals(scheme) || "https".equals(scheme)) ? scheme : null;
	}

	String httpPort() {
		return FCConfig.getProperty("front-cache.http-port", "80");
	}

	String httpsPort() {
		return FCConfig.getProperty("front-cache.https-port", "443");
	}

	int maxUriLength() {
		try {
			return Integer.parseInt(FCConfig.getProperty("front-cache.max-request-uri-length",
					Integer.toString(DEFAULT_MAX_URI_LENGTH)).trim());
		} catch (NumberFormatException e) {
			return DEFAULT_MAX_URI_LENGTH;
		}
	}

	boolean signsPasses() {
		return EvidenceCookies.isConfigured();
	}

	/** The switches of this home that make a node act otherwise than its rules file says. */
	List<String> switches() {
		List<String> off = new ArrayList<>();
		if (isOff("front-cache.guard-rules.enabled"))
			off.add("front-cache.guard-rules.enabled=false - this node runs no rules file; the candidate was replayed all the same");
		if (isOff(GuardRateLimiterRegistry.ENABLED_PROPERTY))
			off.add(GuardRateLimiterRegistry.ENABLED_PROPERTY + "=false - no rate: predicate matches on this node, nor here");
		if (isOff(GuardHold.ENABLED_PROPERTY))
			off.add(GuardHold.ENABLED_PROPERTY + "=false - this node holds nothing; no pace: acts, and a delay: here is what it would be");
		return off;
	}

	private static boolean isOff(String property) {
		return !Boolean.parseBoolean(FCConfig.getProperty(property, "true"));
	}
}
