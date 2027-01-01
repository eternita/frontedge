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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import org.frontcache.FCConfig;
import org.frontcache.bots.BotClassifier;
import org.frontcache.core.ClientIpResolver;
import org.frontcache.core.EdgeToken;
import org.frontcache.core.EvidenceCookies;
import org.frontcache.core.TlsFingerprint;
import org.frontcache.guard.GuardClockAccess;
import org.frontcache.guard.LiveListsAccess;
import org.frontcache.guard.ratelimit.GuardPaceRegistry;
import org.frontcache.guard.ratelimit.GuardRateLimiterRegistry;
import org.junit.rules.TemporaryFolder;

/**
 * A home for the lab's tests and the config check's, and the process-wide state a command would leave behind put back: the command has a JVM of
 * its own, its tests share one.
 */
public final class LabTestHome extends TemporaryFolder {

	static final String CHROME = "t13d1516h2_8daaf6152771_02713d6af862";

	private final Map<String, String> previous = new HashMap<>();
	private String previousHome;
	public File home;

	@Override
	protected void before() throws Throwable {
		super.before();
		FCConfig.getProperty(EdgeToken.EDGE_TOKEN_PROPERTY, ""); // its properties are read once, from the home before this one
		previousHome = System.getProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY);
		home = newFolder("home");
		conf("frontcache.properties", "");
		conf("bots.conf", "@type customer like guest\n@type bot-whitelisted like bot\ngooglebot | ua-contains:googlebot | bot-whitelisted\n");
		conf("office.txt", "192.0.2.0/24\n");
		conf("ja4-tools.txt", "t13*\n");
		conf("lists/banned.txt", "203.0.113.7\n");
		set(EvidenceCookies.SECRET_PROPERTY, "rule-lab-test-secret-of-32-characters-or-more");
		set(EdgeToken.EDGE_TOKEN_PROPERTY, "rule-lab-test-edge-token");
		set("front-cache.default-domain", "");
		set(GuardRateLimiterRegistry.SLOTS_PROPERTY, "1024");
		set(GuardPaceRegistry.SLOTS_PROPERTY, "1024");
		System.setProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY, home.getAbsolutePath());
		BotClassifier.reload();
		LiveListsAccess.clear();
		GuardClockAccess.reset();
	}

	@Override
	protected void after() {
		GuardClockAccess.reset();
		GuardRateLimiterRegistry.reset();
		GuardPaceRegistry.reset();
		previous.forEach(FCConfig::setProperty);
		if (null == previousHome)
			System.clearProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY);
		else
			System.setProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY, previousHome);
		BotClassifier.reload();
		LiveListsAccess.clear();
		TlsFingerprint.install(null);
		ClientIpResolver.install(null);
		super.after();
	}

	public void set(String property, String value) {
		previous.putIfAbsent(property, FCConfig.getProperty(property, ""));
		FCConfig.setProperty(property, value);
	}

	public File conf(String name, String content) throws IOException {
		return write(new File(home, "conf/" + name), content);
	}

	File write(File file, String content) throws IOException {
		file.getParentFile().mkdirs();
		Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
		return file;
	}
}
