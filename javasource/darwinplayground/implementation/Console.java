package darwinplayground.implementation;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;
import com.mendix.thirdparty.org.json.JSONArray;
import com.mendix.thirdparty.org.json.JSONObject;

/** What happens on the console page: pick an operation, switch the route, keep the preview current. */
public final class Console {

	private Console() {
	}

	/** First fill of a new request, and removal of files that earlier visits left behind. */
	public static void init(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		long yesterday = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
		for (String entity : new String[] { "UploadFile", "ResponseFile", "SpecUpload" }) {
			List<IMendixObject> old = Core
					.createXPathQuery("//" + Mx.M + entity + "[createdDate < " + yesterday + "]").execute(c);
			Core.delete(c, old);
		}
		Mx.set(c, request, "Url", base(c, request, settings) + "/v2/nodes/2000");
		header(c, request, 0, "Accept", "application/json", "Spec", true);
		refresh(c, request, settings);
	}

	/** Copies the chosen operation into the request. Sign-in headers stay. */
	public static void applyOperation(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		IMendixObject op = Mx.ref(c, request, "Request_Operation");
		if (op == null) {
			return;
		}
		String path = Mx.str(c, op, "Path");
		String method = Mx.str(c, op, "HttpMethod");
		JSONObject definition = new JSONObject(Mx.str(c, op, "Definition"));

		Core.delete(c, Mx.rows(c, request, "ParamRow"));
		Core.delete(c, Mx.rows(c, request, "FieldRow"));
		List<IMendixObject> drop = new ArrayList<>();
		for (IMendixObject h : Mx.rows(c, request, "HeaderRow")) {
			if (!Mx.str(c, h, "Source").equals("SignIn")) {
				drop.add(h);
			}
		}
		Core.delete(c, drop);
		clearResponse(c, request);

		// the login call goes straight to Darwin; other operations keep the chosen route
		if (path.endsWith("/auth") && path.length() <= 8) {
			Mx.set(c, request, "Route", "Direct");
		}
		dropOtherRouteHeaders(c, request);
		Mx.set(c, request, "HttpMethod", method);
		Mx.set(c, request, "Url", base(c, request, settings) + path);
		Mx.set(c, request, "TargetUrl", Mx.cut(base(c, request, settings), 1000));
		Mx.set(c, request, "BodyType", definition.getString("bodyType"));
		Mx.set(c, request, "JsonBody", definition.getString("json"));

		int sort = 0;
		header(c, request, sort++, "Accept", "application/json", "Spec", true);
		JSONArray params = definition.getJSONArray("params");
		for (int i = 0; i < params.length(); i++) {
			JSONObject p = params.getJSONObject(i);
			boolean required = p.getBoolean("required");
			if (p.getString("in").equals("header")) {
				header(c, request, sort++, p.getString("name"), "", "Spec", required);
				continue;
			}
			IMendixObject row = Mx.newRow(c, request, "ParamRow", i);
			Mx.set(c, row, "Name", Mx.cut(p.getString("name"), 200));
			Mx.set(c, row, "Location", p.getString("in"));
			Mx.set(c, row, "Info", info(p.getString("in"), p.getString("type"), p.getString("description")));
			Mx.set(c, row, "Required", required);
			Mx.set(c, row, "Enabled", required);
			Mx.set(c, row, "Value", "");
		}
		JSONArray fields = definition.getJSONArray("fields");
		for (int i = 0; i < fields.length(); i++) {
			JSONObject f = fields.getJSONObject(i);
			boolean required = f.getBoolean("required");
			boolean file = f.getString("type").equals("File");
			IMendixObject row = Mx.newRow(c, request, "FieldRow", i);
			Mx.set(c, row, "Name", Mx.cut(f.getString("name"), 200));
			Mx.set(c, row, "FieldType", f.getString("type"));
			Mx.set(c, row, "Info", info(f.getString("type").toLowerCase(), f.getString("dataType"),
					f.getString("description")));
			Mx.set(c, row, "Required", required);
			// an optional file is sent only when you tick it; the other fields when they are required or pre-filled
			Mx.set(c, row, "Enabled", required || (!file && !f.getString("value").isEmpty()));
			Mx.set(c, row, "Value", f.getString("value"));
		}
		newUploadFile(c, request);
		refresh(c, request, settings);
	}

	private static String info(String where, String type, String description) {
		String s = where + (type.isEmpty() || type.equals(where) ? "" : " · " + type);
		return Mx.cut(description.isEmpty() ? s : s + " · " + description, 220);
	}

	/** A fresh, empty file for the multipart part. */
	static void newUploadFile(IContext c, IMendixObject request) throws Exception {
		IMendixObject file = Core.instantiate(c, Mx.M + "UploadFile");
		Core.commit(c, file);
		Mx.set(c, request, Mx.M + "Request_UploadFile", file.getId());
	}

