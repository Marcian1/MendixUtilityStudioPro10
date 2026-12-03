package darwinplayground.implementation;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;
import com.mendix.thirdparty.org.json.JSONArray;
import com.mendix.thirdparty.org.json.JSONObject;

/** Reads an OpenAPI 3 document (YAML or JSON) and replaces the Operation catalog with its operations. */
public final class SpecImporter {

	private static final String BUNDLED = "darwinplayground/content-server-rest-api-2.1.0.yaml";
	private static final String[] METHODS = { "get", "head", "post", "put", "patch", "delete" };
	private static final Pattern CODE_BLOCK = Pattern.compile("```\\s*(\\{.*?\\})\\s*```", Pattern.DOTALL);
	private static final Pattern BODY_FIELD = Pattern.compile("['\"`]body['\"`]");
	private static final Pattern PATH_NAME = Pattern.compile("\\{([^}]+)\\}");

	private SpecImporter() {
	}

	/** @param upload a FileDocument with the spec, or null for the spec that ships with the module */
	public static long importSpec(IContext c, IMendixObject upload) throws Exception {
		try (InputStream in = upload != null ? Core.getFileDocumentContent(c, upload)
				: new FileInputStream(new File(Core.getConfiguration().getResourcesPath(), BUNDLED))) {
			if (in == null) {
				throw new IllegalStateException("The uploaded file is empty.");
			}
			return load(c, new InputStreamReader(in, StandardCharsets.UTF_8));
		}
	}

	private static long load(IContext c, Reader reader) throws Exception {
		LoaderOptions options = new LoaderOptions();
		options.setCodePointLimit(40 * 1024 * 1024);
		options.setAllowDuplicateKeys(true);
		options.setMaxAliasesForCollections(1000);
		Object document = new Yaml(new SafeConstructor(options)).load(reader);
		Map<String, Object> root = map(document);
		Map<String, Object> paths = map(root.get("paths"));
		if (paths.isEmpty()) {
			throw new IllegalStateException("This is not an OpenAPI document: it has no paths.");
		}

		List<IMendixObject> operations = new ArrayList<>();
		for (Map.Entry<String, Object> path : paths.entrySet()) {
			Map<String, Object> item = map(resolve(root, path.getValue()));
			for (String method : METHODS) {
				if (item.containsKey(method)) {
					operations.add(operation(c, root, path.getKey().trim(), method, item));
				}
			}
		}
		operations.sort(Comparator.comparing((IMendixObject o) -> Mx.str(c, o, "Tag"))
				.thenComparing(o -> Mx.str(c, o, "Path")));

		List<IMendixObject> old = Core.createXPathQuery("//" + Mx.M + "Operation").execute(c);
		Core.delete(c, old);
		Core.commit(c, operations);
		return operations.size();
	}

	private static IMendixObject operation(IContext c, Map<String, Object> root, String path, String method,
			Map<String, Object> item) {
		Map<String, Object> op = map(item.get(method));
		String summary = text(op.get("summary")).trim();
		String description = text(op.get("description"));
		List<Object> tags = list(op.get("tags"));
		String tag = tags.isEmpty() ? "other" : text(tags.get(0));
		String verb = method.toUpperCase();

		JSONObject definition = new JSONObject();
		definition.put("params", params(root, path, item, op));
		body(root, op, description, definition);

		IMendixObject o = Core.instantiate(c, Mx.M + "Operation");
		Mx.set(c, o, "HttpMethod", verb);
		Mx.set(c, o, "Path", Mx.cut(path, 500));
		Mx.set(c, o, "Summary", Mx.cut(summary, 500));
		Mx.set(c, o, "Tag", Mx.cut(tag, 100));
		boolean deprecated = Boolean.TRUE.equals(op.get("deprecated"));
		Mx.set(c, o, "Caption", Mx.cut(verb + " " + path + (summary.isEmpty() ? "" : " – " + summary)
				+ (deprecated ? " (deprecated)" : "") + "  [" + tag + "]", 900));
		Mx.set(c, o, "Description", description);
		Mx.set(c, o, "Definition", definition.toString());
		return o;
	}

	// ---------------------------------------------------------------- parameters

	private static JSONArray params(Map<String, Object> root, String path, Map<String, Object> item,
			Map<String, Object> op) {
		Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
		for (Object source : new Object[] { item.get("parameters"), op.get("parameters") }) {
			for (Object raw : list(source)) {
				Map<String, Object> p = map(resolve(root, raw));
				if (!text(p.get("name")).isEmpty()) {
					byKey.put(text(p.get("in")) + ":" + text(p.get("name")), p);
				}
			}
		}
		// every {name} in the path is a parameter, declared or not
		Matcher m = PATH_NAME.matcher(path);
		while (m.find()) {
			if (!byKey.containsKey("path:" + m.group(1))) {
				Map<String, Object> p = new LinkedHashMap<>();
				p.put("name", m.group(1));
				p.put("in", "path");
				byKey.put("path:" + m.group(1), p);
			}
		}
		List<JSONObject> result = new ArrayList<>();
		for (Map<String, Object> p : byKey.values()) {
			String in = text(p.get("in"));
			if (!in.equals("path") && !in.equals("query") && !in.equals("header")) {
				continue;
			}
			Map<String, Object> schema = map(resolve(root, p.get("schema")));
			JSONObject json = new JSONObject();
			json.put("name", text(p.get("name")));
			json.put("in", in);
			json.put("type", text(schema.get("type")));
			json.put("description", oneLine(text(p.get("description"))));
			json.put("required", in.equals("path") || Boolean.TRUE.equals(p.get("required")));
			result.add(json);
		}
		// path parameters first (in path order), then required query parameters, then the rest
		result.sort(Comparator.comparingInt((JSONObject j) -> {
			if (j.getString("in").equals("path")) {
				return path.indexOf("{" + j.getString("name") + "}");
			}
			return j.getBoolean("required") ? 10000 : 20000;
		}));
		return new JSONArray(result);
	}

