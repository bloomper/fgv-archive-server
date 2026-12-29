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

package nu.fgv.archive.server.spexify;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import nu.fgv.archive.server.AbstractIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.graphql.test.tester.GraphQlTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Base64;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * <em>Listen in Spexify</em>: the published recordings of numbers, asked from Spexify as the archive's service account,
 * remembered for a while, and shown only to users with access to Spexify. Without Spexify there are none, and the rest
 * of the answer is as usual.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
class SpexifyTracksIntegrationTest extends AbstractIntegrationTest {

    private static final String ALBUM_ID = "00000000-0000-7000-8000-00000000a001";
    private static final String TRACK_ID = "00000000-0000-7000-8000-00000000a002";
    private static final String TRACKS = "spex.numbers[?(@.title == 'Ouvertyr')].spexifyTracks[*]";

    private String numberId;

    private static void spexifyAnswers(final ResponseDefinitionBuilder response) {
        SPEXIFY.resetAll();
        SPEXIFY.stubFor(post(urlEqualTo("/api/graphql")).withRequestBody(containing("archiveTracks")).willReturn(response));
    }

    private static ResponseDefinitionBuilder json(final String body) {
        return aResponse().withHeader("Content-Type", "application/json").withBody(body);
    }

    private GraphQlTester.Response numbers(final String user) {
        return graphQl(user)
                .document("query($id: ID!) { spex(id: $id) { numbers { title spexifyTracks { trackId trackTitle albumId albumTitle } } } }")
                .variable("id", SPEX_ID)
                .execute();
    }

    private void expectNoTracks(final String user) {
        numbers(user)
                .path("spex.numbers[*].title").entityList(String.class).containsExactly("Ouvertyr", "Final")
                .path(TRACKS).entityList(Object.class).hasSize(0);
    }

    private static int calls() {
        return SPEXIFY.countRequestsMatching(postRequestedFor(urlEqualTo("/api/graphql")).build()).getCount();
    }

    @BeforeEach
    void aNumberWithARecordingAndOneWithout() {
        numberId = number(SPEX_ID, "Ouvertyr");
        number(SPEX_ID, "Final");
        spexifyAnswers(json("""
                {"data": {"archiveTracks": [{"numberId": "%s", "trackId": "%s", "trackTitle": "Ouvertyr", "albumId": "%s", "albumTitle": "Cleopatra 2024"}]}}"""
                .formatted(numberId, TRACK_ID, ALBUM_ID)));
    }

    @Test
    void aUserWithAccessToSpexifySeesTheRecordingsOfANumber() {
        numbers(SPEXIFY_VIEWER)
                .path("spex.numbers[0].spexifyTracks[0].trackId").entity(String.class).isEqualTo(TRACK_ID)
                .path("spex.numbers[0].spexifyTracks[0].trackTitle").entity(String.class).isEqualTo("Ouvertyr")
                .path("spex.numbers[0].spexifyTracks[0].albumId").entity(String.class).isEqualTo(ALBUM_ID)
                .path("spex.numbers[0].spexifyTracks[0].albumTitle").entity(String.class).isEqualTo("Cleopatra 2024")
                .path("spex.numbers[1].spexifyTracks").entityList(Object.class).hasSize(0);

        // Both numbers in one call, with the service account's token and its role in Spexify
        assertThat(calls()).isEqualTo(1);

        final var request = SPEXIFY.findAll(postRequestedFor(urlEqualTo("/api/graphql"))).getFirst();
        final JsonNode claims = JsonMapper.shared().readTree(Base64.getUrlDecoder().decode(request.getHeader("Authorization").split("\\.")[1]));

        assertThat(request.getBodyAsString()).contains(numberId);
        assertThat(claims.path("azp").asString()).isEqualTo("fgv-archive-service");
        assertThat(claims.path("resource_access").path("fgv-spexify").path("roles").toString()).isEqualTo("[\"ARCHIVE\"]");

        // Remembered, also that the other number has none
        numbers(SPEXIFY_VIEWER).path(TRACKS).entityList(Object.class).hasSize(1);
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    void aUserWithoutAccessToSpexifySeesNoneAndSpexifyIsNotAsked() {
        expectNoTracks(VIEWER);
        expectNoTracks(EDITOR);
        assertThat(calls()).isZero();
        expectError(numbers(NO_ACCESS), "FORBIDDEN");
    }

    @Test
    void withoutSpexifyThereAreNoLinksUntilItIsBack() {
        for (final ResponseDefinitionBuilder failure : new ResponseDefinitionBuilder[]{
                aResponse().withStatus(503),
                aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER),
                json("{\"errors\": [{\"message\": \"Forbidden\", \"extensions\": {\"classification\": \"FORBIDDEN\"}}], \"data\": null}"),
                json("not json")}) {
            spexifyAnswers(failure);
            expectNoTracks(SPEXIFY_VIEWER);
            assertThat(calls()).isPositive();
        }

        // A failure is not remembered
        aNumberWithARecordingAndOneWithout();
        numbers(SPEXIFY_VIEWER).path(TRACKS).entityList(Object.class).hasSize(1);
    }
}
