package darwinplayground.implementation;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/** Sends the request and puts the answer on it. An error status is a normal answer. */
public final class Sender {

	private static final int SHOWN_CHARS = 200_000;
	private static final Pattern FILE_NAME = Pattern
			.compile("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
	private static final Map<Integer, String> REASONS = Map.ofEntries(Map.entry(200, "OK"), Map.entry(201, "Created"),
			Map.entry(202, "Accepted"), Map.entry(204, "No Content"), Map.entry(206, "Partial Content"),
			Map.entry(301, "Moved Permanently"), Map.entry(302, "Found"), Map.entry(304, "Not Modified"),
			Map.entry(400, "Bad Request"), Map.entry(401, "Unauthorized"), Map.entry(403, "Forbidden"),
			Map.entry(404, "Not Found"), Map.entry(405, "Method Not Allowed"), Map.entry(409, "Conflict"),
			Map.entry(415, "Unsupported Media Type"), Map.entry(429, "Too Many Requests"),
			Map.entry(500, "Internal Server Error"), Map.entry(501, "Not Implemented"), Map.entry(502, "Bad Gateway"),
			Map.entry(503, "Service Unavailable"), Map.entry(504, "Gateway Timeout"));

	private Sender() {
	}

	public static void send(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		Console.clearResponse(c, request);
		try {
			Auth.signIn(c, request, settings);
		} catch (Exception e) {
			fail(c, request, "Sign-in failed", "Nothing was sent. " + Auth.message(e));
			Console.refresh(c, request, settings);
			return;
		}
		Console.refresh(c, request, settings);

		RequestModel model = RequestModel.read(c, request);
		if (!model.missing.isEmpty()) {
			fail(c, request, "Not sent", "Fill in " + String.join(", ", model.missing) + " under URL parameters.");
			return;
		}
		if (model.fileMissing) {
			fail(c, request, "Not sent", "A file field is ticked but there is no file to send. Choose a file, press "
					+ "Attach file and keep Multipart on the Body tab, or untick the file field.");
			return;
		}
		Mx.set(c, request, "SentRequest", model.preview(false));
		long start = System.nanoTime();
		try {
			Duration timeout = Duration.ofSeconds(Math.max(1, Mx.num(c, settings, "TimeoutSeconds", 60)));
			byte[] body = model.body(c);
			HttpRequest.Builder call = HttpRequest.newBuilder(URI.create(model.url)).timeout(timeout).method(
					model.method, body == null ? HttpRequest.BodyPublishers.noBody()
							: HttpRequest.BodyPublishers.ofByteArray(body));
			for (String[] h : model.headers) {
				call.header(h[0], h[1]);
			}
			HttpResponse<byte[]> response = HttpClient.newBuilder().connectTimeout(timeout)
					.followRedirects(HttpClient.Redirect.NEVER).build()
					.send(call.build(), HttpResponse.BodyHandlers.ofByteArray());
			answer(c, request, model, response, (System.nanoTime() - start) / 1_000_000);
		} catch (IllegalArgumentException e) {
			fail(c, request, "Not sent", "The URL or a header is not allowed: " + e.getMessage());
		} catch (Exception e) {
			fail(c, request, "No answer", Auth.message(e));
		}
	}

	private static void answer(IContext c, IMendixObject request, RequestModel model,
			HttpResponse<byte[]> response, long ms) throws Exception {
		int status = response.statusCode();
		byte[] bytes = response.body();
		String type = response.headers().firstValue("content-type").orElse("");
		String disposition = response.headers().firstValue("content-disposition").orElse("");

		StringBuilder headers = new StringBuilder();
		new TreeMap<>(response.headers().map()).forEach((name, values) -> {
			if (!name.startsWith(":")) {
				values.forEach(v -> headers.append(name).append(": ").append(v).append('\n'));
			}
		});

		String lower = type.toLowerCase(Locale.ROOT);
		boolean text = lower.isEmpty() || lower.startsWith("text/") || lower.contains("json") || lower.contains("xml")
				|| lower.contains("javascript") || lower.contains("urlencoded");
		boolean file = bytes.length > 0 && (disposition.toLowerCase(Locale.ROOT).startsWith("attachment") || !text);

		String shown;
		if (bytes.length == 0) {
			shown = model.method.equals("HEAD") ? "(no body: HEAD answers with the status and headers only)"
					: "(empty body)";
		} else if (file) {
			shown = "(file of type " + (type.isEmpty() ? "unknown" : type) + ": use Download to save it)";
		} else {
			shown = new String(bytes, StandardCharsets.UTF_8);
			if (lower.contains("json")) {
				shown = pretty(shown);
			}
			if (shown.length() > SHOWN_CHARS) {
				shown = shown.substring(0, SHOWN_CHARS) + "\n… cut off here; use Download for the whole answer";
				file = true;
			}
		}
		if (file) {
			store(c, request, bytes, fileName(disposition, model.url, type));
		}

		Mx.set(c, request, "HasResponse", true);
		Mx.set(c, request, "HasFile", file);
		Mx.set(c, request, "StatusText", (status + " " + REASONS.getOrDefault(status, "")).trim());
		Mx.set(c, request, "StatusClass", status / 100);
		Mx.set(c, request, "Meta", ms + " ms · " + String.format(Locale.US, "%,d", bytes.length) + " bytes");
		Mx.set(c, request, "ResponseBody", shown);
		Mx.set(c, request, "ResponseHeaders", headers.toString().trim());
	}

	private static void fail(IContext c, IMendixObject request, String title, String detail) {
		Mx.set(c, request, "HasResponse", true);
		Mx.set(c, request, "HasFile", false);
		Mx.set(c, request, "StatusText", title);
		Mx.set(c, request, "StatusClass", 0);
		Mx.set(c, request, "Meta", "");
		Mx.set(c, request, "ResponseBody", detail);
		Mx.set(c, request, "ResponseHeaders", "");
	}

	private static void store(IContext c, IMendixObject request, byte[] bytes, String name) throws Exception {
		IMendixObject old = Mx.ref(c, request, "Request_ResponseFile");
		if (old != null) {
			Core.delete(c, old);
		}
		IMendixObject file = Core.instantiate(c, Mx.M + "ResponseFile");
		Core.commit(c, file);
		Core.storeFileDocumentContent(c, file, name, new ByteArrayInputStream(bytes));
		Mx.set(c, request, Mx.M + "Request_ResponseFile", file.getId());
	}

	private static String fileName(String disposition, String url, String type) {
		Matcher m = FILE_NAME.matcher(disposition);
		if (m.find()) {
			String name = m.group(1).trim();
			try {
				name = URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8);
			} catch (IllegalArgumentException e) {
				// a literal percent sign: keep the name as it came
			}
			return Mx.cut(name.replaceAll("[\\\\/:*?\"<>|]", "_"), 200);
		}
		String extension = type.contains("json") ? ".json" : type.contains("html") ? ".html"
				: type.contains("png") ? ".png" : type.contains("pdf") ? ".pdf" : type.startsWith("text/") ? ".txt"
						: ".bin";
		return "response" + extension;
	}

