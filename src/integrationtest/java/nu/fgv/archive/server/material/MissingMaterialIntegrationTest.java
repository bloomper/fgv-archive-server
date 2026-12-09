/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nu.fgv.archive.server.material;

import nu.fgv.archive.server.AbstractIntegrationTest;
import nu.fgv.archive.server.spex.FeedChange;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lists of missing material for editors: what has no manuscript or arrangement at all, or, when asked, no published
 * version of one, narrowed by category, spex and title.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class MissingMaterialIntegrationTest extends AbstractIntegrationTest {

    private static final String MANUSCRIPTS = "query($filter: MissingFilter) { missingManuscripts(filter: $filter) { id } }";
    private static final String ARRANGEMENTS = "query($filter: MissingFilter) { missingArrangements(filter: $filter) { title arrangement { id } } }";

    private List<String> manuscripts(final Map<String, Object> filter) {
        return graphQl(EDITOR).document(MANUSCRIPTS).variable("filter", filter).execute()
                .path("missingManuscripts[*].id").entityList(String.class).get();
    }

    private List<String> arrangements(final Map<String, Object> filter) {
        return graphQl(EDITOR).document(ARRANGEMENTS).variable("filter", filter).execute()
                .path("missingArrangements[*].title").entityList(String.class).get();
    }

    /**
     * Creates the arrangement of a number, its first version published when asked.
     *
     * @return the arrangement's id
     */
    private String arrangement(final String numberId, final boolean publish) {
        final String versionId = graphQl(EDITOR)
                .document("mutation($number: ID!) { arrangementCreate(input: {numberId: $number}) { versions { id } } }")
                .variable("number", numberId).execute()
                .path("arrangementCreate.versions[0].id").entity(String.class).get();

        if (publish) {
            graphQl(EDITOR).document("mutation($id: ID!) { versionPublish(id: $id, published: true) { id } }").variable("id", versionId).execute()
                    .path("versionPublish.id").hasValue();
        }
        return graphQl(EDITOR).document("query($id: ID!) { version(id: $id) { parentId } }").variable("id", versionId).execute()
                .path("version.parentId").entity(String.class).get();
    }

    @Test
    void spexWithoutAManuscriptAtAllOrWithoutAPublishedOne() {
        expectError(graphQl(VIEWER).document(MANUSCRIPTS).execute(), "FORBIDDEN");
        // Originals only, newest first
        assertThat(manuscripts(Map.of())).containsExactly(SPEX_ID, OTHER_SPEX_ID);

        final String versionId = graphQl(EDITOR).document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { versions { id } } }")
                .variable("spex", SPEX_ID).execute()
                .path("manuscriptCreate.versions[0].id").entity(String.class).get();

        // An unpublished manuscript is missing only when published ones are asked for
        assertThat(manuscripts(Map.of())).containsExactly(OTHER_SPEX_ID);
        assertThat(manuscripts(Map.of("unpublished", true))).containsExactly(SPEX_ID, OTHER_SPEX_ID);
        graphQl(EDITOR).document("mutation($id: ID!) { versionPublish(id: $id, published: true) { id } }").variable("id", versionId).execute()
                .path("versionPublish.id").hasValue();
        assertThat(manuscripts(Map.of("unpublished", true))).containsExactly(OTHER_SPEX_ID);

        // Narrowed by title, spex and category
        assertThat(manuscripts(Map.of("q", " ALI "))).containsExactly(OTHER_SPEX_ID);
        assertThat(manuscripts(Map.of("q", "cleo"))).isEmpty();
        assertThat(manuscripts(Map.of("spexId", OTHER_SPEX_ID))).containsExactly(OTHER_SPEX_ID);
        assertThat(manuscripts(Map.of("categoryId", "00000000-0000-7000-8000-0000000000c1"))).containsExactly(OTHER_SPEX_ID);
        assertThat(manuscripts(Map.of("categoryId", UUID.randomUUID().toString()))).isEmpty();
    }

    @Test
    void numbersWithoutAnArrangementAtAllOrWithoutAPublishedOne() {
        final String overture = number(SPEX_ID, "Ouvertyr");
        final String finale = number(SPEX_ID, "Final");
        final String published = number(SPEX_ID, "Kärleksduett");

        number(SPEX_ID, "Entréakt");
        number(REVIVAL_ID, "Extranumret");
        number(OTHER_SPEX_ID, "Prolog");

        final UUID retired = UUID.randomUUID();

        sync.applyAll(List.of(new FeedChange("1", "NUMBER", retired, "UPSERT", null, null, null, null, null, null,
                new FeedChange.Number(retired, UUID.fromString(SPEX_ID), 2, 1, "Struket", null, null, true))));

        final String unpublished = arrangement(overture, false);

        arrangement(published, true);
        graphQl(EDITOR).document("mutation($id: ID!) { arrangementTrash(id: $id) { id } }").variable("id", arrangement(finale, false)).execute()
                .path("arrangementTrash.id").hasValue();

        expectError(graphQl(VIEWER).document(ARRANGEMENTS).execute(), "FORBIDDEN");
        // Newest spex first, in the order of the show; neither the retired number nor one whose arrangement is in the
        // trash, which cannot have another
        assertThat(arrangements(Map.of())).containsExactly("Extranumret", "Entréakt", "Prolog");
        // With the unpublished, the number's arrangement comes along, to be linked to instead of made
        graphQl(EDITOR).document(ARRANGEMENTS).variable("filter", Map.of("unpublished", true)).execute()
                .path("missingArrangements[*].title").entityList(String.class).containsExactly("Extranumret", "Ouvertyr", "Entréakt", "Prolog")
                .path("missingArrangements[1].arrangement.id").entity(String.class).isEqualTo(unpublished)
                .path("missingArrangements[2].arrangement").valueIsNull();

        // An original's numbers come with its revivals'; by title, regardless of case
        assertThat(arrangements(Map.of("spexId", SPEX_ID))).containsExactly("Extranumret", "Entréakt");
        assertThat(arrangements(Map.of("spexId", OTHER_SPEX_ID, "unpublished", true))).containsExactly("Prolog");
        assertThat(arrangements(Map.of("q", "ouv", "unpublished", true))).containsExactly("Ouvertyr");
        assertThat(arrangements(Map.of("categoryId", UUID.randomUUID().toString()))).isEmpty();
    }
}
