package tlc2.tool;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import sun.misc.Signal;
import tla2sany.semantic.AssumeNode;
import tlc2.TLC;
import tlc2.TLCGlobals;
import tlc2.output.EC;
import tlc2.output.IMessagePrinterRecorder;
import tlc2.output.MP;
import tlc2.value.IValue;
import tlc2.value.impl.BoolValue;
import tlc2.value.impl.Enumerable;
import tlc2.value.impl.FcnRcdValue;
import tlc2.value.impl.IntValue;
import tlc2.value.impl.ModelValue;
import tlc2.value.impl.RecordValue;
import tlc2.value.impl.SetEnumValue;
import tlc2.value.impl.StringValue;
import tlc2.value.impl.TupleValue;
import tlc2.value.impl.Value;
import util.SimpleFilenameToStream;
import util.ToolIO;

/**
 * Checks a job folder as the TLA+ checker standard asks: it reads
 * <code>request.json</code>, runs TLC and writes <code>result.json</code>, with
 * each counterexample in ITF under <code>traces</code>.
 * <p>
 * The first argument is the manifest <code>tla-checker.toml</code>, and the
 * other two are the ones that a client appends: <code>check &lt;job-dir&gt;</code>.
 */
public class CheckerStandard implements IMessagePrinterRecorder {

	private static final String PROTOCOL = "0.1";

	/** The largest set that a trace lists element by element, when TLC holds the set unevaluated. */
	private static final int MAX_LAZY_SET = 100_000;

	private static final Pattern MESSAGE = Pattern
			.compile("\\A@!@!@STARTMSG \\d+:(\\d+) @!@!@\\R(.*?)\\R?@!@!@ENDMSG \\d+ @!@!@\\s*\\z", Pattern.DOTALL);
	private static final Pattern NESTED_DELIMITER = Pattern.compile("@!@!@(START|END)MSG [\\d:]+ @!@!@\\R?");
	private static final Pattern SANY_PROGRESS = Pattern.compile("(?m)^(Parsing file|Semantic processing|Linting) .*\\R?");
	private static final Pattern LOCATION = Pattern.compile("line (\\d+), col(?:umn)? (\\d+)");
	private static final Pattern MODULE = Pattern.compile("(?:of|[Ii]n) module (\\w+)");

	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

	/** A failure that is reported as the <code>error</code> of the result. */
	private static class CheckError extends Exception {
		private final String kind;

		CheckError(final String kind, final String message) {
			super(message);
			this.kind = kind;
		}
	}

	private final Path job;
	private final String name;
	private final String version;
	private final List<String> capabilities;

	private String module;
	private boolean written;

	// What TLC reported so far.
	private String violationKind;
	private final List<String> violated = new ArrayList<>();
	private final List<TLCState> states = new ArrayList<>();
	private int loop = -1;
	private boolean evaluationFailed;
	private final List<String> errors = new ArrayList<>();
	private final List<String> warnings = new ArrayList<>();
	private final StringBuilder loose = new StringBuilder();

	private CheckerStandard(final Path manifest, final Path job) throws IOException {
		this.job = job;
		final String toml = Files.readString(manifest);
		this.name = field(toml, "name = \"(.*)\"");
		this.version = field(toml, "version = \"(.*)\"");
		this.capabilities = Arrays.asList(field(toml, "capabilities = \\[(.*)\\]").replace("\"", "").split(", *"));
	}

	private static String field(final String toml, final String pattern) {
		final Matcher matcher = Pattern.compile("(?m)^" + pattern).matcher(toml);
		if (!matcher.find()) {
			throw new IllegalArgumentException("tla-checker.toml has no line " + pattern);
		}
		return matcher.group(1);
	}

	public static void main(final String[] args) throws IOException {
		if (args.length != 3 || !"check".equals(args[1]) || !Files.isDirectory(Path.of(args[2]))) {
			System.err.println("usage: check <job-dir>");
			System.exit(2);
		}
		final CheckerStandard checker = new CheckerStandard(Path.of(args[0]), Path.of(args[2]).toAbsolutePath());
		Files.deleteIfExists(checker.job.resolve("result.json"));
		delete(checker.job.resolve("traces"));
		for (final String signal : new String[] { "TERM", "INT" }) {
			Signal.handle(new Signal(signal), s -> checker.stop(unknown("interrupted")));
		}
		// TLC ends the process itself on some failures, such as one to write to its disk queue.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> checker.stop(error("internal", checker.failure()))));

		JsonObject result;
		try {
			result = checker.check(checker.readRequest());
		} catch (final CheckError e) {
			result = error(e.kind, e.getMessage());
		} catch (final Throwable e) {
			result = error("internal", e.toString());
		}
		checker.write(result);
		Runtime.getRuntime().halt(0);
	}