	// ---------------------------------------------------------------- body

	private static void body(Map<String, Object> root, Map<String, Object> op, String description,
			JSONObject definition) {
		Map<String, Object> content = map(map(resolve(root, op.get("requestBody"))).get("content"));
		String form = "application/x-www-form-urlencoded";
		String multipart = "multipart/form-data";
		String type = content.containsKey(form) ? "Form"
				: content.containsKey(multipart) ? "Multipart"
						: content.isEmpty() ? "NoBody" : "Json";

		JSONArray fields = new JSONArray();
		String json = "";
		if (type.equals("Json")) {
			Object media = content.values().iterator().next();
			json = sample(root, map(media).get("schema"), 0).toString();
		} else if (!type.equals("NoBody")) {
			Map<String, Object> media = map(content.get(type.equals("Form") ? form : multipart));
			Map<String, Object> schema = map(resolve(root, media.get("schema")));
			List<Object> required = list(schema.get("required"));
			Map<String, Object> properties = new LinkedHashMap<>(map(schema.get("properties")));
			// a multipart variant of a form body brings the file part
			if (type.equals("Form") && content.containsKey(multipart)) {
				Map<String, Object> other = map(resolve(root, map(content.get(multipart)).get("schema")));
				map(other.get("properties")).forEach(properties::putIfAbsent);
			}
			// Darwin's usual way is one field "body" holding JSON; many operations only say so in their description
			if (!properties.containsKey("body") && BODY_FIELD.matcher(description).find()) {
				Map<String, Object> bodyField = new LinkedHashMap<>();
				bodyField.put("description", "JSON string with the values. The fields below are the single-value alternative.");
				bodyField.put("type", "string");
				fields.put(field(root, "body", bodyField, required, description));
			}
			for (Map.Entry<String, Object> e : properties.entrySet()) {
				fields.put(field(root, e.getKey(), map(resolve(root, e.getValue())), required, description));
			}
		}
		// the fields people use come first: body, the file, then the required ones (the page shows the first ten)
		List<JSONObject> ordered = new ArrayList<>();
		for (int i = 0; i < fields.length(); i++) {
			ordered.add(fields.getJSONObject(i));
		}
		ordered.sort(Comparator.comparingInt((JSONObject f) -> f.getString("name").equals("body") ? 0
				: f.getString("type").equals("File") ? 1 : f.getBoolean("required") ? 2 : 3));
		fields = new JSONArray(ordered);
		definition.put("bodyType", type);
		definition.put("fields", fields);
		definition.put("json", json);
	}

	private static JSONObject field(Map<String, Object> root, String name, Map<String, Object> schema,
			List<Object> required, String operationDescription) {
		String type = text(schema.get("type"));
		boolean file = "binary".equals(text(schema.get("format"))) || type.equals("file") || name.equals("file");
		boolean json = !file && (name.equals("body") || type.equals("object") || type.equals("array"));

		String value = text(schema.get("default"));
		if (value.isEmpty()) {
			value = text(schema.get("example"));
		}
		if (value.isEmpty() && name.equals("body")) {
			Matcher m = CODE_BLOCK.matcher(operationDescription);
			value = m.find() ? m.group(1).trim() : "{}";
		}
		JSONObject f = new JSONObject();
		f.put("name", name);
		f.put("type", file ? "File" : json ? "Json" : "Text");
		f.put("dataType", type);
		f.put("description", oneLine(text(schema.get("description"))));
		f.put("required", required.contains(name) || name.equals("body"));
		f.put("value", file ? "" : value);
		return f;
	}

	/** A skeleton for a JSON body, from its schema. */
	private static Object sample(Map<String, Object> root, Object rawSchema, int depth) {
		Map<String, Object> schema = map(resolve(root, rawSchema));
		switch (text(schema.get("type"))) {
		case "string":
			return "";
		case "integer":
		case "number":
			return 0;
		case "boolean":
			return false;
		case "array":
			JSONArray a = new JSONArray();
			if (depth < 3) {
				a.put(sample(root, schema.get("items"), depth + 1));
			}
			return a;
		default:
			JSONObject o = new JSONObject();
			if (depth < 3) {
				map(schema.get("properties")).forEach((k, v) -> o.put(k, sample(root, v, depth + 1)));
			}
			return o;
		}
	}

	// ---------------------------------------------------------------- YAML helpers

	private static Object resolve(Map<String, Object> root, Object node) {
		for (int hop = 0; hop < 10; hop++) {
			String ref = text(map(node).get("$ref"));
			if (!ref.startsWith("#/")) {
				return node;
			}
			Object target = root;
			for (String part : ref.substring(2).split("/")) {
				target = map(target).get(part.replace("~1", "/").replace("~0", "~"));
			}
			node = target;
		}
		return node;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> map(Object o) {
		if (o instanceof Map) {
			Map<String, Object> result = new LinkedHashMap<>();
			((Map<Object, Object>) o).forEach((k, v) -> result.put(String.valueOf(k), v));
			return result;
		}
		return new LinkedHashMap<>();
	}

	@SuppressWarnings("unchecked")
	private static List<Object> list(Object o) {
		return o instanceof List ? (List<Object>) o : new ArrayList<>();
	}

	private static String text(Object o) {
		return o == null || o instanceof Map || o instanceof List ? "" : String.valueOf(o);
	}

	private static String oneLine(String s) {
		return Mx.cut(s.replaceAll("\\s+", " ").trim(), 300);
	}
}
