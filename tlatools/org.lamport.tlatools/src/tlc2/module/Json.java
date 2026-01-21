package tlc2.module;
/*******************************************************************************
 * Copyright (c) 2019 Microsoft Research. All rights reserved. 
 *
 * The MIT License (MIT)
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy 
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
 * of the Software, and to permit persons to whom the Software is furnished to do
 * so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software. 
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
 * FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
 * COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN
 * AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
 * WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 *
 * Contributors:
 *   Markus Alexander Kuppe - initial API and implementation
 ******************************************************************************/

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import tla2sany.semantic.ExprOrOpArgNode;
import tlc2.output.EC;
import tlc2.overrides.Evaluation;
import tlc2.overrides.TLAPlusOperator;
import tlc2.tool.EvalControl;
import tlc2.tool.EvalException;
import tlc2.tool.TLCState;
import tlc2.tool.coverage.CostModel;
import tlc2.tool.impl.Tool;
import tlc2.util.Context;
import tlc2.value.IValue;
import tlc2.value.Values;
import tlc2.value.impl.BoolValue;
import tlc2.value.impl.EnumerableValue;
import tlc2.value.impl.FcnLambdaValue;
import tlc2.value.impl.FcnRcdValue;
import tlc2.value.impl.IntValue;
import tlc2.value.impl.ModelValue;
import tlc2.value.impl.RecordValue;
import tlc2.value.impl.SetEnumValue;
import tlc2.value.impl.StringValue;
import tlc2.value.impl.TupleValue;
import tlc2.value.impl.Value;
import util.UniqueString;

/**
 * Module overrides for operators to read and write JSON.
 */
public class Json {
	
	public static final long serialVersionUID = 20210223L;

  /**
   * Encodes the given value as a JSON string.
   *
   * @param value the value to encode
   * @return the JSON string value
   */
  @TLAPlusOperator(identifier = "ToJson", module = "Json", warn = false)
  public static StringValue toJson(final IValue value) throws IOException {
    return new StringValue(getNode(value).toString());
  }

  /**
   * Encodes the given value as a JSON array string.
   *
   * @param value the value to encode
   * @return the JSON array string value
   */
  @TLAPlusOperator(identifier = "ToJsonArray", module = "Json", warn = false)
  public static StringValue toJsonArray(final IValue value) throws IOException {
    return new StringValue(getArrayNode(value).toString());
  }

  /**
   * Encodes the given value as a JSON object string.
   *
   * @param value the value to encode
   * @return the JSON object string value
   */
  @TLAPlusOperator(identifier = "ToJsonObject", module = "Json", warn = false)
  public static StringValue toJsonObject(final IValue value) throws IOException {
    return new StringValue(getObjectNode(value).toString());
  }

  /**
   * Deserializes a tuple of newline delimited JSON values from the given path.
   *
   * @param path the JSON file path
   * @return a tuple of JSON values
   */
  @TLAPlusOperator(identifier = "ndJsonDeserialize", module = "Json", warn = false)
  public static IValue ndDeserialize(final StringValue path) throws IOException {
    List<Value> values = new ArrayList<>();
    try (BufferedReader reader = new BufferedReader(new FileReader(new File(path.val.toString())))) {
      String line = reader.readLine();
      while (line != null) {
      	// Ignore empty lines in the newline delimited Json file.
      	// see https://github.com/ndjson/ndjson-spec#32-parsing
      	line = line.trim();
      	if (!"".equals(line)) {
      		JsonElement node = JsonParser.parseString(line);
      		values.add(getValue(node));
      	}
        line = reader.readLine();
      }
    }
    return new TupleValue(values.toArray(new Value[0]));
  }

  /**
   * Deserializes a tuple of *plain* JSON values from the given path.
   *
   * @param path the JSON file path
   * @return a tuple of JSON values
   */
  @TLAPlusOperator(identifier = "JsonDeserialize", module = "Json", warn = false)
  public static IValue deserialize(final StringValue path) throws IOException {
    JsonElement node = JsonParser.parseReader(new FileReader(new File(path.val.toString())));
    return getValue(node);
  }