	private JsonObject readRequest() throws IOException, CheckError {
		final JsonObject request;
		try {
			request = JsonParser.parseString(Files.readString(job.resolve("request.json"))).getAsJsonObject();
		} catch (final NoSuchFileException | JsonParseException | IllegalStateException e) {
			throw new CheckError("protocol", "request.json is missing or is not a JSON object: " + e.getMessage());
		}
		final JsonElement protocol = request.get("protocol");
		if (!isString(protocol) || !protocol.getAsString().startsWith("0.")) {
			throw new CheckError("protocol",
					"Unsupported protocol version " + protocol + ". This checker implements " + PROTOCOL + ".");
		}
		if (!isString(request.get("module")) || !request.get("module").getAsString().matches("\\w+")) {
			throw new CheckError("protocol", "`module` must be the name of a TLA+ module.");
		}
		if (request.has("config") && !isString(request.get("config"))) {
			throw new CheckError("protocol", "`config` must be a string.");
		}
		final JsonElement deadlock = request.get("checkDeadlock");
		if (deadlock != null && !(deadlock.isJsonPrimitive() && deadlock.getAsJsonPrimitive().isBoolean())) {
			throw new CheckError("protocol", "`checkDeadlock` must be a boolean.");
		}
		final JsonElement workers = request.get("workers");
		if (workers != null && !isPositive(workers) && !new JsonPrimitive("auto").equals(workers)) {
			throw new CheckError("protocol", "`workers` must be a positive integer or \"auto\".");
		}
		if (request.has("timeLimit") && !isPositive(request.get("timeLimit"))) {
			throw new CheckError("protocol", "`timeLimit` must be a positive integer.");
		}
		if (request.has("requires")) {
			if (!request.get("requires").isJsonArray()) {
				throw new CheckError("protocol", "`requires` must be an array.");
			}
			for (final JsonElement capability : request.getAsJsonArray("requires")) {
				if (!isString(capability) || !capabilities.contains(capability.getAsString())) {
					throw new CheckError("unsupported", "TLC lacks the capability " + capability + ".");
				}
			}
		}
		if (request.has("options")) {
			if (!request.get("options").isJsonObject()) {
				throw new CheckError("protocol", "`options` must be an object.");
			}
			if (request.getAsJsonObject("options").size() > 0) {
				throw new CheckError("unsupported",
						"This checker has no options, and the request sets " + request.get("options") + ".");
			}
		}
		if (request.has("input")) {
			throw new CheckError("unsupported", "TLC reads only TLA+, and the request has an `input` in another format.");
		}
		return request;
	}

	private static boolean isString(final JsonElement e) {
		return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString();
	}

	private static boolean isPositive(final JsonElement e) {
		return e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() && e.getAsString().matches("[1-9]\\d{0,8}");
	}

	private JsonObject check(final JsonObject request) throws IOException, CheckError {
		module = request.get("module").getAsString();
		final String config = request.has("config") ? request.get("config").getAsString() : module + ".cfg";
		if (!Files.exists(job.resolve(config))) {
			throw new CheckError("config", "The configuration file " + config + " is missing.");
		}
		if (request.has("timeLimit")) {
			new Timer(true).schedule(new TimerTask() {
				@Override
				public void run() {
					stop(unknown("timeout"));
				}
			}, request.get("timeLimit").getAsLong() * 1000);
		}

		final Path work = job.resolve(".tlc");
		delete(work);
		Files.createDirectories(work);
		// TLC unpacks the standard modules there.
		System.setProperty("java.io.tmpdir", work.toString());

		final List<String> args = new ArrayList<>(Arrays.asList("-tool", "-noGenerateSpecTE", "-metadir",
				work.resolve("meta").toString(), "-config",
				job.resolve(config).toString(), "-workers", request.has("workers") ? request.get("workers").getAsString() : "auto"));
		if (!request.has("checkDeadlock") || !request.get("checkDeadlock").getAsBoolean()) {
			args.add("-deadlock"); // turns the check off
		}
		args.add(job.resolve(module).toString());

		ToolIO.out = new Output(System.out);
		MP.setRecorder(this);
		final TLC tlc = new TLC();
		if (!tlc.handleParameters(args.toArray(String[]::new))) {
			return error("internal", "TLC refused its arguments " + args + ".\n" + loose);
		}
		tlc.setResolver(new SimpleFilenameToStream(job.toString()));
		final int code = tlc.process();
		synchronized (this) {
			return result(code);
		}
	}

