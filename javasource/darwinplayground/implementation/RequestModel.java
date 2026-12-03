package darwinplayground.implementation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;

/**
 * The one place that turns the Request and its rows into an HTTP request. The preview and Send both use it, so what
 * is shown is what goes out.
 */
final class RequestModel {

	static final String BOUNDARY = "----DarwinPlayground7MA4YWxkTrZu0gW";
	private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}/?&]+)\\}");
	private static final Pattern TOKEN_HEADER = Pattern.compile("(?i)OTDSTicket|OTCSTicket|Authorization");

	static final class Field {
		String name;
		String value;
		/** set for a file part */
		String fileName;
		String contentType;
		long size;
		IMendixObject file;
	}

	String method;
	String url;
	String bodyType;
	String json;
	final List<String> missing = new ArrayList<>();
	final List<String[]> headers = new ArrayList<>();
	final List<Field> fields = new ArrayList<>();
	boolean fileMissing;

	static RequestModel read(IContext c, IMendixObject request) throws Exception {
		RequestModel r = new RequestModel();
		r.method = Mx.str(c, request, "HttpMethod");
		if (r.method.isEmpty()) {
			r.method = "GET";
		}
		r.bodyType = Mx.str(c, request, "BodyType");
		r.json = Mx.str(c, request, "JsonBody");

		List<IMendixObject> params = Mx.rows(c, request, "ParamRow");
		Matcher m = PLACEHOLDER.matcher(Mx.str(c, request, "Url").trim());
		StringBuilder url = new StringBuilder();
		while (m.find()) {
			String value = "";
			for (IMendixObject p : params) {
				if (Mx.str(c, p, "Location").equals("path") && Mx.str(c, p, "Name").equals(m.group(1))) {
					value = Mx.str(c, p, "Value").trim();
				}
			}
			if (value.isEmpty()) {
				r.missing.add(m.group(1));
			}
			m.appendReplacement(url, Matcher.quoteReplacement(value.isEmpty() ? m.group() : encode(value)));
		}
		m.appendTail(url);

		String separator = url.indexOf("?") >= 0 ? "&" : "?";
		for (IMendixObject p : params) {
			if (Mx.str(c, p, "Location").equals("query") && Mx.bool(c, p, "Enabled")) {
				url.append(separator).append(encode(Mx.str(c, p, "Name"))).append('=')
						.append(encode(Mx.str(c, p, "Value")));
				separator = "&";
			}
		}
		r.url = url.toString();

		boolean hasContentType = false;
		for (IMendixObject h : Mx.rows(c, request, "HeaderRow")) {
			String key = Mx.str(c, h, "Key").trim();
			if (Mx.bool(c, h, "Enabled") && !key.isEmpty()) {
				r.headers.add(new String[] { key, Mx.str(c, h, "Value").replaceAll("[\\r\\n]+", " ").trim() });
				hasContentType |= key.equalsIgnoreCase("Content-Type");
			}
		}
		if (!hasContentType) {
			String type = r.bodyType.equals("Form") ? "application/x-www-form-urlencoded"
					: r.bodyType.equals("Multipart") ? "multipart/form-data; boundary=" + BOUNDARY
							: r.bodyType.equals("Json") ? "application/json" : null;
			if (type != null) {
				r.headers.add(new String[] { "Content-Type", type });
			}
		}

		if (r.bodyType.equals("Form") || r.bodyType.equals("Multipart")) {
			for (IMendixObject row : Mx.rows(c, request, "FieldRow")) {
				String name = Mx.str(c, row, "Name").trim();
				if (!Mx.bool(c, row, "Enabled") || name.isEmpty()) {
					continue;
				}
				Field f = new Field();
				f.name = name;
				f.value = Mx.str(c, row, "Value");
				if (Mx.str(c, row, "FieldType").equals("File")) {
					IMendixObject file = Mx.ref(c, request, "Request_UploadFile");
					if (!r.bodyType.equals("Multipart") || file == null || !Mx.bool(c, file, "HasContents")) {
						r.fileMissing = true;
						continue;
					}
					f.file = file;
					f.fileName = Mx.str(c, file, "Name");
					String guessed = URLConnection.guessContentTypeFromName(f.fileName);
					f.contentType = guessed != null ? guessed : "application/octet-stream";
					Object size = file.getValue(c, "Size");
					f.size = size instanceof Number ? ((Number) size).longValue() : 0;
				}
				r.fields.add(f);
			}
		}
		return r;
	}

	/** The bytes that are sent, or null when there is no body. */
	byte[] body(IContext c) throws IOException {
		switch (bodyType) {
		case "Json":
			return json.getBytes(StandardCharsets.UTF_8);
		case "Form":
			return formBody().getBytes(StandardCharsets.UTF_8);
		case "Multipart":
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			for (Field f : fields) {
				write(out, "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"" + quote(f.name) + "\"");
				if (f.file != null) {
					write(out, "; filename=\"" + quote(f.fileName) + "\"\r\nContent-Type: " + f.contentType
							+ "\r\n\r\n");
					try (InputStream in = Core.getFileDocumentContent(c, f.file)) {
						in.transferTo(out);
					}
				} else {
					write(out, "\r\n\r\n" + f.value);
				}
				write(out, "\r\n");
			}
			write(out, "--" + BOUNDARY + "--\r\n");
			return out.toByteArray();
		default:
			return null;
		}
	}

	/** @param wire full tokens and the encoded body; otherwise tokens are shortened and form fields listed */
	String preview(boolean wire) {
		StringBuilder s = new StringBuilder(method).append(' ').append(url).append('\n');
		for (String[] h : headers) {
			String value = h[1];
			if (!wire && TOKEN_HEADER.matcher(h[0]).matches()) {
				value = shorten(value);
			}
			s.append(h[0]).append(": ").append(value).append('\n');
		}
		if (bodyType.equals("Json")) {
			s.append('\n').append(json);
		} else if (bodyType.equals("Form")) {
			s.append('\n');
			if (wire) {
				s.append(formBody());
			} else {
				for (Field f : fields) {
					s.append(f.name).append('=').append(f.value).append('\n');
				}
				s.append("(one field per line, decoded; tick Wire format for the encoded body)");
			}
		} else if (bodyType.equals("Multipart")) {
			for (Field f : fields) {
				s.append("\n--").append(BOUNDARY).append("\nContent-Disposition: form-data; name=\"").append(f.name)
						.append('"');
				if (f.file != null) {
					s.append("; filename=\"").append(f.fileName).append("\"\nContent-Type: ").append(f.contentType)
							.append("\n\n<").append(f.size).append(" bytes of ").append(f.fileName).append('>');
				} else {
					s.append("\n\n").append(f.value);
				}
			}
			s.append("\n--").append(BOUNDARY).append("--");
		}
		return s.toString();
	}

	private String formBody() {
		StringBuilder s = new StringBuilder();
		for (Field f : fields) {
			if (s.length() > 0) {
				s.append('&');
			}
			s.append(encode(f.name)).append('=').append(encode(f.value));
		}
		return s.toString();
	}

	static String encode(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static String shorten(String value) {
		int start = value.startsWith("Bearer ") ? 7 : 0;
		return value.length() <= start + 8 ? value : value.substring(0, start + 8) + "…";
	}

	private static String quote(String s) {
		return s.replace("\\", "\\\\").replace("\"", "%22").replaceAll("[\\r\\n]", " ");
	}

	private static void write(ByteArrayOutputStream out, String s) {
		byte[] b = s.getBytes(StandardCharsets.UTF_8);
		out.write(b, 0, b.length);
	}
}