  /**
   * Serializes a tuple of values to newline delimited JSON.
   *
   * @param path  the file to which to write the values
   * @param value the values to write
   * @return a boolean value indicating whether the serialization was successful
   */
  @TLAPlusOperator(identifier = "ndJsonSerialize", module = "Json", warn = false)
  public synchronized static BoolValue ndSerialize(final StringValue path, final Value v) throws IOException {
	final TupleValue value = (TupleValue) v.toTuple();
	if (value == null) {
		throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
				new String[] { "second", "ndJsonSerialize", "sequence", Values.ppr(v.toString()) });
	}
    final File file = new File(path.val.toString());
    if (file.getParentFile() != null) {file.getParentFile().mkdirs();} // Cannot create parent dir for relative path.
    try (BufferedWriter writer = new BufferedWriter(new FileWriter(new File(path.val.toString())))) {
        for (int i = 0; i < value.elems.length; i++) {
            writer.write(getNode(value.elems[i]).toString() + "\n");
          }
    }
    return BoolValue.ValTrue;
  }
  
	@Evaluation(definition = "Serialize", module = "IOUtils", warn = false, silent = true, priority = 25)
	public synchronized static Value textSerialize(final Tool tool, final ExprOrOpArgNode[] args, final Context c,
			final TLCState s0, final TLCState s1, final int control, final CostModel cm) {

		// Options
		final Value third = tool.eval(args[2], c, s0, s1, control, cm);
		final RecordValue opts = (RecordValue) third.toRcd();
		if (opts == null) {
			throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
					new String[] { "third", "ndJsonSerialize", "sequence", Values.ppr(third.toString()) });
		}

		final StringValue serializer = (StringValue) opts.apply(new StringValue("format"), EvalControl.Clear);
		if ("NDJSON".equals(serializer.getVal().toString())) {

			// Json payload
			final Value first = tool.eval(args[0], c, s0, s1, control, cm);
			final TupleValue payload = (TupleValue) first.toTuple();
			if (payload == null) {
				throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
						new String[] { "first", "Serialize", "sequence", Values.ppr(first.toString()) });
			}
			
			// Filename
			final Value second = tool.eval(args[1], c, s0, s1, control, cm);
			if (!(second instanceof StringValue)) {
				throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
						new String[] { "second", "ndJsonSerialize", "sequence", Values.ppr(second.toString()) });
			}
			final StringValue filepath = (StringValue) second;

			// Options
			final TupleValue openOptionstv = (TupleValue) opts.apply(new StringValue("openOptions"), EvalControl.Clear);
			final StringValue charset = (StringValue) opts.apply(new StringValue("charset"), EvalControl.Clear);
			final StringValue[] openOptions = Arrays.asList(openOptionstv.getElems()).stream().map(e -> (StringValue) e)
					.toArray(size -> new StringValue[size]);

			try (BufferedWriter writer = Files.newBufferedWriter(Paths.get(filepath.getVal().toString()),
					Charset.forName(charset.getVal().toString()),
					Arrays.asList(openOptions).stream().map(e -> StandardOpenOption.valueOf(e.getVal().toString()))
							.toArray(size -> new StandardOpenOption[size]))) {
				
				for (int i = 0; i < payload.elems.length; i++) {
					writer.write(getNode(payload.elems[i]).toString() + "\n");
				}

				return BoolValue.ValTrue;
			} catch (Exception e) {
				throw new RuntimeException(e);
			}

		}
		return null;
	}

  /**
   * Serializes a TLA+ TupleValue or RecordValue to JSON.
   *
   * @param path  the file to which to write the values
   * @param value the values to write
   * @return a boolean value indicating whether the serialization was successful
   */
  @TLAPlusOperator(identifier = "JsonSerialize", module = "Json", warn = false)
  public synchronized static BoolValue serialize(final StringValue path, final Value v) throws IOException {
	Value value = v.toTuple();
	if (value == null) {
		value = v.toRcd();
	}
	if (value == null) {
		throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
				new String[] { "second", "JsonSerialize", "sequence or record", Values.ppr(v.toString()) });
	}
		
    final File file = new File(path.val.toString());
    if (file.getParentFile() != null) {file.getParentFile().mkdirs();} // Cannot create parent dir for relative path.
    try (BufferedWriter writer = new BufferedWriter(new FileWriter(new File(path.val.toString())))) {
    	writer.write(getNode(v).toString());
    }
    return BoolValue.ValTrue;
  }

  /**
   * Serializes a TLA+ TupleValue or RecordValue to ITF format JSON.
   * ITF (Informal Trace Format) is specified at https://apalache-mc.org/docs/adr/015adr-trace.html
   *
   * @param path  the file to which to write the values
   * @param value the values to write
   * @return a boolean value indicating whether the serialization was successful
   */
  @TLAPlusOperator(identifier = "ItfSerialize", module = "Json", warn = false)
  public synchronized static BoolValue itfSerialize(final StringValue path, final Value v) throws IOException {
	Value value = v.toTuple();
	if (value == null) {
		value = v.toRcd();
	}
	if (value == null) {
		throw new EvalException(EC.TLC_MODULE_ARGUMENT_ERROR,
				new String[] { "second", "ItfSerialize", "sequence or record", Values.ppr(v.toString()) });
	}

    final File file = new File(path.val.toString());
    if (file.getParentFile() != null) {file.getParentFile().mkdirs();} // Cannot create parent dir for relative path.
    try (BufferedWriter writer = new BufferedWriter(new FileWriter(new File(path.val.toString())))) {
    	// Check if this looks like an ITF trace structure
    	JsonElement result = isItfTrace(v) ? getItfTraceNode(v) : getItfNode(v);
    	writer.write(result.toString());
    }
    return BoolValue.ValTrue;
  }

  /**
   * Checks if a value looks like an ITF trace structure (has vars and states fields)
   */
  private static boolean isItfTrace(IValue value) {
    boolean hasVars = false;
    boolean hasStates = false;

    if (value instanceof RecordValue) {
      RecordValue record = (RecordValue) value;
      for (UniqueString name : record.names) {
        if ("vars".equals(name.toString())) {
          hasVars = true;
        } else if ("states".equals(name.toString())) {
          hasStates = true;
        }
      }
    } else if (value instanceof FcnRcdValue) {
      FcnRcdValue fcn = (FcnRcdValue) value;
      fcn.normalize();
      for (IValue key : fcn.domain) {
        String keyStr;
        if (key instanceof StringValue) {
          keyStr = ((StringValue) key).val.toString();
        } else {
          keyStr = key.toString();
        }
        if ("vars".equals(keyStr)) {
          hasVars = true;
        } else if ("states".equals(keyStr)) {
          hasStates = true;
        }
      }
    } else {
      return false;
    }

    return hasVars && hasStates;
  }

  /**
   * Converts an ITF trace structure to JSON with selective encoding:
   * - Root object, vars array, and state object structure: plain JSON
   * - State variable values: ITF encoding
   * - Metadata fields: plain JSON (no #bigint for index)
   */
  private static JsonElement getItfTraceNode(IValue value) throws IOException {
    // Collect all fields first
    Map<String, IValue> fields = new HashMap<>();

    if (value instanceof RecordValue) {
      RecordValue trace = (RecordValue) value;
      for (int i = 0; i < trace.names.length; i++) {
        String fieldName = trace.names[i].toString();
        fields.put(fieldName, trace.values[i]);
      }
    } else if (value instanceof FcnRcdValue) {
      FcnRcdValue trace = (FcnRcdValue) value;
      trace.normalize();
      for (int i = 0; i < trace.domain.length; i++) {
        String fieldName;
        if (trace.domain[i] instanceof StringValue) {
          fieldName = ((StringValue) trace.domain[i]).val.toString();
        } else {
          fieldName = trace.domain[i].toString();
        }
        fields.put(fieldName, trace.values[i]);
      }
    }

    // Add fields in specific order: #meta, vars, states, loop
    JsonObject result = new JsonObject();
    if (fields.containsKey("#meta")) {
      addItfTraceField(result, "#meta", fields.get("#meta"));
    }
    if (fields.containsKey("vars")) {
      addItfTraceField(result, "vars", fields.get("vars"));
    }
    if (fields.containsKey("states")) {
      addItfTraceField(result, "states", fields.get("states"));
    }
    if (fields.containsKey("loop")) {
      addItfTraceField(result, "loop", fields.get("loop"));
    }

    return result;
  }

  /**
   * Helper to add a field to the ITF trace JSON object
   */
  private static void addItfTraceField(JsonObject result, String fieldName, IValue fieldValue) throws IOException {
    if ("vars".equals(fieldName)) {
      // vars should be a plain JSON array of strings
      result.add("vars", getPlainArrayNode(fieldValue));
    } else if ("states".equals(fieldName)) {
      // states should be an array of plain objects with ITF-encoded values
      result.add("states", getItfStatesArray(fieldValue));
    } else if ("loop".equals(fieldName)) {
      // loop should be a plain integer
      if (fieldValue instanceof IntValue) {
        result.addProperty("loop", ((IntValue) fieldValue).val);
      }
    } else if ("#meta".equals(fieldName)) {
      // Top-level metadata should be a plain JSON object (may be a function)
      result.add("#meta", getMetadataNode(fieldValue));
    }
  }

  /**
   * Converts a value to a plain JSON array (no ITF encoding)
   */
  private static JsonArray getPlainArrayNode(IValue value) throws IOException {
    JsonArray array = new JsonArray();
    if (value instanceof TupleValue) {
      TupleValue tuple = (TupleValue) value;
      for (IValue elem : tuple.elems) {
        if (elem instanceof StringValue) {
          array.add(((StringValue) elem).val.toString());
        } else {
          array.add(elem.toString());
        }
      }
    } else if (value instanceof FcnRcdValue) {
      FcnRcdValue fcn = (FcnRcdValue) value;
      if (isValidSequence(fcn)) {
        fcn.normalize();
        for (IValue elem : fcn.values) {
          if (elem instanceof StringValue) {
            array.add(((StringValue) elem).val.toString());
          } else {
            array.add(elem.toString());
          }
        }
      }
    }
    return array;
  }

  /**
   * Converts the states array to ITF format:
   * - Each state is a plain JSON object
   * - Variable values use ITF encoding
   * - Metadata uses plain JSON
   */
  private static JsonArray getItfStatesArray(IValue value) throws IOException {
    JsonArray statesArray = new JsonArray();

    if (value instanceof TupleValue) {
      TupleValue statesTuple = (TupleValue) value;
      for (IValue stateValue : statesTuple.elems) {
        if (stateValue instanceof RecordValue) {
          statesArray.add(getItfStateObjectFromRecord((RecordValue) stateValue));
        } else if (stateValue instanceof FcnRcdValue) {
          statesArray.add(getItfStateObjectFromFcn((FcnRcdValue) stateValue));
        }
      }
    } else if (value instanceof FcnRcdValue) {
      // Handle case where states is a function (sequence)
      FcnRcdValue statesFcn = (FcnRcdValue) value;
      if (isValidSequence(statesFcn)) {
        statesFcn.normalize();
        for (int i = 0; i < statesFcn.values.length; i++) {
          IValue stateValue = statesFcn.values[i];
          if (stateValue instanceof RecordValue) {
            statesArray.add(getItfStateObjectFromRecord((RecordValue) stateValue));
          } else if (stateValue instanceof FcnRcdValue) {
            statesArray.add(getItfStateObjectFromFcn((FcnRcdValue) stateValue));
          }
        }
      }
    }

    return statesArray;
  }

  /**
   * Converts a single state (RecordValue) to a plain JSON object with ITF-encoded values
   */
  private static JsonObject getItfStateObjectFromRecord(RecordValue state) throws IOException {
    JsonObject stateObj = new JsonObject();

    for (int i = 0; i < state.names.length; i++) {
      String fieldName = state.names[i].toString();
      IValue fieldValue = state.values[i];

      if ("#meta".equals(fieldName)) {
        // Metadata should use plain JSON (plain integers for index)
        stateObj.add("#meta", getMetadataNode(fieldValue));
      } else {
        // Regular state variables use ITF encoding
        stateObj.add(fieldName, getItfNode(fieldValue));
      }
    }

    return stateObj;
  }

  /**
   * Converts a single state (FcnRcdValue) to a plain JSON object with ITF-encoded values
   */
  private static JsonObject getItfStateObjectFromFcn(FcnRcdValue state) throws IOException {
    JsonObject stateObj = new JsonObject();

    Value[] domain = state.getDomainAsValues();
    for (int i = 0; i < domain.length; i++) {
      // Extract field name properly (handle StringValue)
      String fieldName;
      if (domain[i] instanceof StringValue) {
        fieldName = ((StringValue) domain[i]).val.toString();
      } else {
        fieldName = domain[i].toString();
      }
      IValue fieldValue = state.values[i];

      if ("#meta".equals(fieldName)) {
        // Metadata should use plain JSON (plain integers for index)
        stateObj.add("#meta", getMetadataNode(fieldValue));
      } else {
        // Regular state variables use ITF encoding
        stateObj.add(fieldName, getItfNode(fieldValue));
      }
    }

    return stateObj;
  }

  /**
   * Converts metadata to plain JSON (no ITF encoding, use plain integers)
   */
  private static JsonObject getMetadataNode(IValue value) throws IOException {
    JsonObject metadata = new JsonObject();

    // First pass: collect all fields and find timestamp
    Map<String, IValue> fields = new HashMap<>();

    if (value instanceof RecordValue) {
      RecordValue record = (RecordValue) value;
      for (int i = 0; i < record.names.length; i++) {
        String name = record.names[i].toString();
        fields.put(name, record.values[i]);
      }
    } else if (value instanceof FcnRcdValue) {
      FcnRcdValue fcn = (FcnRcdValue) value;
      Value[] domain = fcn.getDomainAsValues();
      for (int i = 0; i < domain.length; i++) {
        String name;
        if (domain[i] instanceof StringValue) {
          name = ((StringValue) domain[i]).val.toString();
        } else {
          name = domain[i].toString();
        }
        fields.put(name, fcn.values[i]);
      }
    }

    // Second pass: add fields with special handling for description
    long timestamp = System.currentTimeMillis();
    if (fields.containsKey("timestamp") && fields.get("timestamp") instanceof IntValue) {
      timestamp = ((IntValue) fields.get("timestamp")).val;
    }

    for (Map.Entry<String, IValue> entry : fields.entrySet()) {
      String name = entry.getKey();
      IValue val = entry.getValue();

      if ("description".equals(name)) {
        // Format timestamp as human-readable date
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT'Z (z)", java.util.Locale.ENGLISH);
        String formattedDate = sdf.format(new java.util.Date(timestamp));
        metadata.addProperty(name, "Created by TLC on " + formattedDate);
      } else {
        addPlainValue(metadata, name, val);
      }
    }

    return metadata;
  }

  /**
   * Adds a value to a JSON object using plain JSON (no ITF encoding)
   */
  private static void addPlainValue(JsonObject obj, String name, IValue val) {
    if (val instanceof IntValue) {
      // Use plain integer, not #bigint
      obj.addProperty(name, ((IntValue) val).val);
    } else if (val instanceof StringValue) {
      obj.addProperty(name, ((StringValue) val).val.toString());
    } else if (val instanceof BoolValue) {
      obj.addProperty(name, ((BoolValue) val).val);
    }
  }

  /**
   * Recursively converts the given value to a {@code JsonElement} using ITF encoding rules.
   * Key differences from standard JSON encoding:
   * - Integers are encoded as {"#bigint": "value"}
   * - Sets are encoded as {"#set": [...]}
   * - Tuples are encoded as {"#tup": [...]}
   * - Non-sequence functions are encoded as {"#map": [[k,v], ...]}
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement} in ITF format
   */
  private static JsonElement getItfNode(IValue value) throws IOException {
    if (value instanceof RecordValue) {
      return getItfObjectNode((RecordValue) value);
    } else if (value instanceof TupleValue) {
      return getItfTupleNode((TupleValue) value);
    } else if (value instanceof StringValue) {
      return new JsonPrimitive(((StringValue) value).val.toString());
    } else if (value instanceof ModelValue) {
      return new JsonPrimitive(((ModelValue) value).val.toString());
    } else if (value instanceof IntValue) {
      // ITF requires integers to be encoded as {"#bigint": "value"}
      JsonObject bigintObject = new JsonObject();
      bigintObject.addProperty("#bigint", String.valueOf(((IntValue) value).val));
      return bigintObject;
    } else if (value instanceof BoolValue) {
      return new JsonPrimitive(((BoolValue) value).val);
    } else if (value instanceof FcnRcdValue) {
      return getItfFunctionNode((FcnRcdValue) value);
    } else if (value instanceof FcnLambdaValue) {
      return getItfFunctionNode((FcnRcdValue) ((FcnLambdaValue) value).toFcnRcd());
    } else if (value instanceof SetEnumValue) {
      return getItfSetNode((SetEnumValue) value);
    } else if (value instanceof EnumerableValue) {
      return getItfSetNode((SetEnumValue) ((EnumerableValue) value).toSetEnum());
    } else {
      throw new IOException("Cannot convert value: unsupported value type " + value.getClass().getName());
    }
  }

  /**
   * Converts a TupleValue to ITF tuple format: {"#tup": [...]}
   */
  private static JsonElement getItfTupleNode(TupleValue value) throws IOException {
    JsonArray elementsArray = new JsonArray(value.elems.length);
    for (int i = 0; i < value.elems.length; i++) {
      elementsArray.add(getItfNode(value.elems[i]));
    }
    JsonObject tupleObject = new JsonObject();
    tupleObject.add("#tup", elementsArray);
    return tupleObject;
  }

  /**
   * Converts a SetEnumValue to ITF set format: {"#set": [...]}
   */
  private static JsonElement getItfSetNode(SetEnumValue value) throws IOException {
    value.normalize();
    Value[] values = value.elems.toArray();
    JsonArray elementsArray = new JsonArray(values.length);
    for (int i = 0; i < values.length; i++) {
      elementsArray.add(getItfNode(values[i]));
    }
    JsonObject setObject = new JsonObject();
    setObject.add("#set", elementsArray);
    return setObject;
  }

  /**
   * Converts a RecordValue to ITF object format (plain JSON object with ITF-encoded values)
   */
  private static JsonElement getItfObjectNode(RecordValue value) throws IOException {
    JsonObject jsonObject = new JsonObject();
    for (int i = 0; i < value.names.length; i++) {
      jsonObject.add(value.names[i].toString(), getItfNode(value.values[i]));
    }
    return jsonObject;
  }

  /**
   * Converts a FcnRcdValue to either:
   * - An ITF array [...] if it's a valid sequence (domain is 1..n)
   * - An ITF map {"#map": [[k,v], ...]} otherwise
   */
  private static JsonElement getItfFunctionNode(FcnRcdValue value) throws IOException {
    if (isValidSequence(value)) {
      // Sequences are represented as plain JSON arrays in ITF
      value.normalize();
      JsonArray jsonArray = new JsonArray(value.values.length);
      for (int i = 0; i < value.values.length; i++) {
        jsonArray.add(getItfNode(value.values[i]));
      }
      return jsonArray;
    } else {
      // Non-sequence functions are represented as ITF maps: {"#map": [[k,v], ...]}
      final Value[] domain = value.getDomainAsValues();
      JsonArray pairsArray = new JsonArray(domain.length);
      for (int i = 0; i < domain.length; i++) {
        JsonArray pair = new JsonArray(2);
        pair.add(getItfNode(domain[i]));
        pair.add(getItfNode(value.values[i]));
        pairsArray.add(pair);
      }
      JsonObject mapObject = new JsonObject();
      mapObject.add("#map", pairsArray);
      return mapObject;
    }
  }

  /**
   * Recursively converts the given value to a {@code JsonElement}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getNode(IValue value) throws IOException {
    if (value instanceof RecordValue) {
      return getObjectNode((RecordValue) value);
    } else if (value instanceof TupleValue) {
      return getArrayNode((TupleValue) value);
    } else if (value instanceof StringValue) {
      return new JsonPrimitive(((StringValue) value).val.toString());
    } else if (value instanceof ModelValue) {
      return new JsonPrimitive(((ModelValue) value).val.toString());
    } else if (value instanceof IntValue) {
      return new JsonPrimitive(((IntValue) value).val);
    } else if (value instanceof BoolValue) {
      return new JsonPrimitive(((BoolValue) value).val);
    } else if (value instanceof FcnRcdValue) {
      return getObjectNode((FcnRcdValue) value);
    } else if (value instanceof FcnLambdaValue) {
      return getObjectNode((FcnRcdValue) ((FcnLambdaValue) value).toFcnRcd());
    } else if (value instanceof SetEnumValue) {
      return getArrayNode((SetEnumValue) value);
    } else if (value instanceof EnumerableValue) {
      return getArrayNode((SetEnumValue) ((EnumerableValue) value).toSetEnum());
    } else {
      throw new IOException("Cannot convert value: unsupported value type " + value.getClass().getName());
    }
  }

  /**
   * Returns a boolean indicating whether the given value is a valid sequence.
   *
   * @param value the value to check
   * @return indicates whether the value is a valid sequence
   */
  private static boolean isValidSequence(FcnRcdValue value) {
    final Value[] domain = value.getDomainAsValues();
    for (Value d : domain) {
      if (!(d instanceof IntValue)) {
        return false;
      }
    }
    value.normalize();
    for (int i = 0; i < domain.length; i++) {
      if (((IntValue) domain[i]).val != (i + 1)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Recursively converts the given value to an {@code JsonObject}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getObjectNode(IValue value) throws IOException {
    if (value instanceof RecordValue) {
      return getObjectNode((RecordValue) value);
    } else if (value instanceof TupleValue) {
      return getObjectNode((TupleValue) value);
    } else if (value instanceof FcnRcdValue) {
      return getObjectNode((FcnRcdValue) value);
    } else if (value instanceof FcnLambdaValue) {
      return getObjectNode((FcnRcdValue) ((FcnLambdaValue) value).toFcnRcd());
    } else {
      throw new IOException("Cannot convert value: unsupported value type " + value.getClass().getName());
    }
  }

  /**
   * Converts the given record value to a {@code JsonObject}, recursively converting values.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getObjectNode(FcnRcdValue value) throws IOException {
    if (isValidSequence(value)) {
      return getArrayNode(value);
    }

    final Value[] domain = value.getDomainAsValues();
    JsonObject jsonObject = new JsonObject();
    for (int i = 0; i < domain.length; i++) {
      Value domainValue = domain[i];
      if (domainValue instanceof StringValue) {
        jsonObject.add(((StringValue) domainValue).val.toString(), getNode(value.values[i]));
      } else {
        jsonObject.add(domainValue.toString(), getNode(value.values[i]));
      }
    }
    return jsonObject;
  }

  /**
   * Converts the given record value to an {@code JsonObject}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getObjectNode(RecordValue value) throws IOException {
    JsonObject jsonObject = new JsonObject();
    for (int i = 0; i < value.names.length; i++) {
      jsonObject.add(value.names[i].toString(), getNode(value.values[i]));
    }
    return jsonObject;
  }

  /**
   * Converts the given tuple value to an {@code JsonObject}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getObjectNode(TupleValue value) throws IOException {
    JsonObject jsonObject = new JsonObject();
    for (int i = 0; i < value.elems.length; i++) {
      jsonObject.add(String.valueOf(i), getNode(value.elems[i]));
    }
    return jsonObject;
  }

  /**
   * Recursively converts the given value to an {@code JsonArray}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getArrayNode(IValue value) throws IOException {
    if (value instanceof TupleValue) {
      return getArrayNode((TupleValue) value);
    } else if (value instanceof FcnRcdValue) {
      return getArrayNode((FcnRcdValue) value);
    } else if (value instanceof FcnLambdaValue) {
      return getArrayNode((FcnRcdValue) ((FcnLambdaValue) value).toFcnRcd());
    } else if (value instanceof SetEnumValue) {
      return getArrayNode((SetEnumValue) value);
    } else if (value instanceof EnumerableValue) {
        return getArrayNode((SetEnumValue) ((EnumerableValue) value).toSetEnum());
    } else {
      throw new IOException("Cannot convert value: unsupported value type " + value.getClass().getName());
    }
  }

  /**
   * Converts the given tuple value to an {@code JsonArray}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getArrayNode(TupleValue value) throws IOException {
    JsonArray jsonArray = new JsonArray(value.elems.length);
    for (int i = 0; i < value.elems.length; i++) {
      jsonArray.add(getNode(value.elems[i]));
    }
    return jsonArray;
  }

  /**
   * Converts the given record value to an {@code JsonArray}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getArrayNode(FcnRcdValue value) throws IOException {
    if (!isValidSequence(value)) {
      return getObjectNode(value);
    }

    value.normalize();
    JsonArray jsonArray = new JsonArray(value.values.length);
    for (int i = 0; i < value.values.length; i++) {
      jsonArray.add(getNode(value.values[i]));
    }
    return jsonArray;
  }

  /**
   * Converts the given tuple value to an {@code JsonArray}.
   *
   * @param value the value to convert
   * @return the converted {@code JsonElement}
   */
  private static JsonElement getArrayNode(SetEnumValue value) throws IOException {
    value.normalize();
    Value[] values = value.elems.toArray();
    JsonArray jsonArray = new JsonArray(values.length);
    for (int i = 0; i < values.length; i++) {
      jsonArray.add(getNode(values[i]));
    }
    return jsonArray;
  }

  /**
   * Recursively converts the given {@code JsonElement} to a TLC value.
   *
   * @param node the {@code JsonElement} to convert
   * @return the converted value
   */
  private static Value getValue(JsonElement node) throws IOException {
    if (node.isJsonArray()) {
      return getTupleValue(node);
    }
    else if (node.isJsonObject()) {
      return getRecordValue(node);
    }
    else if (node.isJsonPrimitive()) {
      JsonPrimitive primitive = node.getAsJsonPrimitive();
      if (primitive.isNumber()) {
        return IntValue.gen(primitive.getAsInt());
      }
      else if (primitive.isBoolean()) {
        return new BoolValue(primitive.getAsBoolean());
      }
      else if (primitive.isString()) {
        return new StringValue(primitive.getAsString());
      }
    }
    throw new IOException("Cannot convert value: unsupported JSON value " + node.toString());
  }

  /**
   * Converts the given {@code JsonElement} to a tuple.
   *
   * @param node the {@code JsonElement} to convert
   * @return the tuple value
   */
  private static TupleValue getTupleValue(JsonElement node) throws IOException {
    List<Value> values = new ArrayList<>();
    JsonArray jsonArray = node.getAsJsonArray();
    for (int i = 0; i < jsonArray.size(); i++) {
      values.add(getValue(jsonArray.get(i)));
    }
    return new TupleValue(values.toArray(new Value[0]));
  }

  /**
   * Converts the given {@code JsonElement} to a record.
   *
   * @param node the {@code JsonElement} to convert
   * @return the record value
   */
  private static RecordValue getRecordValue(JsonElement node) throws IOException {
    List<UniqueString> keys = new ArrayList<>();
    List<Value> values = new ArrayList<>();
    Iterator<Map.Entry<String, JsonElement>> iterator = node.getAsJsonObject().entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<String, JsonElement> entry = iterator.next();
      keys.add(UniqueString.uniqueStringOf(entry.getKey()));
      values.add(getValue(entry.getValue()));
    }
    return new RecordValue(keys.toArray(new UniqueString[0]), values.toArray(new Value[0]), false);
  }
}
