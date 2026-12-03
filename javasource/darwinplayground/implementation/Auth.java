package darwinplayground.implementation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.mendix.core.Core;
import com.mendix.systemwideinterfaces.core.IContext;
import com.mendix.systemwideinterfaces.core.IMendixObject;
import com.mendix.thirdparty.org.json.JSONObject;

/**
 * Sign-in, the same steps as the Atlas Light Darwin playground: an OTDS ticket (fetched by the browser) with an IGAM
 * access token for the gateway, or a service account ticket for Darwin itself. Tokens are kept on the request until
 * they expire, and dropped when the settings change.
 */
public final class Auth {

	private static final long OTDS_MINUTES = 30;
	private static final long OTCS_MINUTES = 30;

	private Auth() {
	}

	// ---------------------------------------------------------------- used by the page's buttons

	/** The browser fetched an OTDS ticket. */
	public static void setOtdsTicket(IContext c, IMendixObject request, IMendixObject settings, String ticket)
			throws Exception {
		dropStaleTokens(c, request, settings);
		Mx.set(c, request, "OtdsTicket", ticket);
		Mx.set(c, request, "OtdsExpires", inSeconds(OTDS_MINUTES * 60));
		setHeader(c, request, "OTDSTicket", ticket);
		Console.refresh(c, request, settings);
	}

	/** @return "" or what went wrong */
	public static String getIgamToken(IContext c, IMendixObject request, IMendixObject settings) {
		try {
			dropStaleTokens(c, request, settings);
			// the button always asks for a new token, even if the old one still looks valid
			Mx.set(c, request, "IgamToken", "");
			ensureIgam(c, request, settings);
			setHeader(c, request, "Authorization", "Bearer " + Mx.str(c, request, "IgamToken"));
			Console.refresh(c, request, settings);
			return "";
		} catch (Exception e) {
			return "IGAM token: " + message(e);
		}
	}

	/** @return "" or what went wrong */
	public static String getServiceTicket(IContext c, IMendixObject request, IMendixObject settings) {
		try {
			dropStaleTokens(c, request, settings);
			// the button always asks for a new ticket, even if the old one still looks valid
			Mx.set(c, request, "OtcsTicket", "");
			ensureServiceTicket(c, request, settings);
			setHeader(c, request, "OTCSTicket", Mx.str(c, request, "OtcsTicket"));
			Console.refresh(c, request, settings);
			return "";
		} catch (Exception e) {
			return "Service ticket: " + message(e);
		}
	}

	// ---------------------------------------------------------------- used by Send

	/** Puts the headers the chosen route needs on the request, fetching what is missing or expired. */
	static void signIn(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		dropStaleTokens(c, request, settings);
		boolean login = Mx.str(c, request, "HttpMethod").equals("POST")
				&& Mx.str(c, request, "Url").replaceAll("\\?.*$", "").endsWith("/v1/auth");
		if (!Mx.bool(c, request, "AutoSignIn") || login) {
			return;
		}
		if (Mx.str(c, request, "Route").equals("Direct")) {
			ensureServiceTicket(c, request, settings);
			setHeader(c, request, "OTCSTicket", Mx.str(c, request, "OtcsTicket"));
		} else {
			// the OTDS ticket comes from the browser, before Send reaches the server
			if (valid(c, request, "OtdsTicket", "OtdsExpires")) {
				setHeader(c, request, "OTDSTicket", Mx.str(c, request, "OtdsTicket"));
			}
			ensureIgam(c, request, settings);
			setHeader(c, request, "Authorization", "Bearer " + Mx.str(c, request, "IgamToken"));
		}
	}

