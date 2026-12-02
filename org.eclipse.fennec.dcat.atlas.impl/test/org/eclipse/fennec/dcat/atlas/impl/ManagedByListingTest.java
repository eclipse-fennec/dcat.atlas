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
package org.eclipse.fennec.dcat.atlas.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.fennec.dcat.atlas.api.access.Caller;
import org.eclipse.fennec.dcat.atlas.api.read.Page;
import org.eclipse.fennec.dcat.atlas.api.read.PageRequest;
import org.eclipse.fennec.dcat.atlas.impl.store.StoreLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dcat.Dataset;
import dcat.DcatFactory;

/**
 * Listing a collection restricted to one managing system.
 * <p>
 * The REST suite covers that the parameter is wired up and that the filter reaches the
 * links and the validator. What is here is the paging itself, which the filter changes in
 * a way nothing else in this store does: every other listing is a slice of the collection's
 * id list, so the total, the cursor and "is there more" all come from that list. A filtered
 * listing has none of them until the entries have been read, and the three can disagree
 * with each other in ways a single-entry page never shows.
 */
public class ManagedByListingTest {

	private static final String DATASETS = StoreLayout.LOGICAL_BASE + "datasets/";

	private static final Caller MINE = Caller.of("model.atlas");
	private static final Caller THEIRS = Caller.of("data.atlas");

	@TempDir
	Path storage;

	/**
	 * Four datasets in id order, two of them this system's, and the other two interleaved
	 * so that a filter that merely sliced the id list would be visibly wrong.
	 */
	@BeforeEach
	void seed() {
		datasets().upsertDataset(dataset("a-mine", "First of mine"), MINE);
		datasets().upsertDataset(dataset("b-theirs", "Another system's"), THEIRS);
		datasets().upsertDataset(dataset("c-mine", "Second of mine"), MINE);
		datasets().upsertDataset(dataset("d-nobodys", "Written by hand"), Caller.ANONYMOUS);
	}

	@Test
	void theFilterServesOnlyThatSystemsEntries() {
		Page<Dataset> page = datasets().listDatasets(PageRequest.first(), "model.atlas");

		assertEquals(List.of("a-mine", "c-mine"), ids(page));
	}

	/**
	 * The total counts the filtered collection. Reporting the whole collection's size would
	 * be the easy mistake — it is the number the id listing hands you — and a client showing
	 * progress against it would never reach the end.
	 */
	@Test
	void theTotalCountsTheFilteredCollection() {
		assertEquals(2, datasets().listDatasets(PageRequest.first(), "model.atlas").total());
		assertEquals(4, datasets().listDatasets(PageRequest.first(), null).total(),
				"and no filter is still the whole collection");
	}

	/** Walking the filtered collection one entry at a time reaches each match exactly once. */
	@Test
	void aWalkVisitsEveryMatchOnce() {
		List<String> seen = new ArrayList<>();
		String after = null;
		for (int guard = 0; guard < 10; guard++) {
			Page<Dataset> page = datasets().listDatasets(new PageRequest(after, 1), "model.atlas");
			seen.addAll(ids(page));
			if (!page.hasMore()) {
				break;
			}
			after = page.nextAfter();
		}
		assertEquals(List.of("a-mine", "c-mine"), seen);
	}

	/**
	 * A page that ends at the last match offers no next page.
	 * <p>
	 * A full page and a final page are the same page here, so a cursor derived from "the
	 * page was full" would send a client round once more for nothing — and, worse, is
	 * indistinguishable from a genuine next page to the client receiving it.
	 */
	@Test
	void aFullLastPageOffersNoNextPage() {
		Page<Dataset> page = datasets().listDatasets(new PageRequest(null, 2), "model.atlas");

		assertEquals(List.of("a-mine", "c-mine"), ids(page));
		assertNull(page.nextAfter(), "both matches are on this page, so there is nothing after it");
	}

	/**
	 * The cursor is a position in the collection, not in the filtered one: an id between two
	 * matches resumes at the next match rather than restarting.
	 */
	@Test
	void theCursorSkipsWhatIsBehindItWhateverManagesIt() {
		Page<Dataset> page = datasets().listDatasets(new PageRequest("b-theirs", 50), "model.atlas");

		assertEquals(List.of("c-mine"), ids(page));
		assertEquals(2, page.total(), "the match before the cursor is still part of the collection");
	}

	/** Past the last match is an empty page, and the collection is still the size it was. */
	@Test
	void aCursorPastTheLastMatchIsEmpty() {
		Page<Dataset> page = datasets().listDatasets(new PageRequest("z-past-the-end", 50), "model.atlas");

		assertTrue(page.items().isEmpty());
		assertNull(page.nextAfter());
		assertEquals(2, page.total());
	}

	/** A system that manages nothing here manages nothing, rather than everything. */
	@Test
	void anUnknownSystemManagesNothing() {
		Page<Dataset> page = datasets().listDatasets(PageRequest.first(), "no.such.system");

		assertTrue(page.items().isEmpty());
		assertEquals(0, page.total());
	}

	/**
	 * A blank filter is no filter. The REST layer passes the query parameter straight
	 * through, so {@code ?managedBy=} arrives here as an empty string and must not mean
	 * "managed by nothing".
	 */
	@Test
	void aBlankFilterIsTheWholeCollection() {
		assertEquals(List.of("a-mine", "b-theirs", "c-mine", "d-nobodys"),
				ids(datasets().listDatasets(PageRequest.first(), "   ")));
	}

	// --- fixtures -----------------------------------------------------------

	private static List<String> ids(Page<Dataset> page) {
		return page.items().stream().map(dataset -> dataset.getAbout().substring(DATASETS.length())).toList();
	}

	private DatasetAdminServiceImpl datasets() {
		return TestNotifiers.announcing(new DatasetAdminServiceImpl(TestResourceSets.factory(),
				TestGitStore.at(storage), TestGitStore.BASE_PATH));
	}

	private static Dataset dataset(String id, String title) {
		Dataset dataset = DcatFactory.eINSTANCE.createDataset();
		dataset.setAbout(DATASETS + id);
		return TestEntities.mandatoryDataset(dataset, title);
	}
}
