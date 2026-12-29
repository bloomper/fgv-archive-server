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

import nu.fgv.archive.server.config.CacheConfig;
import nu.fgv.archive.server.spexify.SpexifyClient.Track;
import nu.fgv.archive.server.user.Caller;
import nu.fgv.archive.server.user.CallerService;
import nu.fgv.archive.server.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * How Spexify is asked: not at all without an address, and never about more numbers than it answers.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@ExtendWith(MockitoExtension.class)
class SpexifyTrackServiceTest {

    @Mock
    private SpexifyClient client;
    @Mock
    private CallerService callerService;
    private SpexifyTrackService service;

    @BeforeEach
    void setUp() {
        service = new SpexifyTrackService(client, callerService, new CacheConfig().cacheManager());
        when(callerService.current()).thenReturn(new Caller("s-1", "lisa", "Lisa", null, Set.of(Role.USER), true));
    }

    @Test
    void withoutAnAddressSpexifyIsNotAsked() {
        when(client.enabled()).thenReturn(false);

        assertThat(service.tracks(List.of(UUID.randomUUID()))).isEmpty();
        verify(client, never()).tracks(any());
    }

    @Test
    void manyNumbersAreAskedAboutInParts() {
        final List<UUID> ids = IntStream.range(0, SpexifyClient.MAX_IDS + 1).mapToObj(_ -> UUID.randomUUID()).toList();
        final Track track = new Track(ids.getLast(), UUID.randomUUID(), "Final", UUID.randomUUID(), "Album");

        when(client.enabled()).thenReturn(true);
        when(client.tracks(ids.subList(0, SpexifyClient.MAX_IDS))).thenReturn(List.of());
        when(client.tracks(ids.subList(SpexifyClient.MAX_IDS, ids.size()))).thenReturn(List.of(track));

        assertThat(service.tracks(ids).get(ids.getLast())).containsExactly(track);
    }
}
