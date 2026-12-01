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
package org.eclipse.fennec.dcat.atlas.client.impl;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.fennec.dcat.atlas.client.api.ClientConfiguration;
import org.eclipse.fennec.dcat.atlas.client.api.DcatAtlasClient;
import org.eclipse.fennec.dcat.atlas.client.api.DcatCollection;
import org.eclipse.fennec.dcat.atlas.client.api.DeleteMode;
import org.eclipse.fennec.dcat.atlas.client.api.NotFoundException;
import org.eclipse.fennec.dcat.atlas.client.api.Registration;
import org.eclipse.fennec.dcat.atlas.client.api.TransportException;

import rdf.IdentifiedResource;

import dcat.Catalog;
import dcat.DataService;
import dcat.Dataset;
import dcat.DatasetSeries;
import dcat.Distribution;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;

/**
 * The plain-Java {@link DcatAtlasClient}.
 *
 * <h2>Everything is a PUT</h2>
 *
 * Registration, membership and unlinking are all {@code PUT}/{@code DELETE} against paths
 * that name both ends, so nothing here needs to track what it has already sent. See
 * {@link DcatAtlasClient} for why {@code POST} is deliberately not exposed.
 *
 * <h2>The write Accept is {@code application/xmi}, and that is not a free choice</h2>
 *
 * The admin endpoints {@code @Produces} XMI, JSON, XML and RDF/XML — <b>not</b> Turtle. A
 * write asking for {@code text/turtle} is answered {@code 406} before the resource is even
 * entered, which looks like a rejected registration and is not one. XMI is also the only
 * response this client can parse back into an {@code EObject}, so it is what every write
 * asks for.
 * <p>
 * That costs nothing on the validation path: when a SHACL report has to be produced, the
 * portal picks its syntax from the request's {@code Accept} and falls back to
 * <b>Turtle</b> when nothing there is an RDF type it can write. So a write asking for XMI
 * still gets a Turtle report — the client does not have to send a compound {@code Accept}
 * to get a readable one.
 */
final class DcatAtlasClientImpl implements DcatAtlasClient {

	private static final Logger logger = Logger.getLogger(DcatAtlasClientImpl.class.getName());

	private static final String ADMIN = "admin";
	private static final String DISTRIBUTIONS = "distributions";
	private static final String DATASETS = "datasets";

	/** The listing's query parameters, as {@code Pagination} on the portal names them. */
	private static final String MANAGED_BY = "managedBy";
	private static final String WHOAMI = "whoami";
	private static final String JSON = "application/json";
	private static final String LIMIT = "limit";
	private static final String AFTER = "after";

	/**
	 * How much of a collection one request asks for: the portal's own ceiling, so walking
	 * a collection takes as few round trips as it allows. A portal with a lower ceiling
	 * clamps it rather than refusing, so this never has to track the portal's maximum.
	 */
	private static final int COLLECTION_PAGE_SIZE = 500;

	private final ClientConfiguration configuration;
	private final Client httpClient;
	private final WebTarget root;

	DcatAtlasClientImpl(ClientConfiguration configuration, Client httpClient) {
		this.configuration = Objects.requireNonNull(configuration, "configuration");
		this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
		this.root = httpClient.target(normalise(configuration.getBaseUri()));
	}

	// --- registration -----------------------------------------------------

	@Override
	public Registration<Catalog> registerCatalog(String id, Catalog catalog, String ifMatch) {
		return put(admin(DcatCollection.CATALOGS).path(required(id, "id")), catalog, Catalog.class, ifMatch);
	}

	@Override
	public Registration<Dataset> registerDataset(String id, Dataset dataset, String ifMatch) {
		return put(admin(DcatCollection.DATASETS).path(required(id, "id")), dataset, Dataset.class, ifMatch);
	}

	@Override
	public Registration<DatasetSeries> registerDatasetSeries(String id, DatasetSeries series, String ifMatch) {
		return put(admin(DcatCollection.DATASET_SERIES).path(required(id, "id")), series, DatasetSeries.class,
				ifMatch);
	}

