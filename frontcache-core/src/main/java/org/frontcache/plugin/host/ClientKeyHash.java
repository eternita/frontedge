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

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A client key as something else may see it ({@code PluginContext.hashClientKey}, {@code guard-replay --hash-addresses}):
 * 128 bits of HMAC-SHA256, hex. The key is this process's own, in memory only, so a hash tells two clients apart within
 * one run and says nothing outside it.
 */
public final class ClientKeyHash {

	private static final byte[] SECRET = new byte[32];
	static {
		new SecureRandom().nextBytes(SECRET);
	}

	private static final ThreadLocal<Mac> HMAC = ThreadLocal.withInitial(() -> {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
			return mac;
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("HmacSHA256 is not available", e);
		}
	});

	private ClientKeyHash() {
	}

	/** @return the hash, or null for null */
	public static String of(String clientKey) {
		if (null == clientKey)
			return null;
		byte[] mac = HMAC.get().doFinal(clientKey.getBytes(StandardCharsets.UTF_8));
		return HexFormat.of().formatHex(mac, 0, 16);
	}
}
