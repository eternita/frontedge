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
package org.frontcache.plugin.host;

import java.io.File;

import org.frontcache.FCConfig;
import org.frontcache.cache.CacheManager;
import org.frontcache.cache.CacheProcessor;
import org.frontcache.core.EvidenceCookies;
import org.frontcache.license.BuildInfo;
import org.frontcache.plugin.PluginKind;
import org.frontcache.plugin.PluginManifest;
import org.frontcache.plugin.serve.EvidenceSigner;
import org.frontcache.warmer.WarmRequest;

/** The engine's {@link BundledPluginContext}: each answer is read when asked, so a plugin never holds a stale one. */
final class CorePluginContext implements BundledPluginContext {

	private final PluginManifest manifest;
	private final String publicDomain;
	private final PluginScheduler scheduler;

	/** @param publicDomain {@code FrontCacheEngine.getPublicDomain()} - null when unset */
	CorePluginContext(PluginManifest manifest, String publicDomain) {
		this(manifest, publicDomain, null);
	}

	/**
	 * @param publicDomain {@code FrontCacheEngine.getPublicDomain()} - null when unset
	 * @param scheduler    this start's scheduler; null for none
	 */
	CorePluginContext(PluginManifest manifest, String publicDomain, PluginScheduler scheduler) {
		this.manifest = manifest;
		this.publicDomain = publicDomain;
		this.scheduler = scheduler;
	}

	@Override
	public PluginManifest manifest() {
		return manifest;
	}

	@Override
	public String publicDomain() {
		return publicDomain;
	}

	@Override
	public String nodeId() {
		return FCConfig.getProperty(FCConfig.FRONTCACHE_ID_KEY);
	}

	@Override
	public String coreVersion() {
		return BuildInfo.current().getVersion();
	}

	@Override
	public File frontcacheHome() {
		String home = System.getProperty(FCConfig.FRONT_CACHE_HOME_SYSTEM_KEY);
		return (null == home || home.isBlank()) ? null : new File(home);
	}

	@Override
	public File dataDirectory() {
		File home = frontcacheHome();
		if (null == home)
			return null;
		File dir = new File(home, "plugins/" + manifest.id() + "/data");
		return (dir.isDirectory() || dir.mkdirs()) ? dir : null;
	}

	@Override
	public String hashClientKey(String clientKey) {
		return ClientKeyHash.of(clientKey);
	}

	@Override
	public EvidenceSigner evidenceSigner() {
		if (!manifest.declares(PluginKind.SERVE) || manifest.cookies().isEmpty() || !EvidenceCookies.isConfigured())
			return null;
		return new CoreEvidenceSigner(manifest);
	}

	@Override
	public java.util.concurrent.ScheduledExecutorService scheduler() {
		return scheduler;
	}

	@Override
	public int writeList(String name, java.util.List<String> lines) throws java.io.IOException {
		if (!manifest.declares(PluginKind.MANAGE))
			throw new UnsupportedOperationException("plugin '" + manifest.id() + "' does not declare kind 'manage' - writing"
					+ " a list the core decides on is a manage plugin's");
		return PluginLists.write(manifest.id(), name, lines);
	}

	@Override
	public void reportHealth(String reason) {
		PluginHealth.reported(manifest.id(), reason);
	}

	@Override
	public String property(String key) {
		return FCConfig.getProperty(key);
	}

	@Override
	public CacheProcessor existingCacheProcessor() {
		return CacheManager.existingInstance();
	}

	@Override
	public String warmRequestToken() {
		return WarmRequest.token();
	}
}
