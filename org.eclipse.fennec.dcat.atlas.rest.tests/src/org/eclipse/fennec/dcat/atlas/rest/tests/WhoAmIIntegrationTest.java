/**
 * Copyright (c) 2012 - 2026 Data In Motion and others.
 * All rights reserved.
 *
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Data In Motion - initial API and implementation
 */
package org.eclipse.fennec.dcat.atlas.rest.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.fennec.dcat.atlas.rest.tests.helper.ResourceAware;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.osgi.framework.BundleContext;
import org.osgi.test.common.annotation.InjectBundleContext;
import org.osgi.test.junit5.context.BundleContextExtension;
import org.osgi.test.junit5.service.ServiceExtension;

/**
 * What the portal makes of the caller's header, said out loud.
 * <p>
 * The identity a client writes under is configured in one place and read in another, and a
 * disagreement between them is silent: a header the portal does not read is not refused, it
 * makes the write anonymous. These tests are the endpoint that lets a client — or a deployer
 * with curl — see which of the two happened, so the cases that matter are the ones where the
 * caller believes it sent an identity and the portal saw none.
 */
@ExtendWith(BundleContextExtension.class)
@ExtendWith(ServiceExtension.class)
public class WhoAmIIntegrationTest {

	private static final String WHOAMI = "http://localhost:8185/rest/whoami";

	/** The default in {@code CallerHeaderConfig}, and what this runtime configures. */
	private static final String CALLER_HEADER = "X-Atlas-Client";

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

	@BeforeEach
	void ready(@InjectBundleContext BundleContext context) throws Exception {
		assertTrue(ResourceAware.create(context, "WhoAmIResource").waitForResource(15, TimeUnit.SECONDS),
				"WhoAmIResource should be registered within 15 seconds.");
	}

	@Test
	void theIdentityTheCallerSentComesBack() throws Exception {
		HttpResponse<String> response = get(CALLER_HEADER, "event.atlas");

		assertEquals(200, response.statusCode(), response.body());
		assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),
				"whoami should answer JSON: " + response.headers().firstValue("Content-Type"));
		assertEquals("event.atlas", field(response.body(), "system"), response.body());
	}

	@Test
	void theAnswerNamesTheHeaderItRead() throws Exception {
		// The one fact a client cannot work out for itself, and the whole point of the
		// endpoint: it can compare this against its own caller.header.
		assertEquals(CALLER_HEADER, field(get(CALLER_HEADER, "event.atlas").body(), "header"));
	}

	@Test
	void noHeaderIsNobody() throws Exception {
		HttpResponse<String> response = get(null, null);

		assertEquals(200, response.statusCode(), response.body());
		assertNull(field(response.body(), "system"), response.body());
	}

	@Test
	void aHeaderThePortalDoesNotReadIsNobody() throws Exception {
		// The misconfiguration this endpoint exists for: the client sends an identity under
		// a name nothing reads, every write it makes is anonymous, and the sweep that should
		// find its resources answers an empty collection instead.
		HttpResponse<String> response = get("X-Portal-Client", "event.atlas");

		assertEquals(200, response.statusCode(), response.body());
		assertNull(field(response.body(), "system"), response.body());
		assertEquals(CALLER_HEADER, field(response.body(), "header"), response.body());
	}

	@Test
	void aBlankIdentityIsNobody() throws Exception {
		// Caller normalises blank to null, so the answer has to as well - otherwise a client
		// would read an identity back that matches nothing it ever stamped.
		assertNull(field(get(CALLER_HEADER, "   ").body(), "system"));
	}

	@Test
	void anIdentityWithJsonInItSurvivesTheRoundTrip() throws Exception {
		// The value is whatever arrived in a header. Pasted into the answer unescaped it
		// would break the document the client parses, which is a worse failure than the one
		// this endpoint reports on.
		String awkward = "ev\"ent\\atlas";

		HttpResponse<String> response = get(CALLER_HEADER, awkward);

		assertEquals(200, response.statusCode(), response.body());
		assertEquals(awkward, field(response.body(), "system"), response.body());
	}

	private HttpResponse<String> get(String header, String value) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(WHOAMI)) //
				.timeout(Duration.ofSeconds(10)) //
				.header("Accept", "application/json") //
				.GET();
		if (header != null) {
			request.header(header, value);
		}
		return http.send(request.build(), BodyHandlers.ofString());
	}

	/**
	 * The value of a top-level string-or-null field, without a JSON parser on the test
	 * buildpath. Unescapes only what {@link #anIdentityWithJsonInItSurvivesTheRoundTrip}
	 * sends, which is enough to prove the escaping and not enough to reimplement JSON.
	 *
	 * @return the value, or {@code null} for {@code null} and for an absent field
	 */
	private static String field(String json, String name) {
		Matcher matcher = Pattern.compile("\"" + name + "\"\\s*:\\s*(null|\"((?:\\\\.|[^\"\\\\])*)\")").matcher(json);
		if (!matcher.find() || matcher.group(2) == null) {
			return null;
		}
		return matcher.group(2).replace("\\\"", "\"").replace("\\\\", "\\");
	}
}
