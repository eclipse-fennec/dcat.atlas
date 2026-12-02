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
package org.eclipse.fennec.dcat.atlas.rest;

import org.eclipse.fennec.dcat.atlas.api.access.Caller;
import org.eclipse.fennec.dcat.atlas.rest.helper.CallerHeader;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ServiceScope;
import org.osgi.service.jakartars.whiteboard.annotations.RequireJakartarsWhiteboard;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsName;
import org.osgi.service.jakartars.whiteboard.propertytypes.JakartarsResource;
import org.osgi.service.servlet.whiteboard.annotations.RequireHttpWhiteboard;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Which caller the portal makes of this request.
 *
 * <h2>Why a client cannot work this out for itself</h2>
 *
 * The identity a write is stamped with is configured on the client, read from a header name
 * configured on the portal, and may be overwritten in between by a gateway. None of those
 * disagreements is refused: a header the portal does not read leaves the caller
 * {@link Caller#ANONYMOUS}, so the writes succeed, nothing is stamped, and a client asking
 * which resources it manages is answered an empty collection — which is also what it is
 * answered when it has published nothing at all. This endpoint is how the two are told apart.
 *
 * <h2>What it reports</h2>
 *
 * {@code system} is the identity, or {@code null} for an anonymous caller. {@code header} is
 * the name this deployment reads, which is the half the client cannot guess: with it, a
 * client that sent an identity and is told {@code null} can say whether it used the wrong
 * name or whether the header never arrived.
 * <p>
 * It reports and does not guard — an anonymous caller is answered {@code 200} with no
 * identity, not {@code 403}. Nor does it say whether an identity may write any particular
 * resource; that is the store's decision, per resource, on the write itself.
 */
@RequireJakartarsWhiteboard
@RequireHttpWhiteboard
@JakartarsResource
@JakartarsName("WhoAmIResource")
@Component(name = "WhoAmIResource", service = WhoAmIResource.class, scope = ServiceScope.PROTOTYPE)
@Path("/whoami")
public class WhoAmIResource {

	static final String JSON = "application/json";

	/**
	 * The same component the admin resources stamp from, so what this answers is what a
	 * write would actually record, rather than a second reading of the same configuration.
	 */
	@Reference
	CallerHeader callerHeader;

	@GET
	@Produces({ JSON })
	public Response whoAmI(@Context HttpHeaders headers) {
		Caller caller = callerHeader.of(headers);
		String body = "{\"system\":" + json(caller.system()) + ",\"header\":" + json(callerHeader.name()) + "}";
		return Response.ok(body).type(MediaType.APPLICATION_JSON).build();
	}

	/**
	 * A JSON string literal, or {@code null}.
	 * <p>
	 * The identity is whatever arrived in a header, so it is escaped rather than pasted in:
	 * an unescaped quote would break the document the client parses, which is a worse
	 * failure than the misconfiguration this endpoint exists to report. Hand-written
	 * because two fields do not justify a JSON library on this bundle's buildpath — the
	 * same reasoning the OpenAPI resource records for its pretty-printer.
	 */
	private static String json(String value) {
		if (value == null) {
			return "null";
		}
		StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
			case '"' -> escaped.append("\\\"");
			case '\\' -> escaped.append("\\\\");
			case '\b' -> escaped.append("\\b");
			case '\f' -> escaped.append("\\f");
			case '\n' -> escaped.append("\\n");
			case '\r' -> escaped.append("\\r");
			case '\t' -> escaped.append("\\t");
			default -> {
				if (c < 0x20) {
					escaped.append("\\u%04x".formatted((int) c));
				} else {
					escaped.append(c);
				}
			}
			}
		}
		return escaped.append('"').toString();
	}
}