	/** Splits what TLC prints into the errors, the warnings and the text outside of its messages. */
	private class Output extends PrintStream {

		Output(final PrintStream out) {
			super(out, true);
		}

		@Override
		public void println(final String text) {
			final Matcher message = MESSAGE.matcher(String.valueOf(text));
			if (!message.matches()) {
				synchronized (CheckerStandard.this) {
					loose.append(text).append('\n');
				}
				super.println(text);
				return;
			}
			final String body = NESTED_DELIMITER.matcher(message.group(2)).replaceAll("").trim();
			synchronized (CheckerStandard.this) {
				final int severity = Integer.parseInt(message.group(1));
				if (severity == MP.ERROR && !body.isEmpty()) {
					errors.add(body);
				} else if (severity == MP.WARNING) {
					warnings.add(body);
				}
			}
			super.println(body);
		}
	}

	@Override
	public synchronized void record(final int code, final Object... objects) {
		switch (code) {
		case EC.TLC_ASSUMPTION_FALSE:
			violation("assumption", assumptionName((String) objects[0]));
			break;
		case EC.TLC_POSTCONDITION_FALSE:
			violation("postcondition", (String) objects[0]);
			break;
		case EC.TLC_DEADLOCK_REACHED:
			violation("deadlock");
			break;
		case EC.TLC_INVARIANT_VIOLATED_INITIAL:
		case EC.TLC_INVARIANT_VIOLATED_BEHAVIOR:
			violation("invariant", configName((String) objects[0], tool().getInvNames(), tool().getInvariants()));
			break;
		case EC.TLC_PROPERTY_VIOLATED_INITIAL:
			// A property without a temporal operator is a predicate of the initial states.
			violation("invariant",
					configName((String) objects[0], tool().getImpliedInitNames(), tool().getImpliedInits()));
			break;
		case EC.TLC_ACTION_PROPERTY_VIOLATED_BEHAVIOR:
			violation("action",
					configName((String) objects[0], tool().getImpliedActNames(), tool().getImpliedActions()));
			break;
		case EC.TLC_TEMPORAL_PROPERTY_VIOLATED:
			violation("temporal", Arrays.copyOf(objects, objects.length, String[].class));
			break;
		case EC.TLC_STATE_PRINT2:
			states.add(((TLCStateInfo) objects[0]).state);
			break;
		case EC.TLC_STATE_PRINT3:
			loop = states.size() - 1;
			break;
		case EC.TLC_BACK_TO_STATE:
			loop = (Integer) objects[1] - 1;
			break;
		case EC.TLC_INITIAL_STATE:
		case EC.TLC_NESTED_EXPRESSION:
			evaluationFailed = true;
			break;
		default:
		}
	}

	private static ITool tool() {
		return TLCGlobals.mainChecker.tool;
	}

	private void violation(final String kind, final String... names) {
		if (violationKind == null) {
			violationKind = kind;
			Stream.of(names).filter(n -> n != null && !n.isEmpty()).forEach(violated::add);
		}
	}

	/**
	 * The name that the configuration file gives a property. TLC reports the
	 * property by the name or the text of the conjunct that it checks, which is
	 * the element of <code>names</code> at the same index as its action.
	 */
	private static String configName(final String reported, final String[] names, final Action[] actions) {
		return actions[Arrays.asList(names).indexOf(reported)].getNameOfDefault();
	}

	private static String assumptionName(final String location) {
		for (final AssumeNode assumption : tool().getSpecProcessor().getSpecObj().getExternalModuleTable()
				.getModuleNode(tool().getRootName()).getAssumptions()) {
			if (assumption.getDef() != null && assumption.getAssume().toString().equals(location)) {
				return assumption.getDef().getName().toString();
			}
		}
		return null;
	}

	private JsonObject result(final int code) throws IOException {
		if (violationKind != null) {
			return violations(true);
		}
		switch (code) {
		case EC.NO_ERROR:
			final JsonObject ok = status("ok");
			ok.addProperty("search", "exhaustive");
			ok.add("violations", new JsonArray());
			return ok;
		case EC.SYSTEM_OUT_OF_MEMORY:
		case EC.SYSTEM_OUT_OF_MEMORY_TOO_MANY_INIT:
		case EC.SYSTEM_OUT_OF_MEMORY_LIVENESS:
			return unknown("memory");
		default:
			final String kind = errorKind(code);
			final String sany = SANY_PROGRESS.matcher(loose).replaceAll("").trim();
			final String message = "parse".equals(kind) && !sany.isEmpty() ? sany : failure();
			final JsonObject error = error(kind, message);
			if ("parse".equals(kind) || "evaluation".equals(kind)) {
				addLocation(error.getAsJsonObject("error"), message);
			}
			return error;
		}
	}