	@Override
	public Registration<DataService> registerDataService(String id, DataService service, String ifMatch) {
		return put(admin(DcatCollection.DATA_SERVICES).path(required(id, "id")), service, DataService.class,
				ifMatch);
	}

	@Override
	public Registration<Distribution> registerDistribution(String datasetId, String id, Distribution distribution,
			String ifMatch) {
		return put(distributions(datasetId).path(required(id, "id")), distribution, Distribution.class, ifMatch);
	}

	// --- membership -------------------------------------------------------

	@Override
	public void linkDatasetToCatalog(String catalogId, String datasetId) {
		link(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void linkDataServiceToCatalog(String catalogId, String serviceId) {
		link(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path("services")
				.path(required(serviceId, "serviceId")));
	}

	@Override
	public void linkSubCatalog(String catalogId, String subCatalogId) {
		link(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path("catalogs")
				.path(required(subCatalogId, "subCatalogId")));
	}

	@Override
	public void linkDatasetToSeries(String seriesId, String datasetId) {
		link(admin(DcatCollection.DATASET_SERIES).path(required(seriesId, "seriesId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void linkDatasetToDataService(String serviceId, String datasetId) {
		link(admin(DcatCollection.DATA_SERVICES).path(required(serviceId, "serviceId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void linkAccessService(String datasetId, String distributionId, String serviceId) {
		link(distributions(datasetId).path(required(distributionId, "distributionId")).path("access-service")
				.path(required(serviceId, "serviceId")));
	}

	@Override
	public void unlinkDatasetFromCatalog(String catalogId, String datasetId) {
		unlink(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void unlinkDataServiceFromCatalog(String catalogId, String serviceId) {
		unlink(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path("services")
				.path(required(serviceId, "serviceId")));
	}

	@Override
	public void unlinkSubCatalog(String catalogId, String subCatalogId) {
		unlink(admin(DcatCollection.CATALOGS).path(required(catalogId, "catalogId")).path("catalogs")
				.path(required(subCatalogId, "subCatalogId")));
	}

	@Override
	public void unlinkDatasetFromSeries(String seriesId, String datasetId) {
		unlink(admin(DcatCollection.DATASET_SERIES).path(required(seriesId, "seriesId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void unlinkDatasetFromDataService(String serviceId, String datasetId) {
		unlink(admin(DcatCollection.DATA_SERVICES).path(required(serviceId, "serviceId")).path(DATASETS)
				.path(required(datasetId, "datasetId")));
	}

	@Override
	public void unlinkAccessService(String datasetId, String distributionId, String serviceId) {
		unlink(distributions(datasetId).path(required(distributionId, "distributionId")).path("access-service")
				.path(required(serviceId, "serviceId")));
	}

	// --- reads ------------------------------------------------------------

	@Override
	public Optional<Catalog> catalog(String id) {
		return read(publicPath(DcatCollection.CATALOGS).path(required(id, "id")), Catalog.class);
	}

	@Override
	public Optional<Dataset> dataset(String id) {
		return read(publicPath(DcatCollection.DATASETS).path(required(id, "id")), Dataset.class);
	}

	@Override
	public Optional<DatasetSeries> datasetSeries(String id) {
		return read(publicPath(DcatCollection.DATASET_SERIES).path(required(id, "id")), DatasetSeries.class);
	}

	@Override
	public Optional<DataService> dataService(String id) {
		return read(publicPath(DcatCollection.DATA_SERVICES).path(required(id, "id")), DataService.class);
	}

	@Override
	public Optional<Distribution> distribution(String datasetId, String id) {
		return read(publicPath(DcatCollection.DATASETS).path(required(datasetId, "datasetId")).path(DISTRIBUTIONS)
				.path(required(id, "id")), Distribution.class);
	}

	@Override
	public Optional<String> whoami() {
		WebTarget target = root.path(WHOAMI);
		String what = "GET " + target.getUri();
		try (Response response = send(target.request(JSON), Invocation.Builder::get, what)) {
			if (!RestSupport.isSuccess(response)) {
				// A 404 is a NotFoundException, which is the right shape: this portal has no
				// whoami. It must not be read as "anonymous" — that is a different answer
				// with the opposite meaning for a caller deciding whether to sweep.
				throw RestSupport.statusError(response, what);
			}
			return Optional.ofNullable(jsonField(response.readEntity(String.class), "system"));
		}
	}

	@Override
	public List<String> idsManagedBy(DcatCollection collection) {
		Objects.requireNonNull(collection, "collection");
		// From the portal, not from the configuration: a gateway may have overwritten the
		// header, and its value is the one the writes were stamped with. Asked once per
		// sweep rather than cached, which costs one request against the pages that follow
		// and cannot go stale when a deployment changes underneath a long-lived client.
		String managedBy = whoami().orElseThrow(() -> new IllegalStateException(
				"The portal at " + configuration.getBaseUri() + " resolves this client to no identity, so it manages "
						+ "nothing there. Either caller.system is unset, or it travels in a header this portal does "
						+ "not read — GET /whoami reports the name it does read. Refusing to answer an empty list, "
						+ "which a caller would take for 'nothing published yet'."));
		List<String> ids = new ArrayList<>();
		String after = null;
		while (true) {
			WebTarget target = publicPath(collection) //
					.queryParam(MANAGED_BY, managedBy) //
					.queryParam(LIMIT, COLLECTION_PAGE_SIZE);
			if (after != null) {
				target = target.queryParam(AFTER, after);
			}
			String what = "GET " + target.getUri();
			List<EObject> entries;
			boolean more;
			// XMI rather than the configured read format: this response is parsed here, and
			// XMI is the only representation this client can parse. A deployment that reads
			// in Turtle still gets an answer rather than a failure it did not ask for.
			try (Response response = send(target.request(ClientConfiguration.XMI), Invocation.Builder::get, what)) {
				if (response.getStatus() == Response.Status.NO_CONTENT.getStatusCode()) {
					// An empty collection, and equally a cursor that has walked past the end.
					break;
				}
				if (!RestSupport.isSuccess(response)) {
					throw RestSupport.statusError(response, what);
				}
				entries = XmiCodec.readCollection(response.readEntity(byte[].class), what);
				// Whether there is another page is the portal's answer, not ours — a page
				// that happens to end at the last entry is full and final at the same time,
				// so counting entries cannot tell us. The link's URL is another matter: see
				// the cursor below.
				more = response.getLink("next") != null;
			}
			if (entries.isEmpty()) {
				break;
			}
			// The filter is checked here as well as asked for. A portal that does not know
			// the parameter ignores it and answers the whole collection, in a response that
			// looks exactly like a filtered one; a caller sweeping its leftovers would then
			// take every unmanaged resource in the portal for its own. Verifying costs
			// nothing — the entries are parsed already — and against a portal that does
			// filter it removes nothing.
			entries.stream().filter(entry -> managedBy.equals(managingSystemOf(entry)))
					.map(DcatAtlasClientImpl::identityOf).filter(Objects::nonNull).forEach(ids::add);
			// The cursor is the last entry the portal served, not the last one kept: taking
			// it from the kept entries would ask again for everything between the last match
			// and the end of the page. Against a filtering portal the two are the same id.
			String last = lastIdentity(entries);
			if (last == null) {
				logger.log(Level.WARNING, () -> what + " — the collection carries no identities to resume from; "
						+ "returning what was read so far.");
				break;
			}
			if (after != null && last.compareTo(after) <= 0) {
				// The cursor did not move, so the next request would ask for this page again.
				// Only a portal that stopped honouring `after` can do this; stopping here
				// returns what was collected instead of looping for ever.
				String stuckAt = last;
				logger.log(Level.WARNING, () -> what + " — the collection stopped advancing at " + stuckAt
						+ "; returning what was read so far.");
				break;
			}
			after = last;
			if (!more) {
				break;
			}
		}
		return List.copyOf(ids);
	}

	/** The last entry's id, or the last one that has an id at all. */
	private static String lastIdentity(List<EObject> entries) {
		for (int index = entries.size() - 1; index >= 0; index--) {
			String id = identityOf(entries.get(index));
			if (id != null) {
				return id;
			}
		}
		return null;
	}

	/** The system managing {@code entry} as the portal reported it, or {@code null}. */
	private static String managingSystemOf(EObject entry) {
		return entry instanceof IdentifiedResource identified ? identified.getManagedBy() : null;
	}

	/**
	 * The id an entry is filed under, taken from the {@code about} the portal stamped it
	 * with, or {@code null} for an entry that carries none.
	 * <p>
	 * The last segment, rather than the public collection base stripped off the front:
	 * {@code public.base.uri} is optional, so a client that was never told the portal's
	 * public base still has to be able to read an id off a response.
	 */
	private static String identityOf(EObject entry) {
		if (!(entry instanceof IdentifiedResource identified)) {
			return null;
		}
		String about = identified.getAbout();
		if (about == null || about.isBlank()) {
			return null;
		}
		String id = about.substring(about.lastIndexOf('/') + 1);
		return id.isBlank() ? null : id;
	}

	// --- validators -------------------------------------------------------

	@Override
	public Optional<String> etagOf(DcatCollection collection, String id) {
		Objects.requireNonNull(collection, "collection");
		return validatorOf(publicPath(collection).path(required(id, "id")));
	}

	@Override
	public Optional<String> etagOfDistribution(String datasetId, String id) {
		return validatorOf(publicPath(DcatCollection.DATASETS).path(required(datasetId, "datasetId"))
				.path(DISTRIBUTIONS).path(required(id, "id")));
	}

	/**
	 * A {@code HEAD} for the validator alone.
	 * <p>
	 * Absent and unversioned collapse to the same answer deliberately: in both cases there
	 * is no validator to guard a write with, and a caller passing the empty result straight
	 * to a conditional register gets an unconditional write, which is correct for a
	 * resource that does not exist yet.
	 */
	private Optional<String> validatorOf(WebTarget target) {
		String what = "HEAD " + target.getUri();
		try (Response response = send(target.request(configuration.getReadAcceptMediaType()),
				Invocation.Builder::head, what)) {
			if (RestSupport.isNotFound(response)) {
				return Optional.empty();
			}
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, what);
			}
			return Optional.ofNullable(response.getHeaderString(HttpHeaders.ETAG));
		}
	}

	// --- deletion ---------------------------------------------------------

	@Override
	public List<String> delete(DcatCollection collection, String id, DeleteMode mode) {
		Objects.requireNonNull(collection, "collection");
		Objects.requireNonNull(mode, "mode");
		WebTarget target = admin(collection).path(required(id, "id")) //
				.queryParam("cascade", mode == DeleteMode.CASCADE);
		try (Response response = send(target.request(), Invocation.Builder::delete, "DELETE " + target.getUri())) {
			if (RestSupport.isNotFound(response)) {
				throw new NotFoundException("DELETE " + target.getUri() + " — no such resource");
			}
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, "DELETE " + target.getUri());
			}
			// 204 = nothing else changed. 200 = a cascade rewrote these, one public IRI
			// per line; every one of them has a new ETag.
			if (response.getStatus() == Response.Status.NO_CONTENT.getStatusCode()) {
				return List.of();
			}
			String body = RestSupport.safeBody(response);
			if (body.isEmpty()) {
				return List.of();
			}
			return Arrays.stream(body.split("\\R")).map(String::strip).filter(line -> !line.isEmpty()).toList();
		}
	}

	@Override
	public void deleteDistribution(String datasetId, String id) {
		WebTarget target = distributions(datasetId).path(required(id, "id"));
		try (Response response = send(target.request(), Invocation.Builder::delete, "DELETE " + target.getUri())) {
			if (RestSupport.isNotFound(response)) {
				throw new NotFoundException("DELETE " + target.getUri() + " — no such distribution");
			}
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, "DELETE " + target.getUri());
			}
		}
	}

	// --- portal state -----------------------------------------------------

	@Override
	public boolean ready() {
		// Health is a sibling of the REST application, not a child of it: with base
		// .../rest/ the checks are at .../health/ready. Resolving "../health/ready"
		// gets there for a base with or without a context path.
		WebTarget target = httpClient.target(normalise(configuration.getBaseUri()).resolve("../health/ready"));
		try (Response response = target.request().get()) {
			return RestSupport.isSuccess(response);
		} catch (ProcessingException e) {
			// A gate, not a diagnostic: unreachable is simply not ready.
			return false;
		}
	}

	@Override
	public URI aboutFor(DcatCollection collection, String id) {
		Objects.requireNonNull(collection, "collection");
		return normalise(publicBase()).resolve(collection.segment() + "/" + required(id, "id"));
	}

	/**
	 * The base an identity is rendered under, which is <em>not</em> the base requests go to.
	 * <p>
	 * {@code base.uri} is where this client connects; the portal stamps identities from its
	 * own public base. They are the same URL only in a direct deployment, so an unset
	 * {@code public.base.uri} falls back to the connect base rather than guessing — that
	 * keeps a direct deployment configuration-free and makes a proxied one an explicit
	 * setting instead of a silently wrong answer (issue #42).
	 */
	private URI publicBase() {
		URI publicBaseUri = configuration.getPublicBaseUri();
		return publicBaseUri == null ? configuration.getBaseUri() : publicBaseUri;
	}

	@Override
	public void close() {
		httpClient.close();
	}

	// --- plumbing ---------------------------------------------------------

	/**
	 * The value of a top-level string-or-null field of a flat JSON object.
	 * <p>
	 * {@code whoami} answers two fields and is the only JSON this client reads, which does
	 * not justify a JSON parser on the buildpath — the portal's own OpenAPI resource records
	 * the same trade in the other direction. It reads what that endpoint writes: a flat
	 * object of string or null values. Anything else — a nested object, a number — reads as
	 * absent rather than as a wrong answer.
	 *
	 * @return the unescaped value, or {@code null} for a JSON {@code null} and for a field
	 *         that is not there
	 */
	static String jsonField(String json, String name) {
		if (json == null) {
			return null;
		}
		Matcher matcher = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(null|\"((?:\\\\.|[^\"\\\\])*)\")")
				.matcher(json);
		if (!matcher.find() || matcher.group(2) == null) {
			return null;
		}
		return unescape(matcher.group(2));
	}

	/** The escapes {@code whoami} can emit, which are the ones JSON defines for a string. */
	private static String unescape(String value) {
		StringBuilder out = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c != '\\' || i + 1 >= value.length()) {
				out.append(c);
				continue;
			}
			char next = value.charAt(++i);
			switch (next) {
			case 'b' -> out.append('\b');
			case 'f' -> out.append('\f');
			case 'n' -> out.append('\n');
			case 'r' -> out.append('\r');
			case 't' -> out.append('\t');
			case 'u' -> {
				out.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
				i += 4;
			}
			default -> out.append(next);
			}
		}
		return out.toString();
	}

	private WebTarget admin(DcatCollection collection) {
		return root.path(ADMIN).path(collection.segment());
	}

	/** The public read path of a collection — no {@code /admin} segment. */
	private WebTarget publicPath(DcatCollection collection) {
		return root.path(collection.segment());
	}

	private WebTarget distributions(String datasetId) {
		return admin(DcatCollection.DATASETS).path(required(datasetId, "datasetId")).path(DISTRIBUTIONS);
	}

	/**
	 * A registration.
	 *
	 * <h2>Why a 412 is not thrown here</h2>
	 *
	 * A conditional registration that loses the race is the outcome the validator was sent
	 * to produce, not a failure of the call: nothing was written, and a registration loop
	 * should carry on to the next resource rather than unwind. So it is logged and reported
	 * as {@link Registration#applied()} {@code == false}. It is logged at WARNING because
	 * the portal's copy now diverges from what this publisher intended, which somebody
	 * ought to see. Every other non-success status still throws.
	 */
	private <T extends EObject> Registration<T> put(WebTarget target, EObject entity, Class<T> type,
			String ifMatch) {
		Objects.requireNonNull(entity, "entity");
		String what = "PUT " + target.getUri();
		try (Response response = invoke(target, ifMatch, entity)) {
			if (ifMatch != null && RestSupport.isPreconditionFailed(response)) {
				logger.log(Level.WARNING, () -> what + " was not applied: the portal's copy has changed since the "
						+ "validator " + ifMatch + " was issued, so nothing was written. Somebody else wrote to "
						+ "this resource.");
				return Registration.notApplied();
			}
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, what);
			}
			T stored = XmiCodec.read(response.readEntity(byte[].class), type, what);
			return Registration.applied(stored, response.getHeaderString(HttpHeaders.ETAG));
		}
	}

	/**
	 * A membership link. The path names both ends, so there is no body — the endpoint
	 * declares no {@code @Consumes} at all, and sending a body would be inventing one.
	 * {@code Accept} is XMI because that is what its {@code @Produces} offers.
	 */
	private void link(WebTarget target) {
		String what = "PUT " + target.getUri();
		try (Response response = send(target.request(ClientConfiguration.XMI),
				request -> request.put(Entity.entity(new byte[0], ClientConfiguration.XMI)), what)) {
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, what);
			}
		}
	}

	private void unlink(WebTarget target) {
		String what = "DELETE " + target.getUri();
		try (Response response = send(target.request(), Invocation.Builder::delete, what)) {
			// 204 for "it was not linked" as much as for "it is now unlinked": removing a
			// link that is not there is not a failure.
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, what);
			}
		}
	}

	private <T extends EObject> Optional<T> read(WebTarget target, Class<T> type) {
		String what = "GET " + target.getUri();
		try (Response response = get(target)) {
			if (RestSupport.isNotFound(response)) {
				return Optional.empty();
			}
			if (!RestSupport.isSuccess(response)) {
				throw RestSupport.statusError(response, what);
			}
			return Optional.of(XmiCodec.read(response.readEntity(byte[].class), type, what));
		}
	}

	private Response get(WebTarget target) {
		return send(target.request(configuration.getReadAcceptMediaType()), Invocation.Builder::get,
				"GET " + target.getUri());
	}

	private Response invoke(WebTarget target, String ifMatch, EObject entity) {
		Invocation.Builder request = target.request(ClientConfiguration.XMI);
		if (ifMatch != null) {
			request = request.header(HttpHeaders.IF_MATCH, ifMatch);
		}
		byte[] body = XmiCodec.write(entity);
		return send(request, builder -> builder.put(Entity.entity(body, ClientConfiguration.XMI)),
				"PUT " + target.getUri());
	}

	/**
	 * Runs a request, turning a transport fault into {@link TransportException}. A
	 * {@code ProcessingException} means no answer at all — refused connection, timeout —
	 * which is a different thing from any status the portal could return, and callers act
	 * on it differently.
	 */
	private Response send(Invocation.Builder request, Call call, String what) {
		try {
			return call.on(request);
		} catch (ProcessingException e) {
			throw new TransportException(what + " — the portal could not be reached", e);
		}
	}

	/** One HTTP method on a prepared request. */
	@FunctionalInterface
	private interface Call {
		Response on(Invocation.Builder request);
	}

	private static String required(String value, String name) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(name + " is required");
		}
		return value;
	}

	/** A base URI that always ends in {@code /}, so {@code resolve} appends rather than replaces. */
	private static URI normalise(URI baseUri) {
		String text = baseUri.toString();
		return text.endsWith("/") ? baseUri : URI.create(text + "/");
	}
}