	static void header(IContext c, IMendixObject request, int sort, String key, String value, String source,
			boolean enabled) {
		IMendixObject row = Mx.newRow(c, request, "HeaderRow", sort);
		Mx.set(c, row, "Key", Mx.cut(key, 500));
		Mx.set(c, row, "Value", value);
		Mx.set(c, row, "Source", source);
		Mx.set(c, row, "Enabled", enabled);
	}

	/** Gateway or Darwin direct: refresh() moves the URL to the other base address. */
	public static void switchRoute(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		dropOtherRouteHeaders(c, request);
		refresh(c, request, settings);
	}

	/**
	 * TargetUrl is the base address the URL was built on. When the route or the settings give another one, the URL
	 * moves along; a URL typed for some other server is left alone.
	 */
	private static void rebase(IContext c, IMendixObject request, IMendixObject settings) {
		String from = Mx.str(c, request, "TargetUrl");
		String to = base(c, request, settings);
		String url = Mx.str(c, request, "Url");
		if (!from.isEmpty() && !from.equals(to) && url.startsWith(from)) {
			String rest = url.substring(from.length());
			if (rest.isEmpty() || rest.startsWith("/") || rest.startsWith("?")) {
				Mx.set(c, request, "Url", to + rest);
			}
		}
		Mx.set(c, request, "TargetUrl", Mx.cut(to, 1000));
	}

	private static void dropOtherRouteHeaders(IContext c, IMendixObject request) {
		boolean direct = Mx.str(c, request, "Route").equals("Direct");
		List<IMendixObject> drop = new ArrayList<>();
		for (IMendixObject h : Mx.rows(c, request, "HeaderRow")) {
			if (Mx.str(c, h, "Source").equals("SignIn")
					&& Mx.str(c, h, "Key").equalsIgnoreCase("OTCSTicket") != direct) {
				drop.add(h);
			}
		}
		Core.delete(c, drop);
	}

	static String base(IContext c, IMendixObject request, IMendixObject settings) {
		return Mx.str(c, request, "Route").equals("Direct")
				? trim(Mx.str(c, settings, "DarwinBaseUrl")) + "/api"
				: trim(Mx.str(c, settings, "GatewayBaseUrl"));
	}

	static String trim(String url) {
		return url.trim().replaceAll("/+$", "");
	}

	static void clearResponse(IContext c, IMendixObject request) {
		Mx.set(c, request, "HasResponse", false);
		Mx.set(c, request, "HasFile", false);
		Mx.set(c, request, "StatusText", "");
		Mx.set(c, request, "ResponseBody", "");
		Mx.set(c, request, "ResponseHeaders", "");
		Mx.set(c, request, "SentRequest", "");
		Mx.set(c, request, "Meta", "");
	}

	/** Rebuilds the preview, the URL hint, the header target and the token states. */
	public static void refresh(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		Auth.dropStaleTokens(c, request, settings);
		rebase(c, request, settings);
		RequestModel model = RequestModel.read(c, request);
		Mx.set(c, request, "Preview", model.preview(Mx.bool(c, request, "WireFormat")));

		String hint;
		boolean warning = true;
		if (!model.missing.isEmpty()) {
			hint = "Fill in " + String.join(", ", model.missing) + " under URL parameters.";
		} else if (model.fileMissing) {
			hint = "A file field is ticked but not sent: choose a file and pick Multipart on the Body tab.";
		} else {
			warning = false;
			hint = "Query parameters are sent when they are ticked; typing a value ticks them.";
		}
		Mx.set(c, request, "Hint", Mx.cut(hint, 1000));
		Mx.set(c, request, "HintIsWarning", warning);
		Mx.set(c, request, "TargetName", Mx.str(c, settings, "Name"));
		Mx.set(c, request, "OtdsUrl", Mx.str(c, settings, "OtdsUrl").trim());
		Mx.set(c, request, "OtdsState", state(c, request, "OtdsTicket", "OtdsExpires"));
		Mx.set(c, request, "IgamState", state(c, request, "IgamToken", "IgamExpires"));
		Mx.set(c, request, "OtcsState", state(c, request, "OtcsTicket", "OtcsExpires"));
	}

	private static String state(IContext c, IMendixObject request, String token, String expires) {
		Date until = Mx.date(c, request, expires);
		if (Mx.str(c, request, token).isEmpty() || until == null) {
			return "none";
		}
		long minutes = (until.getTime() - System.currentTimeMillis() + 59_000) / 60_000;
		return minutes > 0 ? "valid " + minutes + " min" : "expired";
	}
}
