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

import java.util.concurrent.atomic.AtomicBoolean;

import org.frontcache.guard.RulesCheck;
import org.frontcache.license.BuildInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What {@code validate-config} does: {@link ConfigWriteAction#check}, which is what {@code set-config} decides by, and
 * nothing after it. As that class, with no HttpServletRequest in sight.
 *
 * <p>It is a read that compiles and runs regular expressions the caller chose, so it is bounded where other reads are not:
 * a keyed node only, one at a time, and a slow one is said in the log.
 */
public final class ConfigCheckAction {

	private static final Logger logger = LoggerFactory.getLogger(ConfigCheckAction.class);

	private static final long SLOW_MILLIS = 5_000;

	private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

	private ConfigCheckAction() {
	}

	/**
	 * @param keyed   whether this node has a management key: the scope the call needs was asked before
	 * @param keyName whose call it is, for the log
	 */
	public static ValidateConfigActionResponse perform(String fileId, String content, boolean keyed, String keyName) {
		ValidateConfigActionResponse aResponse = new ValidateConfigActionResponse();
		aResponse.setRelease(BuildInfo.current().getVersion());

		if (!keyed)
			return aResponse.noVerdict("checking a config requires a configured front-cache.api-key on this node - an un-keyed node"
					+ " is readable, and a check runs the regular expressions it is sent");

		ConfigWriteAction.Target target = ConfigWriteAction.target(fileId);
		if (null == target)
			return aResponse.noVerdict(ConfigWriteAction.UNKNOWN_FILE);
		aResponse.setFile(target.fileName());
		if (null == content)
			return aResponse.noVerdict(ConfigWriteAction.NO_CONTENT);
		if (ConfigFile.GUARD_RULES == target.file() && null == ConfigFileCheck.engine())
			return aResponse.noVerdict("this node has no engine yet, so nothing here can read guard rules");

		if (!RUNNING.compareAndSet(false, true))
			return aResponse.noVerdict("a check is already running on this node - ask again");
		long started = System.nanoTime();
		try {
			ConfigWriteAction.Checked checked = ConfigWriteAction.check(target, content);
			RulesCheck found = checked.found();
			aResponse.setValid(found.errors().isEmpty());
			aResponse.setValidationErrors(found.errors());
			aResponse.setWarnings(found.warnings());
			aResponse.setNotChecked(found.notChecked());
			if (null != target.file() && ConfigFileCheck.hasRules(target.file()))
				aResponse.setRules(found.rules().size());
			aResponse.setWriteRefusal(ConfigWriteAction.writeRefusal(target.fileName()));
			return aResponse;
		} catch (RuntimeException | StackOverflowError e) {
			logger.error("validate-config could not check " + target.fileName(), e);
			return aResponse.noVerdict("the check failed: " + e.getClass().getSimpleName());
		} finally {
			RUNNING.set(false);
			long millis = (System.nanoTime() - started) / 1_000_000L;
			if (SLOW_MILLIS < millis)
				logger.warn("validate-config of " + target.fileName() + " took " + millis + " ms (key=" + keyName + ")");
		}
	}
}
