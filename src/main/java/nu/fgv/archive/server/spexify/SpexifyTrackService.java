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
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The published recordings of numbers in Spexify (product spec 5.7), remembered for a few minutes by number, also that a
 * number has none. Shown only to users who also have access to Spexify; while Spexify is unavailable there are none, and
 * it is asked again the next time.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class SpexifyTrackService {

    private final SpexifyClient client;
    private final CallerService callerService;
    private final Cache cache;

    public SpexifyTrackService(final SpexifyClient client, final CallerService callerService, final CacheManager cacheManager) {
        this.client = client;
        this.callerService = callerService;
        this.cache = Objects.requireNonNull(cacheManager.getCache(CacheConfig.SPEXIFY_TRACKS));
    }

    /**
     * The tracks of each number that has some, for a user with access to both applications; nothing for others.
     */
    public Map<UUID, List<Track>> tracks(final Collection<UUID> numberIds) {
        final Caller caller = callerService.current();

        if (!client.enabled() || !caller.isUser() || !caller.spexifyUser()) {
            return Map.of();
        }

        final Map<UUID, List<Track>> result = new HashMap<>();
        final List<UUID> missing = new ArrayList<>();

        for (final UUID id : new LinkedHashSet<>(numberIds)) {
            final Cache.ValueWrapper cached = cache.get(id);

            if (cached != null && cached.get() instanceof CachedTracks(List<Track> tracks)) {
                result.put(id, tracks);
            } else {
                missing.add(id);
            }
        }
        for (int from = 0; from < missing.size(); from += SpexifyClient.MAX_IDS) {
            final List<UUID> asked = missing.subList(from, Math.min(missing.size(), from + SpexifyClient.MAX_IDS));
            final List<Track> found = client.tracks(asked);

            if (found == null) {
                break;
            }

            final Map<UUID, List<Track>> byNumber = found.stream().collect(Collectors.groupingBy(Track::numberId));

            for (final UUID id : asked) {
                final List<Track> tracks = byNumber.getOrDefault(id, List.of());

                cache.put(id, new CachedTracks(tracks));
                result.put(id, tracks);
            }
        }
        return result;
    }

    private record CachedTracks(List<Track> tracks) {
    }
}
