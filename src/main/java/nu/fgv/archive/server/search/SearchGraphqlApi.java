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

import nu.fgv.archive.server.file.PartFilter;
import nu.fgv.archive.server.material.MaterialDtos.ManuscriptDto;
import nu.fgv.archive.server.material.MaterialService;
import nu.fgv.archive.server.material.MusicKey;
import nu.fgv.archive.server.spex.SpexDto;
import nu.fgv.archive.server.spex.SpexService;
import nu.fgv.archive.server.spex.SpexService.CharacterDto;
import org.jspecify.annotations.Nullable;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.stereotype.Controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * GraphQL for search. A thin adapter: {@link SearchService} decides access.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Controller
public class SearchGraphqlApi {

    private final SearchService service;
    private final SpexService spexService;
    private final MaterialService materialService;

    public SearchGraphqlApi(final SearchService service, final SpexService spexService, final MaterialService materialService) {
        this.service = service;
        this.spexService = spexService;
        this.materialService = materialService;
    }

    @QueryMapping
    public SearchService.SearchResultDto search(@Argument final String q, @Argument final @Nullable PartFilter parts,
                                                @Argument final @Nullable MusicKey key) {
        return service.search(q, PartFilter.orNone(parts), key);
    }

    @BatchMapping(typeName = "CharacterHit", field = "spex")
    public Map<CharacterDto, SpexDto> characterSpex(final List<CharacterDto> characters) {
        final Map<UUID, SpexDto> spex = spexService.byIds(characters.stream().map(CharacterDto::spexId).distinct().toList());
        final Map<CharacterDto, SpexDto> result = new LinkedHashMap<>();

        characters.forEach(character -> result.put(character, spex.get(character.spexId())));
        return result;
    }

    @BatchMapping(typeName = "CharacterHit", field = "manuscripts")
    public Map<CharacterDto, List<ManuscriptDto>> characterManuscripts(final List<CharacterDto> characters) {
        final Map<UUID, List<ManuscriptDto>> manuscripts = materialService.manuscriptsOf(characters.stream().map(CharacterDto::spexId).distinct().toList());
        final Map<CharacterDto, List<ManuscriptDto>> result = new LinkedHashMap<>();

        characters.forEach(character -> result.put(character, manuscripts.getOrDefault(character.spexId(), List.of())));
        return result;
    }
}
