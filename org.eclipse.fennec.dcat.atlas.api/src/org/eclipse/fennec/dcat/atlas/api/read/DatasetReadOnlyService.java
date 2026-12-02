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
package org.eclipse.fennec.dcat.atlas.api.read;

import java.util.List;
import java.util.Optional;

import dcat.Dataset;

/**
 * 
 * @author ilenia
 * @since Jul 8, 2026
 */
public interface DatasetReadOnlyService {
	
	Optional<Dataset> getDataset(String id);

    /** Every entry, materialised. See {@link #listDatasets(PageRequest)} first. */
    List<Dataset> listDatasets();

    /**
     * One page of the collection, resuming after {@code page.after()}.
     * <p>
     * The paged read is what a client should use: listDatasets() loads and
     * materialises every stored entity, which is affordable for the graph projection
     * that needs all of them anyway and not for an HTTP response.
     */
    Page<Dataset> listDatasets(PageRequest page);

    /**
     * One page of the entries {@code managedBy} manages, resuming after {@code page.after()}.
     * <p>
     * The filter is exact and case-sensitive: it answers "what did this system generate",
     * which is the question a system asks before it reconciles its own publications against
     * what it meant to publish. A {@code null} or blank {@code managedBy} is no filter at
     * all and behaves as {@link #listDatasets(PageRequest)}.
     * <p>
     * It costs more than the unfiltered page. {@code managedBy} lives in the entity, not in
     * the collection's index, so the filter has to read the collection's entries rather than
     * slice its ids — see the implementation for what that does and does not keep in memory.
     *
     * @param page      where to resume and how many entries to return
     * @param managedBy the managing system to restrict the collection to
     */
    Page<Dataset> listDatasets(PageRequest page, String managedBy);

    /** Strong ETag validator for the stored dataset {@code id}, or empty if absent (F-16). */
    Optional<String> etag(String id);


    /**
     * The ids this collection holds, in the store's order, without loading anything.
     * <p>
     * A tree listing and no blob read at all, which is what makes an inventory of a large
     * collection affordable: {@link #listDatasets()} materialises every entity and a page
     * materialises its own entries, while this reads one tree object however many ids come
     * back. A collection that cannot be listed answers empty rather than throwing, because
     * a caller counting datasets is not the caller who should be told the store is down.
     */
    List<String> ids();
}