	private synchronized String failure() {
		if (!errors.isEmpty()) {
			return errors.get(0);
		}
		final String text = loose.toString().trim();
		return text.isEmpty() ? "TLC ended without a message." : text;
	}

	private String errorKind(final int code) {
		switch (EC.ExitStatus.errorConstantToExitStatus(code)) {
		case EC.ExitStatus.ERROR_SPEC_PARSE:
			return "parse";
		case EC.ExitStatus.ERROR_CONFIG_PARSE:
			return "config";
		case EC.ExitStatus.ERROR:
			return evaluationFailed || code == EC.SYSTEM_STACK_OVERFLOW ? "evaluation" : "internal";
		default:
			return "evaluation";
		}
	}

	private void addLocation(final JsonObject error, final String message) {
		final Matcher position = LOCATION.matcher(message);
		if (position.find()) {
			final Matcher in = MODULE.matcher(message);
			final JsonObject location = new JsonObject();
			location.addProperty("module", in.find(position.end()) || in.find(0) ? in.group(1) : module);
			location.addProperty("line", Integer.valueOf(position.group(1)));
			location.addProperty("column", Integer.valueOf(position.group(2)));
			error.add("location", location);
		}
	}

	private JsonObject violations(final boolean finished) throws IOException {
		if (states.isEmpty() && TLCGlobals.mainChecker.errState != null) {
			// TLC prints the state only inside of the message, when it is initial.
			states.add(tool().evalAlias(TLCGlobals.mainChecker.errState, TLCGlobals.mainChecker.errState));
		}
		final JsonArray violations = new JsonArray();
		for (int i = 0; i < Math.max(violated.size(), 1); i++) {
			final JsonObject violation = new JsonObject();
			violation.addProperty("kind", violationKind);
			if (!violated.isEmpty()) {
				violation.addProperty("name", violated.get(i));
			}
			if (finished && !states.isEmpty() && !Arrays.asList("assumption", "postcondition").contains(violationKind)) {
				final JsonObject trace = trace(violation.deepCopy());
				final String file = "traces/violation" + (i + 1) + ".itf.json";
				Files.createDirectories(job.resolve("traces"));
				Files.writeString(job.resolve(file), GSON.toJson(trace));
				violation.addProperty("trace", file);
			}
			violations.add(violation);
		}
		final JsonObject result = status("violation");
		result.add("violations", violations);
		return result;
	}

	private JsonObject trace(final JsonObject violation) {
		final JsonObject meta = new JsonObject();
		meta.addProperty("format", "ITF");
		meta.addProperty("format-description", "https://apalache-mc.org/docs/adr/015adr-trace.html");
		meta.addProperty("source", module + ".tla");
		meta.add("violation", violation);
		final JsonObject trace = new JsonObject();
		trace.add("#meta", meta);
		trace.add("vars", GSON.toJsonTree(
				Stream.of(variables(states.get(0)).names).map(Object::toString).collect(Collectors.toList())));
		final JsonArray itfStates = new JsonArray();
		for (final TLCState state : states) {
			final JsonObject index = new JsonObject();
			index.addProperty("index", itfStates.size());
			final JsonObject itfState = new JsonObject();
			itfState.add("#meta", index);
			final RecordValue variables = variables(state);
			for (int i = 0; i < variables.names.length; i++) {
				itfState.add(variables.names[i].toString(), itf(variables.values[i]));
			}
			itfStates.add(itfState);
		}
		trace.add("states", itfStates);
		if (loop >= 0) {
			trace.addProperty("loop", loop);
		}
		return trace;
	}

	private static RecordValue variables(final TLCState state) {
		return state instanceof RecordValue.PrintTLCState ? ((RecordValue.PrintTLCState) state).getAlias()
				: new RecordValue(state);
	}