	/** Tokens belong to the settings they were issued with. */
	static void dropStaleTokens(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		StringBuilder all = new StringBuilder();
		for (String name : new String[] { "GatewayBaseUrl", "OtdsUrl", "IgamTokenUrl", "IgamMethod", "IgamScope", "IgamGrantType",
				"IgamClientCredentials", "IgamClientId", "IgamAudience", "IgamAssertionType", "IgamPrivateKeyPem",
				"IgamCertificatePem", "DarwinBaseUrl", "ServiceAccountName", "ServiceAccountPassword" }) {
			all.append(Mx.str(c, settings, name)).append('\n');
		}
		String key = Base64.getEncoder().encodeToString(
				MessageDigest.getInstance("SHA-256").digest(all.toString().getBytes(StandardCharsets.UTF_8)));
		String previous = Mx.str(c, request, "TokenKey");
		if (!key.equals(previous)) {
			if (!previous.isEmpty()) {
				for (String name : new String[] { "OtdsTicket", "IgamToken", "OtcsTicket" }) {
					Mx.set(c, request, name, "");
				}
				List<IMendixObject> signIn = new ArrayList<>();
				for (IMendixObject h : Mx.rows(c, request, "HeaderRow")) {
					if (Mx.str(c, h, "Source").equals("SignIn")) {
						signIn.add(h);
					}
				}
				Core.delete(c, signIn);
			}
			Mx.set(c, request, "TokenKey", key);
		}
	}

	// ---------------------------------------------------------------- the three identity calls

	private static void ensureIgam(IContext c, IMendixObject request, IMendixObject settings) throws Exception {
		if (valid(c, request, "IgamToken", "IgamExpires")) {
			return;
		}
		String url = required(c, settings, "IgamTokenUrl", "the IGAM token URL");
		String grant = Mx.str(c, settings, "IgamGrantType").trim();
		String scope = Mx.str(c, settings, "IgamScope").trim();
		url += (url.contains("?") ? "&" : "?") + "grant_type=" + RequestModel.encode(grant) + "&scope="
				+ RequestModel.encode(scope);

		HttpRequest.Builder call;
		if (Mx.str(c, settings, "IgamMethod").equals("Certificate")) {
			String jwt = clientAssertion(c, settings);
			url += "&client_assertion_type=" + RequestModel.encode(Mx.str(c, settings, "IgamAssertionType").trim())
					+ "&client_assertion=" + jwt + "&assertion=" + jwt;
			call = HttpRequest.newBuilder(URI.create(url));
		} else {
			call = HttpRequest.newBuilder(URI.create(url)).header("Authorization",
					"Basic " + required(c, settings, "IgamClientCredentials", "the IGAM client credentials"));
		}
		call.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.noBody());

