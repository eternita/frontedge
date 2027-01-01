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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** {@code bin/frontcache <subcommand>}: a class of the war's own libraries run, and nothing left behind. */
public class FrontcacheCommandTest {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	/** A war whose one library holds the CLI the launcher looks for. */
	private File war(boolean withLibrary) throws IOException {
		File war = folder.newFile();
		try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(war))) {
			zip.putNextEntry(new ZipEntry("WEB-INF/web.xml"));
			if (withLibrary) {
				zip.putNextEntry(new ZipEntry("WEB-INF/lib/../../escaped.jar"));
				zip.putNextEntry(new ZipEntry("WEB-INF/lib/cli.jar"));
				ByteArrayOutputStream jar = new ByteArrayOutputStream();
				try (ZipOutputStream inner = new ZipOutputStream(jar)) {
					String name = "org/frontcache/cli/FrontcacheCli.class";
					inner.putNextEntry(new ZipEntry(name));
					try (InputStream in = getClass().getClassLoader().getResourceAsStream(name)) {
						inner.write(in.readAllBytes());
					}
				}
				zip.write(jar.toByteArray());
			}
		}
		return war;
	}

	private static long leftBehind() {
		String[] names = new File(System.getProperty("java.io.tmpdir")).list((dir, name) -> name.startsWith("frontcache-command-"));
		return (null == names) ? 0 : names.length;
	}

	@Test
	public void aCommandRunsFromTheWarsLibrariesAndItsStatusComesBack() throws Exception {
		long before = leftBehind();
		// 'help' touches the CLI class alone; an unknown command, LabCommands - which this war's one library lacks
		assertEquals(0, FrontcacheCommand.run(war(true), new String[] { "help" }));
		assertEquals(before, leftBehind());
	}

	@Test
	public void aWarWithNoLibrariesIsSaid() throws Exception {
		long before = leftBehind();
		IOException said = assertThrows(IOException.class, () -> FrontcacheCommand.run(war(false), new String[] { "help" }));
		assertTrue(said.getMessage(), said.getMessage().contains("WEB-INF/lib"));
		assertEquals(before, leftBehind());
	}
}
