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

package nu.fgv.archive.server.search;

import nu.fgv.archive.server.AbstractIntegrationTest;
import nu.fgv.archive.server.spex.FeedChange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.test.tester.GraphQlTester;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Search on characters: found by name, each leading to the manuscripts of its spex that the caller sees.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class CharacterSearchIntegrationTest extends AbstractIntegrationTest {

    private static final String QUERY = """
            query($q: String!) { search(q: $q) { characters { name spex { id } manuscripts { id } } } }""";

    private FeedChange character(final String spexId, final String name, final boolean retired) {
        final UUID id = UUID.nameUUIDFromBytes((spexId + name).getBytes());

        return new FeedChange("1", "CHARACTER", id, "UPSERT", null, null, null, null, null,
                new FeedChange.Character(id, UUID.fromString(spexId), name, 1, retired), null);
    }

    private String manuscript() {
        return graphQl(EDITOR)
                .document("mutation($spex: ID!) { manuscriptCreate(input: {spexId: $spex}) { id } }")
                .variable("spex", SPEX_ID).execute()
                .path("manuscriptCreate.id").entity(String.class).get();
    }

    private void run(final String document, final String id) {
        graphQl(EDITOR).document(document).variable("id", id).execute().errors().verify();
    }

    private GraphQlTester.Response search(final String user, final String q) {
        return graphQl(user).document(QUERY).variable("q", q).execute();
    }

    @BeforeEach
    void characters() {
        sync.applyAll(List.of(character(SPEX_ID, "Kleopatras 100% trogna orm", false), character(SPEX_ID, "Ormtjusaren", true),
                character(REVIVAL_ID, "Ormskötaren", false), character(OTHER_SPEX_ID, "Rövarhövdingen", false)));
    }

    @Test
    void aCharacterLeadsToTheManuscriptsOfItsSpexThatTheCallerSees() {
        final String published = manuscript();
        final String draft = manuscript();

        jdbcClient.sql("""
                UPDATE material_version v JOIN manuscript m ON m.id = v.manuscript_id SET v.published = 1 WHERE m.uuid = ?""").param(published).update();

        // Of the original and of its revival, which has the original's manuscripts; not the character Spexipedia retired
        search(VIEWER, "ORM").path("search.characters[*].name").entityList(String.class)
                .containsExactly("Kleopatras 100% trogna orm", "Ormskötaren")
                .path("search.characters[*].spex.id").entityList(String.class).containsExactly(SPEX_ID, REVIVAL_ID)
                .path("search.characters[0].manuscripts[*].id").entityList(String.class).containsExactly(published)
                .path("search.characters[1].manuscripts[*].id").entityList(String.class).containsExactly(published);
        search(EDITOR, "ormsk").path("search.characters[0].manuscripts[*].id").entityList(String.class).containsExactly(published, draft);

        run("mutation($id: ID!) { manuscriptTrash(id: $id) { id } }", published);
        search(VIEWER, "ormsk").path("search.characters[*].manuscripts[*]").entityList(Object.class).hasSize(0);
        search(EDITOR, "ormsk").path("search.characters[0].manuscripts[*].id").entityList(String.class).containsExactly(draft);
    }

    @Test
    void theNameIsTakenLiterallyAndASpexWithoutManuscriptsStillShows() {
        search(VIEWER, "100%").path("search.characters[*].name").entityList(String.class).containsExactly("Kleopatras 100% trogna orm");
        search(VIEWER, "%%").path("search.characters").entityList(Object.class).hasSize(0);
        search(VIEWER, "rövar").path("search.characters[0].spex.id").entity(String.class).isEqualTo(OTHER_SPEX_ID)
                .path("search.characters[0].manuscripts").entityList(Object.class).hasSize(0);
        expectError(search(NO_ACCESS, "orm"), "FORBIDDEN");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM spex_character").query(Integer.class).single()).isEqualTo(4);
    }
}
