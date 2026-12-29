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

import lombok.extern.slf4j.Slf4j;
import nu.fgv.archive.server.config.ArchiveProperties;
import nu.fgv.archive.server.config.SpexipediaClientConfig;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.graphql.client.ClientGraphQlResponse;
import org.springframework.graphql.client.HttpSyncGraphQlClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.springframework.security.oauth2.client.web.client.RequestAttributeClientRegistrationIdResolver.clientRegistrationId;

/**
 * Spexify's GraphQL API, asked with {@code fgv-archive-service}'s token (role {@code ARCHIVE} on {@code fgv-spexify})
 * which published tracks are recordings of given numbers. Without a configured address there are none.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Slf4j
@Component
public class SpexifyClient {

    /**
     * The most numbers Spexify answers about in one call.
     */
    static final int MAX_IDS = 500;
    // Asked while a page loads: a slow Spexify must not hold it up for long
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final String TRACKS = """
            query ArchiveTracks($numberIds: [ID!]!) {
                archiveTracks(numberIds: $numberIds) { numberId trackId trackTitle albumId albumTitle }
            }""";

    private final @Nullable HttpSyncGraphQlClient graphQlClient;

    public SpexifyClient(final ArchiveProperties properties, final OAuth2AuthorizedClientManager serviceAuthorizedClientManager) {
        final String url = properties.spexify().graphqlUrl();

        if (StringUtils.hasText(url)) {
            final RestClient restClient = RestClient.builder()
                    .requestFactory(ClientHttpRequestFactoryBuilder.detect().build(HttpClientSettings.defaults()
                            .withConnectTimeout(TIMEOUT)
                            .withReadTimeout(TIMEOUT)))
                    .requestInterceptor(new OAuth2ClientHttpRequestInterceptor(serviceAuthorizedClientManager))
                    .defaultRequest(request -> request.attributes(clientRegistrationId(SpexipediaClientConfig.REGISTRATION_ID)))
                    .build();

            this.graphQlClient = HttpSyncGraphQlClient.builder(restClient).url(url).build();
        } else {
            this.graphQlClient = null;
        }
    }

    public boolean enabled() {
        return graphQlClient != null;
    }

    /**
     * The published tracks of the numbers, at most {@link #MAX_IDS}; null when Spexify is unavailable or answers with
     * errors, so that the answer is not remembered.
     */
    public @Nullable List<Track> tracks(final Collection<UUID> numberIds) {
        if (graphQlClient == null) {
            return List.of();
        }
        try {
            final ClientGraphQlResponse response = graphQlClient.document(TRACKS)
                    .variable("numberIds", numberIds.stream().map(String::valueOf).toList())
                    .executeSync();

            if (!response.getErrors().isEmpty() || !response.isValid()) {
                log.debug("Spexify answered with errors: {}", response.getErrors());
                return null;
            }
            return response.field("archiveTracks").toEntityList(Track.class).stream().filter(Objects::nonNull).toList();
        } catch (final RuntimeException e) {
            log.debug("Spexify is unavailable: {}", e.getMessage());
            return null;
        }
    }

    /**
     * A published track of a published album in Spexify, a recording of the number.
     */
    public record Track(UUID numberId, UUID trackId, String trackTitle, UUID albumId, String albumTitle) {
    }
}
