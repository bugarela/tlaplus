package tlc2.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Runs each job in a JVM of its own, since the checker ends the process that it runs in. */
public class CheckerStandardTest {

	private static final String MODULE = "---- MODULE M ----\nEXTENDS Integers, Sequences, TLC\nVARIABLE x\n%s\n====\n";

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Process start(final String definitions, final String config, final String request) throws Exception {
		final Path job = folder.getRoot().toPath();
		final Path manifest = folder.newFolder("install").toPath().resolve("tla-checker.toml");
		Files.writeString(manifest, "name = \"tlc\"\nversion = \"1\"\ncapabilities = [\"invariant\", \"temporal\"]\n");
		Files.writeString(job.resolve("M.tla"), String.format(MODULE, definitions));
		Files.writeString(job.resolve("M.cfg"), config);
		Files.writeString(job.resolve("request.json"), request);
		return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
				System.getProperty("java.class.path"), CheckerStandard.class.getName(), manifest.toString(), "check",
				job.toString()).redirectErrorStream(true).redirectOutput(job.resolve("out").toFile()).start();
	}

	private JsonObject read(final String file) throws Exception {
		return JsonParser.parseString(Files.readString(folder.getRoot().toPath().resolve(file))).getAsJsonObject();
	}

	private JsonObject check(final String definitions, final String config) throws Exception {
		assertEquals(0, start(definitions, config, "{\"protocol\": \"0.1\", \"module\": \"M\"}").waitFor());
		assertFalse(Files.exists(folder.getRoot().toPath().resolve(".tlc")));
		return read("result.json");
	}

	@Test
	public void namesEveryViolatedPropertyAndClosesTheLasso() throws Exception {
		final JsonObject result = check(
				"Init == x = 0\nNext == x' = (x + 1) % 3\nSpec == Init /\\ [][Next]_x /\\ WF_x(Next)\nP == <>(x = 5)\nQ == <>(x = 6)",
				"SPECIFICATION Spec\nPROPERTIES P Q\n");
		final JsonArray violations = result.getAsJsonArray("violations");
		assertEquals(2, violations.size());
		assertEquals("P", violations.get(0).getAsJsonObject().get("name").getAsString());
		assertEquals("Q", violations.get(1).getAsJsonObject().get("name").getAsString());
		final JsonObject trace = read("traces/violation2.itf.json");
		assertEquals(3, trace.getAsJsonArray("states").size());
		assertEquals(0, trace.get("loop").getAsInt());
	}

	@Test
	public void namesAPropertyByTheConfigurationFileWhenOnePartOfItFails() throws Exception {
		final JsonObject violation = check(
				"Init == x = 0\nNext == x' = x + 1\nSmall == x < 2\nP == x = 0 /\\ []Small\nSpec == Init /\\ [][Next]_x",
				"SPECIFICATION Spec\nPROPERTY P\n").getAsJsonArray("violations").get(0).getAsJsonObject();
		assertEquals("invariant", violation.get("kind").getAsString());
		assertEquals("P", violation.get("name").getAsString());
	}

	@Test
	public void writesValuesByTheirShape() throws Exception {
		check("Init == x = <<{1}, [n \\in 0..1 |-> n], \"a\" :> 2, [n \\in 1..2 |-> TRUE], SUBSET (1..18)>>\n"
				+ "Next == UNCHANGED x\nInv == Len(x) = 1", "INIT Init\nNEXT Next\nINVARIANT Inv\n");
		assertEquals(
				"[{\"#set\":[{\"#bigint\":\"1\"}]},"
						+ "{\"#map\":[[{\"#bigint\":\"0\"},{\"#bigint\":\"0\"}],[{\"#bigint\":\"1\"},{\"#bigint\":\"1\"}]]},"
						+ "{\"a\":{\"#bigint\":\"2\"}},[true,true],{\"#unserializable\":\"SUBSET (1..18)\"}]",
				read("traces/violation1.itf.json").getAsJsonArray("states").get(0).getAsJsonObject().get("x").toString());
	}

	@Test
	public void writesTheFieldsOfAnAlias() throws Exception {
		check("Init == x = 0\nNext == x' = x + 1\nInv == x < 1\nAl == [double |-> 2 * x]",
				"INIT Init\nNEXT Next\nINVARIANT Inv\nALIAS Al\n");
		final JsonObject trace = read("traces/violation1.itf.json");
		assertEquals("[\"double\"]", trace.get("vars").toString());
		assertEquals("{\"#bigint\":\"2\"}",
				trace.getAsJsonArray("states").get(1).getAsJsonObject().get("double").toString());
	}

	@Test
	public void answersUnknownWhenItIsStopped() throws Exception {
		final Process process = start("Init == x = 0\nNext == x' = x + 1", "INIT Init\nNEXT Next\n",
				"{\"protocol\": \"0.1\", \"module\": \"M\", \"timeLimit\": 100}");
		final Path out = folder.getRoot().toPath().resolve("out");
		while (process.isAlive() && !Files.readString(out).contains("Finished computing initial states")) {
			Thread.sleep(50);
		}
		process.destroy();
		assertTrue(process.waitFor(5, TimeUnit.SECONDS));
		assertEquals("unknown", read("result.json").get("status").getAsString());
		assertEquals("interrupted", read("result.json").get("reason").getAsString());
	}
}