		JSONObject answer = send(c, settings, call);
		String token = answer.optString("access_token");
		if (token.isEmpty()) {
			throw new IllegalStateException("the answer has no access_token: " + Mx.cut(answer.toString(), 300));
		}
		Mx.set(c, request, "IgamToken", token);
		Mx.set(c, request, "IgamExpires", inSeconds(Math.max(60, answer.optLong("expires_in", Long.valueOf(3600)) - 30)));
	}

	private static void ensureServiceTicket(IContext c, IMendixObject request, IMendixObject settings)
			throws Exception {
		if (valid(c, request, "OtcsTicket", "OtcsExpires")) {
			return;
		}
		String url = Console.trim(required(c, settings, "DarwinBaseUrl", "the Darwin base URL")) + "/api/v1/auth";
		HttpRequest.Builder call = HttpRequest.newBuilder(URI.create(url));
		String user = Mx.str(c, settings, "ServiceAccountName");
		if (user.isEmpty()) {
			// Windows single sign-on setups answer without credentials
			call.POST(HttpRequest.BodyPublishers.noBody());
		} else {
			call.header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers
					.ofString("username=" + RequestModel.encode(user) + "&password="
							+ RequestModel.encode(Mx.str(c, settings, "ServiceAccountPassword"))));
		}
		String ticket = send(c, settings, call).optString("ticket");
		if (ticket.isEmpty()) {
			throw new IllegalStateException("the answer has no ticket");
		}
		Mx.set(c, request, "OtcsTicket", ticket);
		Mx.set(c, request, "OtcsExpires", inSeconds(OTCS_MINUTES * 60));
	}

	private static JSONObject send(IContext c, IMendixObject settings, HttpRequest.Builder call) throws Exception {
		Duration timeout = Duration.ofSeconds(Math.max(1, Mx.num(c, settings, "TimeoutSeconds", 60)));
		HttpRequest request = call.timeout(timeout).header("Accept", "application/json").build();
		HttpResponse<String> response = HttpClient.newBuilder().connectTimeout(timeout).build().send(request,
				HttpResponse.BodyHandlers.ofString());
		if (response.statusCode() / 100 != 2) {
			throw new IllegalStateException("HTTP " + response.statusCode() + " from " + request.uri().getPath()
					+ ": " + Mx.cut(response.body(), 300));
		}
		return new JSONObject(response.body());
	}

	/** A signed JWT (RS256) that proves who the client is. */
	private static String clientAssertion(IContext c, IMendixObject settings) throws Exception {
		String pem = required(c, settings, "IgamPrivateKeyPem", "the private key");
		if (pem.contains("BEGIN RSA PRIVATE KEY")) {
			throw new IllegalStateException("the private key is PKCS#1; paste it as PKCS#8 (BEGIN PRIVATE KEY)");
		}
		PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pemBytes(pem)));
		String client = required(c, settings, "IgamClientId", "the client ID");

		JSONObject header = new JSONObject().put("alg", "RS256").put("typ", "JWT");
		String certificate = Mx.str(c, settings, "IgamCertificatePem").trim();
		if (!certificate.isEmpty()) {
			header.put("x5t", url64(MessageDigest.getInstance("SHA-1").digest(pemBytes(certificate))));
		}
		long now = System.currentTimeMillis() / 1000;
		JSONObject claims = new JSONObject().put("iss", client).put("sub", client)
				.put("aud", Mx.str(c, settings, "IgamAudience").trim()).put("iat", now).put("nbf", now)
				.put("exp", now + 3600).put("jti", UUID.randomUUID().toString());

		String unsigned = url64(header.toString().getBytes(StandardCharsets.UTF_8)) + "."
				+ url64(claims.toString().getBytes(StandardCharsets.UTF_8));
		Signature signature = Signature.getInstance("SHA256withRSA");
		signature.initSign(key);
		signature.update(unsigned.getBytes(StandardCharsets.US_ASCII));
		return unsigned + "." + url64(signature.sign());
	}

	private static byte[] pemBytes(String pem) {
		return Base64.getMimeDecoder().decode(pem.replaceAll("-----[^-]+-----", "").replace("\\n", "")
				.replaceAll("\\s", ""));
	}

	private static String url64(byte[] bytes) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	// ---------------------------------------------------------------- helpers

	static void setHeader(IContext c, IMendixObject request, String key, String value) {
		if (value.isEmpty()) {
			return;
		}
		int sort = 0;
		for (IMendixObject h : Mx.rows(c, request, "HeaderRow")) {
			sort = Math.max(sort, Mx.num(c, h, "Sort", 0));
			if (Mx.str(c, h, "Key").equalsIgnoreCase(key)) {
				Mx.set(c, h, "Value", value);
				Mx.set(c, h, "Enabled", true);
				Mx.set(c, h, "Source", "SignIn");
				return;
			}
		}
		Console.header(c, request, sort + 1, key, value, "SignIn", true);
	}

	private static boolean valid(IContext c, IMendixObject request, String token, String expires) {
		Date until = Mx.date(c, request, expires);
		return !Mx.str(c, request, token).isEmpty() && until != null && until.getTime() > System.currentTimeMillis();
	}

	private static String required(IContext c, IMendixObject settings, String name, String what) {
		String value = Mx.str(c, settings, name).trim();
		if (value.isEmpty()) {
			throw new IllegalStateException("fill in " + what + " in Settings");
		}
		return value;
	}

	private static Date inSeconds(long seconds) {
		return new Date(System.currentTimeMillis() + seconds * 1000);
	}

	static String message(Exception e) {
		Throwable t = e;
		while (t.getMessage() == null && t.getCause() != null) {
			t = t.getCause();
		}
		if (t instanceof java.net.ConnectException) {
			return "could not connect. Is the server running at that address?";
		}
		if (t instanceof java.net.http.HttpTimeoutException) {
			return "timed out. Raise the timeout in Settings if the server is just slow.";
		}
		return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
	}
}
