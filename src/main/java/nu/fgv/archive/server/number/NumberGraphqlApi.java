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

package nu.fgv.archive.server.number;

import nu.fgv.archive.server.material.MaterialDtos.ArrangementDto;
import nu.fgv.archive.server.material.MaterialService;
import nu.fgv.archive.server.number.NumberService.NumberDto;
import nu.fgv.archive.server.spex.SpexDto;
import nu.fgv.archive.server.spex.SpexService;
import nu.fgv.archive.server.spexify.SpexifyClient;
import nu.fgv.archive.server.spexify.SpexifyTrackService;
import org.jspecify.annotations.Nullable;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * GraphQL for numbers. A thin adapter: {@link NumberService} decides access.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Controller
public class NumberGraphqlApi {

    private final NumberService numberService;
    private final MaterialService materialService;
    private final SpexService spexService;
    private final SpexifyTrackService spexifyTrackService;

    public NumberGraphqlApi(final NumberService numberService, final MaterialService materialService, final SpexService spexService,
                            final SpexifyTrackService spexifyTrackService) {
        this.numberService = numberService;
        this.materialService = materialService;
        this.spexService = spexService;
        this.spexifyTrackService = spexifyTrackService;
    }

    @QueryMapping
    public @Nullable NumberDto number(@Argument final UUID id) {
        return numberService.get(id);
    }

    @QueryMapping
    public List<NumberDto> missingArrangements(@Argument final MaterialService.@Nullable MissingFilter filter) {
        final List<UUID> ids = materialService.numbersWithoutArrangement(filter);
        final Map<UUID, NumberDto> numbers = numberService.byIds(ids);

        return ids.stream().map(numbers::get).filter(Objects::nonNull).toList();
    }

    @BatchMapping(typeName = "Number", field = "spex")
    public Map<NumberDto, SpexDto> spex(final List<NumberDto> numbers) {
        final Map<UUID, SpexDto> spex = spexService.byIds(numbers.stream().map(NumberDto::spexId).distinct().toList());
        final Map<NumberDto, SpexDto> result = new LinkedHashMap<>();

        numbers.forEach(number -> result.put(number, spex.get(number.spexId())));
        return result;
    }

    @BatchMapping(typeName = "Number", field = "arrangement")
    public Map<NumberDto, @Nullable ArrangementDto> arrangement(final List<NumberDto> numbers) {
        final Map<UUID, ArrangementDto> arrangements = materialService.arrangementsOfNumbers(numbers.stream().map(NumberDto::id).distinct().toList());
        final Map<NumberDto, @Nullable ArrangementDto> result = new LinkedHashMap<>();

        numbers.forEach(number -> result.put(number, arrangements.get(number.id())));
        return result;
    }

    @BatchMapping(typeName = "Number", field = "spexifyTracks")
    public Map<NumberDto, List<SpexifyClient.Track>> spexifyTracks(final List<NumberDto> numbers) {
        final Map<UUID, List<SpexifyClient.Track>> tracks = spexifyTrackService.tracks(numbers.stream().map(NumberDto::id).toList());
        final Map<NumberDto, List<SpexifyClient.Track>> result = new LinkedHashMap<>();

        numbers.forEach(number -> result.put(number, tracks.getOrDefault(number.id(), List.of())));
        return result;
    }
}