	private static JsonElement itf(final IValue value) {
		if (value instanceof BoolValue) {
			return new JsonPrimitive(((BoolValue) value).val);
		} else if (value instanceof StringValue) {
			return new JsonPrimitive(((StringValue) value).val.toString());
		} else if (value instanceof ModelValue) {
			return new JsonPrimitive(((ModelValue) value).val.toString());
		} else if (value instanceof IntValue) {
			return tagged("#bigint", new JsonPrimitive(Integer.toString(((IntValue) value).val)));
		} else if (value instanceof TupleValue) {
			return array(((TupleValue) value).elems);
		} else if (value instanceof RecordValue) {
			final RecordValue record = (RecordValue) value;
			final JsonObject object = new JsonObject();
			for (int i = 0; i < record.names.length; i++) {
				object.add(record.names[i].toString(), itf(record.values[i]));
			}
			return object;
		}
		try {
			final Value function = ((Value) value).toFcnRcd();
			if (function != null) {
				return function((FcnRcdValue) function);
			}
			if (value instanceof SetEnumValue || value instanceof Enumerable && ((Value) value).size() <= MAX_LAZY_SET) {
				final SetEnumValue set = (SetEnumValue) ((Value) value).toSetEnum();
				if (set != null) {
					set.normalize();
					return tagged("#set", array(set.elems.toArray()));
				}
			}
		} catch (final RuntimeException e) {
			// TLC cannot count or list the set, as one with an infinite part.
		}
		return tagged("#unserializable", new JsonPrimitive(value.toString()));
	}

	private static JsonElement function(final FcnRcdValue function) {
		final Value tuple = function.toTuple();
		if (tuple != null) {
			return itf(tuple);
		}
		final Value record = function.toRcd();
		if (record != null) {
			return itf(record);
		}
		final FcnRcdValue f = function.snapshot();
		final Value[] domain = f.getDomainAsValues();
		final JsonArray pairs = new JsonArray();
		for (int i = 0; i < domain.length; i++) {
			pairs.add(array(new Value[] { domain[i], f.values[i] }));
		}
		return tagged("#map", pairs);
	}

	private static JsonArray array(final Value[] values) {
		final JsonArray array = new JsonArray();
		for (final Value value : values) {
			array.add(itf(value));
		}
		return array;
	}

	private static JsonObject tagged(final String tag, final JsonElement content) {
		final JsonObject object = new JsonObject();
		object.add(tag, content);
		return object;
	}

	private static JsonObject status(final String status) {
		final JsonObject result = new JsonObject();
		result.addProperty("status", status);
		return result;
	}

	private static JsonObject unknown(final String reason) {
		final JsonObject result = status("unknown");
		result.addProperty("reason", reason);
		return result;
	}

	private static JsonObject error(final String kind, final String message) {
		final JsonObject error = new JsonObject();
		error.addProperty("kind", kind);
		error.addProperty("message", message);
		final JsonObject result = status("error");
		result.add("error", error);
		return result;
	}

	private static JsonObject stats() {
		final JsonObject stats = new JsonObject();
		final AbstractChecker checker = TLCGlobals.mainChecker;
		final long generated = checker == null ? 0 : checker.getStatesGenerated();
		if (generated > 0) {
			stats.addProperty("distinctStates", checker.getDistinctStatesGenerated());
			stats.addProperty("generatedStates", generated);
			stats.addProperty("exploredTransitions", generated - checker.getInitialStatesGenerated());
			stats.addProperty("depth", checker.getProgress());
		}
		return stats;
	}

	/** Ends the process with the result that TLC has reached, unless one is already written. */
	private void stop(final JsonObject result) {
		synchronized (this) {
			try {
				// The trace of a violation may still be incomplete.
				write(violationKind != null ? violations(false) : result);
			} catch (final IOException e) {
				e.printStackTrace();
			}
		}
		Runtime.getRuntime().halt(0);
	}

	private synchronized void write(final JsonObject result) throws IOException {
		if (written) {
			return;
		}
		final JsonObject checker = new JsonObject();
		checker.addProperty("name", name);
		checker.addProperty("version", version);
		final JsonObject whole = new JsonObject();
		whole.addProperty("protocol", PROTOCOL);
		whole.add("checker", checker);
		result.entrySet().forEach(entry -> whole.add(entry.getKey(), entry.getValue()));
		final JsonObject stats = stats();
		if (stats.size() > 0) {
			whole.add("stats", stats);
		}
		if (!warnings.isEmpty()) {
			whole.add("warnings", GSON.toJsonTree(warnings));
		}
		delete(job.resolve(".tlc"));
		// The rename shows the client either no result or a complete one.
		final Path partial = job.resolve("result.json.tmp");
		Files.write(partial, GSON.toJson(whole).getBytes(StandardCharsets.UTF_8));
		Files.move(partial, job.resolve("result.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		written = true;
	}

	/** Deletes a folder. TLC may still write to it, so what cannot be deleted stays. */
	private static void delete(final Path folder) throws IOException {
		if (Files.exists(folder)) {
			try (Stream<Path> files = Files.walk(folder)) {
				files.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
			} catch (final java.io.UncheckedIOException e) {
				// A file vanished during the walk.
			}
		}
	}
}