	/** Indents JSON and keeps the order of the members. */
	static String pretty(String json) {
		StringBuilder out = new StringBuilder(json.length() * 2);
		int depth = 0;
		boolean quoted = false;
		for (int i = 0; i < json.length(); i++) {
			char ch = json.charAt(i);
			if (quoted) {
				out.append(ch);
				if (ch == '\\' && i + 1 < json.length()) {
					out.append(json.charAt(++i));
				} else if (ch == '"') {
					quoted = false;
				}
				continue;
			}
			if (Character.isWhitespace(ch)) {
				continue;
			}
			if (ch == '{' || ch == '[') {
				int next = i + 1;
				while (next < json.length() && Character.isWhitespace(json.charAt(next))) {
					next++;
				}
				if (next < json.length() && json.charAt(next) == (ch == '{' ? '}' : ']')) {
					out.append(ch).append(json.charAt(next));
					i = next;
				} else {
					out.append(ch);
					newline(out, ++depth);
				}
			} else if (ch == '}' || ch == ']') {
				newline(out, --depth);
				out.append(ch);
			} else if (ch == ',') {
				out.append(ch);
				newline(out, depth);
			} else if (ch == ':') {
				out.append(": ");
			} else {
				out.append(ch);
				quoted = ch == '"';
			}
		}
		return out.toString();
	}

	private static void newline(StringBuilder out, int depth) {
		out.append('\n');
		for (int i = 0; i < depth; i++) {
			out.append("  ");
		}
	}
}
