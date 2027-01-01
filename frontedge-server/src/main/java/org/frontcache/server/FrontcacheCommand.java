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
package org.frontcache.server;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * {@code bin/frontcache <subcommand>}: runs a command of frontcache-core with the class path the server would have. The
 * core is in the war's {@code WEB-INF/lib}, which no {@code java -cp} reaches inside the archive, so - as Jetty does at
 * start - the libraries are unpacked to a temporary directory, which is deleted when the command ends. Nothing is
 * started: no Jetty, no engine, no plugin (a Pro bundle's jars are on that class path and stay jars).
 *
 * <p>System property {@code frontcache.jetty.webapp} - the war, or the exploded webapp - as the server reads it.
 */
public final class FrontcacheCommand {

	private static final String LIBRARIES = "WEB-INF/lib/";
	private static final String CLI = "org.frontcache.cli.FrontcacheCli";

	private FrontcacheCommand() {
	}

	public static void main(String[] args) throws Exception {
		System.exit(run(new File(System.getProperty("frontcache.jetty.webapp")), args));
	}

	/** @return the command's exit status */
	static int run(File webapp, String[] args) throws Exception {
		Path unpacked = webapp.isDirectory() ? null : Files.createTempDirectory("frontcache-command-");
		// killed while it runs (a long log, ^C), it still leaves nothing behind
		Thread cleanUp = new Thread(() -> delete(unpacked));
		if (null != unpacked)
			Runtime.getRuntime().addShutdownHook(cleanUp);

		ClassLoader previous = Thread.currentThread().getContextClassLoader();
		// the platform's loader, not this one: what the launcher brings (Jetty, its slf4j) is not the war's
		try (URLClassLoader loader = new URLClassLoader(classPath(webapp, unpacked), ClassLoader.getPlatformClassLoader())) {
			Thread.currentThread().setContextClassLoader(loader);
			return (Integer) loader.loadClass(CLI).getMethod("run", String[].class).invoke(null, (Object) args);
		} catch (InvocationTargetException e) {
			if (e.getCause() instanceof Exception cause)
				throw cause;
			throw e;
		} finally {
			Thread.currentThread().setContextClassLoader(previous);
			delete(unpacked);
		}
	}

	private static URL[] classPath(File webapp, Path unpacked) throws IOException {
		List<URL> classPath = new ArrayList<>();
		if (null == unpacked) {
			File[] jars = new File(webapp, LIBRARIES).listFiles((dir, name) -> name.endsWith(".jar"));
			if (null != jars)
				for (File jar : jars)
					classPath.add(jar.toURI().toURL());
		} else
			classPath.addAll(unpack(webapp, unpacked));
		// the container's, in the server: the core's request classes name it
		classPath.add(jakarta.servlet.Servlet.class.getProtectionDomain().getCodeSource().getLocation());
		return classPath.toArray(new URL[0]);
	}

	private static List<URL> unpack(File war, Path to) throws IOException {
		List<URL> jars = new ArrayList<>();
		try (ZipFile zip = new ZipFile(war)) {
			for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
				ZipEntry entry = entries.nextElement();
				String name = entry.getName();
				// a plain file name: nothing an archive says is a path to write to
				String file = name.startsWith(LIBRARIES) ? name.substring(LIBRARIES.length()) : "";
				if (!file.endsWith(".jar") || -1 < file.indexOf('/') || -1 < file.indexOf('\\'))
					continue;
				Path jar = to.resolve(file);
				try (InputStream in = zip.getInputStream(entry)) {
					Files.copy(in, jar);
				}
				jars.add(jar.toUri().toURL());
			}
		}
		if (jars.isEmpty())
			throw new IOException(war + " holds no " + LIBRARIES + "*.jar");
		return jars;
	}

	private static void delete(Path directory) {
		if (null == directory || !Files.exists(directory))
			return;
		try (Stream<Path> paths = Files.walk(directory)) {
			paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		} catch (IOException e) {
			System.err.println("left behind: " + directory);
		}
	}
}
