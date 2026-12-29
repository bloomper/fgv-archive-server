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

import nu.fgv.archive.server.util.StoredText;
import nu.fgv.archive.server.document.DocumentKindService;
import nu.fgv.archive.server.audit.AuditService;
import nu.fgv.archive.server.file.ArchiveFile;
import nu.fgv.archive.server.file.FileDtos;
import nu.fgv.archive.server.file.FileService;
import nu.fgv.archive.server.file.Instrument;
import nu.fgv.archive.server.file.InstrumentRepository;
import nu.fgv.archive.server.file.PartFilter;
import nu.fgv.archive.server.material.MaterialDtos.ArrangementDto;
import nu.fgv.archive.server.material.MaterialDtos.ArrangementInput;
import nu.fgv.archive.server.material.MaterialDtos.InstrumentationInput;
import nu.fgv.archive.server.material.MaterialDtos.ManuscriptDto;
import nu.fgv.archive.server.material.MaterialDtos.ManuscriptInput;
import nu.fgv.archive.server.material.MaterialDtos.VersionDto;
import nu.fgv.archive.server.material.MaterialDtos.VersionInput;
import nu.fgv.archive.server.number.SpexNumber;
import nu.fgv.archive.server.number.SpexNumberRepository;
import nu.fgv.archive.server.settings.SettingsService;
import nu.fgv.archive.server.spex.Spex;
import nu.fgv.archive.server.spex.SpexDto;
import nu.fgv.archive.server.spex.SpexService;
import nu.fgv.archive.server.user.Caller;
import nu.fgv.archive.server.user.CallerService;
import nu.fgv.archive.server.util.error.BadRequestException;
import nu.fgv.archive.server.util.error.ConflictException;
import nu.fgv.archive.server.util.error.ResourceNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Manuscripts, arrangements and their versions. Readers see published versions outside the trash, and a manuscript or
 * an arrangement once it has one; editors see and change everything. New versions start unpublished, restricted as the
 * settings say; at most one version of each is recommended.
 *
 * @author Anders Jacobsson
 * @since 1.0
 */
@Service
public class MaterialService {

    static final int MAX_TEXT = 255;
    static final int MAX_BOOK_SONGS = 1_000;
    static final int MAX_AUTHORS = 500;
    static final int MAX_INSTRUMENT_COUNT = 99;
    static final int MAX_MODULATIONS = 20;
    /**
     * The most versions one call publishes by id.
     */
    static final int MAX_BULK = 1_000;
    /**
     * Recommended first, then the newest by date, then by creation.
     */
    static final Comparator<MaterialVersion> VERSION_ORDER = Comparator
            .comparing((MaterialVersion version) -> !version.isRecommended())
            .thenComparing(MaterialVersion::getDate, Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(MaterialVersion::getId, Comparator.reverseOrder());

    private final ManuscriptRepository manuscriptRepository;
    private final ArrangementRepository arrangementRepository;
    private final MaterialVersionRepository versionRepository;
    private final SpexNumberRepository numberRepository;
    private final InstrumentRepository instrumentRepository;
    private final DocumentKindService documentKinds;
    private final SpexService spexService;
    private final FileService fileService;
    private final SettingsService settingsService;
    private final CallerService callerService;
    private final AuditService auditService;
    private final Clock clock;

    @SuppressWarnings("java:S107")
    public MaterialService(final ManuscriptRepository manuscriptRepository, final ArrangementRepository arrangementRepository,
                           final MaterialVersionRepository versionRepository, final SpexNumberRepository numberRepository,
                           final InstrumentRepository instrumentRepository, final DocumentKindService documentKinds,
                           final SpexService spexService,
                           final FileService fileService, final SettingsService settingsService,
                           final CallerService callerService, final AuditService auditService, final Clock clock) {
        this.manuscriptRepository = manuscriptRepository;
        this.arrangementRepository = arrangementRepository;
        this.versionRepository = versionRepository;
        this.numberRepository = numberRepository;
        this.instrumentRepository = instrumentRepository;
        this.documentKinds = documentKinds;
        this.spexService = spexService;
        this.fileService = fileService;
        this.settingsService = settingsService;
        this.callerService = callerService;
        this.auditService = auditService;
        this.clock = clock;
    }

    private static @Nullable String text(final @Nullable String value, final int max) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        if (value.strip().length() > max) {
            throw new BadRequestException("error.text.tooLong", max);
        }
        return value.strip();
    }

    private static @Nullable String longText(final @Nullable String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    private static @Nullable LocalDate date(final @Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (final DateTimeParseException e) {
            throw new BadRequestException("error.version.date");
        }
    }

    // ------------------------------------------------------------------------------------------------------- reading

    /**
     * Whether a version is in the key, whatever the spelling, and has parts the filter matches; null and empty filters
     * match everything.
     */
    public static boolean matches(final MaterialVersion version, final @Nullable MusicKey key, final PartFilter parts) {
        return (key == null || (version.getKey() != null && version.getKey().soundsLike(key)))
                && (parts.isEmpty() || version.getFiles().stream().anyMatch(parts::matchesPart));
    }

    private Caller user() {
        final Caller caller = callerService.current();

        caller.requireUser();
        return caller;
    }

    @Transactional(readOnly = true)
    public @Nullable ManuscriptDto manuscript(final UUID id) {
        final Caller caller = user();

        return manuscriptRepository.findByUuid(id).filter(manuscript -> MaterialDtos.sees(caller, manuscript))
                .map(MaterialDtos::toDto).orElse(null);
    }

    /**
     * The documents of a kind across every spex that the caller sees, by title; with {@code withoutSpex} only those
     * of FGV's own. Without a kind: every document of FGV's own.
     */
    @Transactional(readOnly = true)
    public List<ManuscriptDto> documents(final @Nullable UUID kindId, final boolean withoutSpex) {
        final Caller caller = user();
        final List<Manuscript> found = kindId == null ? manuscriptRepository.findBySpexIdIsNullAndTrashedAtIsNullOrderByTitleAsc()
                : manuscriptRepository.findByKindUuidAndTrashedAtIsNullOrderByTitleAsc(kindId);

        return found.stream()
                .filter(manuscript -> !withoutSpex || manuscript.getSpexId() == null)
                .filter(manuscript -> MaterialDtos.sees(caller, manuscript))
                .map(MaterialDtos::toDto)
                .toList();
    }

    /**
     * How many documents outside the trash of each kind (by its key) the caller sees.
     */
    @Transactional(readOnly = true)
    public Map<Long, Integer> documentCounts() {
        final Caller caller = user();
        final Map<Long, Integer> counts = new HashMap<>();

        manuscriptRepository.findByTrashedAtIsNull().stream()
                .filter(manuscript -> MaterialDtos.sees(caller, manuscript))
                .forEach(manuscript -> counts.merge(manuscript.getKind().getId(), 1, Integer::sum));
        return counts;
    }

    @Transactional(readOnly = true)
    public @Nullable ArrangementDto arrangement(final UUID id) {
        final Caller caller = user();

        return arrangementRepository.findByUuid(id).filter(arrangement -> MaterialDtos.sees(caller, arrangement))
                .map(MaterialDtos::toDto).orElse(null);
    }

    @Transactional(readOnly = true)
    public @Nullable VersionDto version(final UUID id) {
        final Caller caller = user();

        return versionRepository.findByUuid(id).filter(version -> MaterialDtos.sees(caller, version))
                .map(version -> MaterialDtos.toDto(version, caller)).orElse(null);
    }

    /**
     * Versions by id that the caller sees; others are left out.
     */
    @Transactional(readOnly = true)
    public Map<UUID, VersionDto> versionsByIds(final Collection<UUID> ids) {
        final Caller caller = user();

        return ids.isEmpty() ? Map.of() : versionRepository.findByUuidIn(ids).stream()
                .filter(version -> MaterialDtos.sees(caller, version))
                .collect(Collectors.toMap(MaterialVersion::getUuid, version -> MaterialDtos.toDto(version, caller)));
    }

    @Transactional(readOnly = true)
    public Map<UUID, ManuscriptDto> manuscriptsByIds(final Collection<UUID> ids) {
        final Caller caller = user();

        return ids.isEmpty() ? Map.of() : manuscriptRepository.findByUuidIn(ids).stream()
                .filter(manuscript -> MaterialDtos.sees(caller, manuscript))
                .collect(Collectors.toMap(Manuscript::getUuid, MaterialDtos::toDto));
    }

    @Transactional(readOnly = true)
    public Map<UUID, ArrangementDto> arrangementsByIds(final Collection<UUID> ids) {
        final Caller caller = user();

        return ids.isEmpty() ? Map.of() : arrangementRepository.findByUuidIn(ids).stream()
                .filter(arrangement -> MaterialDtos.sees(caller, arrangement))
                .collect(Collectors.toMap(Arrangement::getUuid, MaterialDtos::toDto));
    }

    /**
     * The manuscripts of each spex' family outside the trash that the caller sees.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<ManuscriptDto>> manuscriptsOf(final Collection<UUID> spexIds) {
        final Caller caller = user();
        final Map<UUID, UUID> families = new HashMap<>();

        final Map<UUID, SpexDto> known = spexService.byIds(spexIds);

        spexIds.forEach(id -> families.put(id, known.containsKey(id) ? known.get(id).familyId() : id));

        final Map<UUID, List<ManuscriptDto>> byFamily = manuscriptRepository.findBySpexIdInOrderByIdAsc(new HashSet<>(families.values())).stream()
                .filter(manuscript -> manuscript.getTrashedAt() == null && MaterialDtos.sees(caller, manuscript))
                .map(MaterialDtos::toDto)
                .collect(Collectors.groupingBy(ManuscriptDto::spexId));
        final Map<UUID, List<ManuscriptDto>> result = new LinkedHashMap<>();

        spexIds.forEach(id -> result.put(id, byFamily.getOrDefault(families.get(id), List.of())));
        return result;
    }

    /**
     * The arrangement of each number, when the caller sees it and it is outside the trash.
     */
    @Transactional(readOnly = true)
    public Map<UUID, ArrangementDto> arrangementsOfNumbers(final Collection<UUID> numberIds) {
        final Caller caller = user();

        return numberIds.isEmpty() ? Map.of() : arrangementRepository.findByNumberIdIn(numberIds).stream()
                .filter(arrangement -> arrangement.getTrashedAt() == null && MaterialDtos.sees(caller, arrangement))
                .collect(Collectors.toMap(Arrangement::getNumberId, MaterialDtos::toDto));
    }

    /**
     * The arrangements of a spex' numbers (for a revival, its original's and its own) that the caller sees,
     * in the order of the show; with a key or a part filter, only those with a version that matches.
     */
    @Transactional(readOnly = true)
    public List<ArrangementDto> arrangementsOfSpex(final UUID spexId, final @Nullable MusicKey key, final PartFilter parts) {
        final Caller caller = user();
        final SpexDto spex = spexService.byIds(List.of(spexId)).get(spexId);
        final List<SpexNumber> numbers = numberRepository.inShowOrder(spexId, spex == null ? null : spex.parentId());

        final Map<UUID, Arrangement> arrangements = arrangementRepository.findByNumberIdIn(numbers.stream().map(SpexNumber::getUuid).toList())
                .stream().collect(Collectors.toMap(Arrangement::getNumberId, Function.identity()));

        return numbers.stream()
                .map(number -> arrangements.get(number.getUuid()))
                .filter(Objects::nonNull)
                .filter(arrangement -> arrangement.getTrashedAt() == null && MaterialDtos.sees(caller, arrangement))
                .filter(arrangement -> (key == null && parts.isEmpty()) || arrangement.getVersions().stream()
                        .anyMatch(version -> version.getTrashedAt() == null && MaterialDtos.sees(caller, version) && matches(version, key, parts)))
                .map(MaterialDtos::toDto)
                .toList();
    }

    /**
     * Arrangement versions in a key, whatever the spelling, that the caller sees outside the trash, for search.
     */
    @Transactional(readOnly = true)
    public List<VersionDto> versionsInKey(final MusicKey key, final PartFilter parts, final int limit) {
        final Caller caller = user();

        return versionRepository.findByKind(MaterialKind.ARRANGEMENT).stream()
                .filter(version -> !version.isInTrash() && MaterialDtos.sees(caller, version) && matches(version, key, parts))
                .limit(limit)
                .map(version -> MaterialDtos.toDto(version, caller))
                .toList();
    }

    /**
     * The versions of each manuscript or arrangement that the caller sees, recommended first; editors see trashed
     * versions only in the trash. With a key, only versions in it, whatever the spelling; with a part filter, only versions
     * with matching parts.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<VersionDto>> versionsOf(final Collection<UUID> parentIds, final @Nullable MusicKey key,
                                                  final PartFilter parts) {
        final Caller caller = user();
        final Map<UUID, List<VersionDto>> result = new LinkedHashMap<>();

        // One query for the manuscripts and one for the arrangements, not one per parent: a batch of parents
        final Map<UUID, List<MaterialVersion>> parents = new HashMap<>();

        parentIds.forEach(id -> result.put(id, new ArrayList<>()));
        if (!parentIds.isEmpty()) {
            manuscriptRepository.findByUuidIn(parentIds).forEach(manuscript -> parents.put(manuscript.getUuid(), manuscript.getVersions()));
            arrangementRepository.findByUuidIn(parentIds).forEach(arrangement -> parents.putIfAbsent(arrangement.getUuid(), arrangement.getVersions()));
        }
        for (final UUID id : parentIds) {
            parents.getOrDefault(id, List.of()).stream()
                    .filter(version -> version.getTrashedAt() == null && MaterialDtos.sees(caller, version) && matches(version, key, parts))
                    .sorted(VERSION_ORDER)
                    .forEach(version -> result.get(id).add(MaterialDtos.toDto(version, caller)));
        }
        return result;
    }

    /**
     * The version of an arrangement whose parts the caller's zip of a spex' parts takes ({@link SpexParts#best}), or
     * null when the caller may open none.
     */
    @Transactional(readOnly = true)
    public @Nullable VersionDto partsVersion(final UUID arrangementId, final UUID spexId) {
        final Caller caller = user();

        return arrangementRepository.findByUuid(arrangementId)
                .flatMap(arrangement -> SpexParts.best(arrangement, spexId, SpexParts.openableBy(caller)))
                .map(version -> MaterialDtos.toDto(version, caller))
                .orElse(null);
    }

    /**
     * The most recently changed versions the caller sees.
     */
    @Transactional(readOnly = true)
    public List<VersionDto> recent(final int limit) {
        final Caller caller = user();
        final PageRequest page = PageRequest.of(0, Math.clamp(limit, 1, 100));

        return (caller.isEditor() ? versionRepository.findRecent(page) : versionRepository.findRecentListed(page)).stream()
                .map(version -> MaterialDtos.toDto(version, caller))
                .toList();
    }

    /**
     * How many manuscripts and arrangements of each family, by original, the caller sees outside the trash.
     */
    @Transactional(readOnly = true)
    public Map<UUID, MaterialCount> counts(final Collection<UUID> spexIds) {
        final Caller caller = user();
        final Map<UUID, UUID> familyOf = new HashMap<>();
        final Map<UUID, UUID> spexFamily = spexService.all().stream()
                .collect(Collectors.toMap(SpexDto::id, SpexDto::familyId));

        spexIds.forEach(id -> familyOf.put(id, spexFamily.getOrDefault(id, id)));

        final Map<UUID, Integer> manuscripts = new HashMap<>();
        final Map<UUID, Integer> arrangements = new HashMap<>();

        final Set<UUID> roots = new HashSet<>(familyOf.values());
        final Set<UUID> members = spexFamily.entrySet().stream()
                .filter(entry -> roots.contains(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toCollection(HashSet::new));

        members.addAll(roots);
        manuscriptRepository.findBySpexIdInOrderByIdAsc(members).stream()
                .filter(manuscript -> manuscript.getTrashedAt() == null && MaterialDtos.sees(caller, manuscript))
                .filter(manuscript -> manuscript.getSpexId() != null)
                .forEach(manuscript -> manuscripts.merge(spexFamily.getOrDefault(manuscript.getSpexId(), manuscript.getSpexId()), 1, Integer::sum));

        final Set<UUID> familySpex = spexFamily.entrySet().stream()
                .filter(entry -> familyOf.containsValue(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        final Map<UUID, UUID> numberFamily = numberRepository.findBySpexIdInOrderByActAscPositionAscIdAsc(familySpex).stream()
                .collect(Collectors.toMap(SpexNumber::getUuid, number -> spexFamily.getOrDefault(number.getSpexId(), number.getSpexId())));

        if (!numberFamily.isEmpty()) {
            arrangementRepository.findByNumberIdIn(numberFamily.keySet()).stream()
                    .filter(arrangement -> arrangement.getTrashedAt() == null && MaterialDtos.sees(caller, arrangement))
                    .forEach(arrangement -> arrangements.merge(numberFamily.get(arrangement.getNumberId()), 1, Integer::sum));
        }

        final Map<UUID, MaterialCount> result = new LinkedHashMap<>();

        spexIds.forEach(id -> result.put(id, new MaterialCount(manuscripts.getOrDefault(familyOf.get(id), 0),
                arrangements.getOrDefault(familyOf.get(id), 0))));
        return result;
    }

    /**
     * Original spex without a manuscript outside the trash, newest first, narrowed by the filter; with
     * {@code unpublished}, also those whose manuscripts have no published version.
     */
    @Transactional(readOnly = true)
    public List<UUID> spexWithoutManuscript(final @Nullable MissingFilter filter) {
        callerService.current().requireEditor();

        final MissingFilter wanted = filter == null ? MissingFilter.NONE : filter;
        final Set<UUID> covered = new HashSet<>(wanted.withUnpublished()
                ? manuscriptRepository.findSpexWithPublished()
                : manuscriptRepository.findSpexWithManuscript());
        final @Nullable String q = wanted.text();

        return spexService.all().stream()
                .filter(spex -> spex.parentId() == null && !covered.contains(spex.id()))
                .filter(spex -> wanted.categoryId() == null || wanted.categoryId().equals(spex.categoryId()))
                .filter(spex -> wanted.spexId() == null || wanted.spexId().equals(spex.id()))
                .filter(spex -> q == null || (spex.title() != null && spex.title().toLowerCase(Locale.ROOT).contains(q)))
                .sorted(Comparator.comparing((SpexDto spex) -> spex.year() == null ? 0 : spex.year()).reversed())
                .map(SpexDto::id)
                .toList();
    }

    /**
     * Numbers without an arrangement, by spex, newest spex first, in the order of the show, narrowed by the filter;
     * with {@code unpublished}, also those whose arrangement has no published version. A number Spexipedia retired, or
     * whose arrangement is in the trash, is left out: a number has one arrangement at most, so a new one cannot be made.
     */
    @Transactional(readOnly = true)
    public List<UUID> numbersWithoutArrangement(final @Nullable MissingFilter filter) {
        callerService.current().requireEditor();

        final MissingFilter wanted = filter == null ? MissingFilter.NONE : filter;
        final Set<UUID> covered = new HashSet<>();

        if (wanted.withUnpublished()) {
            covered.addAll(arrangementRepository.findNumbersWithPublished());
            covered.addAll(arrangementRepository.findNumbersWithTrashedArrangement());
        } else {
            covered.addAll(arrangementRepository.findNumbersWithArrangement());
        }

        final Map<UUID, SpexDto> spex = spexService.all().stream()
                .collect(Collectors.toMap(SpexDto::id, Function.identity()));
        final @Nullable String q = wanted.text();

        return numberRepository.findAll().stream()
                .filter(number -> !number.isRetired() && !covered.contains(number.getUuid()))
                .filter(number -> {
                    final @Nullable SpexDto dto = spex.get(number.getSpexId());

                    return (wanted.categoryId() == null || (dto != null && wanted.categoryId().equals(dto.categoryId())))
                            && (wanted.spexId() == null || (dto != null && wanted.spexId().equals(dto.familyId())));
                })
                .filter(number -> q == null || number.getTitle().toLowerCase(Locale.ROOT).contains(q))
                .sorted(Comparator.comparing((SpexNumber number) -> {
                    final var dto = spex.get(number.getSpexId());

                    return dto == null || dto.year() == null ? 0 : dto.year();
                }).reversed().thenComparing(SpexNumber::getSpexId).thenComparing(SpexNumber::getAct).thenComparing(SpexNumber::getPosition))
                .map(SpexNumber::getUuid)
                .toList();
    }

    // ----------------------------------------------------------------------------------------------------- changing

    @Transactional
    public ManuscriptDto createManuscript(final ManuscriptInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final @Nullable Spex spex = input.spexId() == null ? null : original(input.spexId());
        final Manuscript manuscript = new Manuscript();

        manuscript.setSpexId(spex == null ? null : spex.getUuid());
        manuscript.setKind(documentKinds.require(input.kindId(), null));
        manuscript.setTitle(Objects.requireNonNullElse(text(input.title(), MAX_TEXT),
                spex != null && spex.getTitle() != null ? spex.getTitle() : manuscript.getKind().getNameSv()));
        manuscript.setAuthors(text(input.authors(), MAX_AUTHORS));
        manuscript.setDescription(longText(input.description()));
        applyBook(manuscript, input);
        manuscriptRepository.save(manuscript);

        final MaterialVersion version = newVersion(MaterialKind.MANUSCRIPT, "Original", spex == null ? null : spex.getUuid());

        version.setManuscript(manuscript);
        manuscript.getVersions().add(versionRepository.save(version));
        auditService.record("CREATE", "MANUSCRIPT", manuscript.getUuid(), StoredText.of("audit.manuscript.create", manuscript.getTitle()));
        return MaterialDtos.toDto(manuscript);
    }

    @Transactional
    public ManuscriptDto updateManuscript(final UUID id, final ManuscriptInput input) {
        callerService.current().requireEditor();

        final Manuscript manuscript = manuscriptEntity(id);

        manuscript.setTitle(Objects.requireNonNullElse(text(input.title(), MAX_TEXT), manuscript.getTitle()));
        manuscript.setKind(documentKinds.require(input.kindId(), manuscript.getKind()));
        if (input.spexId() != null && !input.spexId().equals(manuscript.getSpexId())) {
            // Filing a document of FGV's own under a spex, or under another; its versions' use follows
            manuscript.setSpexId(original(input.spexId()).getUuid());
            manuscript.getVersions().forEach(version -> version.setUsedInSpexId(manuscript.getSpexId()));
        }
        manuscript.setAuthors(text(input.authors(), MAX_AUTHORS));
        manuscript.setDescription(longText(input.description()));
        applyBook(manuscript, input);
        auditService.record("UPDATE", "MANUSCRIPT", manuscript.getUuid(), StoredText.of("audit.manuscript.update", manuscript.getTitle()));
        return MaterialDtos.toDto(manuscript);
    }

    /**
     * A book's volume and year; other documents have none.
     */
    private static void applyBook(final Manuscript manuscript, final ManuscriptInput input) {
        if (!manuscript.getKind().isBook()) {
            manuscript.setVolume(null);
            manuscript.setPublishedYear(null);
            return;
        }
        if (input.volume() != null && (input.volume() < 1 || input.volume() > 10_000)) {
            throw new BadRequestException("error.field.invalid", "volume");
        }
        manuscript.setVolume(input.volume());
        if (input.publishedYear() != null && !input.publishedYear().isBlank()
                && !input.publishedYear().strip().matches("\\d{4}(-(0[1-9]|1[0-2])(-(0[1-9]|[12]\\d|3[01]))?)?")) {
            throw new BadRequestException("error.field.invalid", "publishedYear");
        }
        manuscript.setPublishedYear(input.publishedYear() == null || input.publishedYear().isBlank() ? null : input.publishedYear().strip());
    }

    /**
     * EDITOR. Replaces a book's songs, in the given order (spec 4.7): each a number from Spexipedia (any spex) or a free
     * title. Only documents of a book kind have songs.
     */
    @Transactional
    public ManuscriptDto setBookSongs(final UUID id, final List<MaterialDtos.BookSongInput> songs) {
        callerService.current().requireEditor();

        final Manuscript manuscript = manuscriptEntity(id);

        if (!manuscript.getKind().isBook()) {
            throw new BadRequestException("error.book.notABook");
        }
        if (songs.size() > MAX_BOOK_SONGS) {
            throw new BadRequestException("error.field.invalid", "songs");
        }

        final java.util.Set<UUID> numbers = numberRepository.findByUuidIn(songs.stream()
                        .map(MaterialDtos.BookSongInput::numberId).filter(Objects::nonNull).distinct().toList())
                .stream().map(SpexNumber::getUuid).collect(java.util.stream.Collectors.toSet());

        manuscript.getSongs().clear();
        for (final MaterialDtos.BookSongInput input : songs) {
            final BookSong song = new BookSong();
            final String title = text(input.title(), MAX_TEXT);

            if (input.numberId() == null && title == null) {
                throw new BadRequestException("error.book.songEmpty");
            }
            if (input.numberId() != null && !numbers.contains(input.numberId())) {
                throw new BadRequestException("error.number.notFound", input.numberId());
            }
            song.setBook(manuscript);
            song.setPosition(manuscript.getSongs().size() + 1);
            song.setNumberId(input.numberId());
            song.setTitle(input.numberId() == null ? title : null);
            song.setTextOnly(Boolean.TRUE.equals(input.textOnly()));
            manuscript.getSongs().add(song);
        }
        auditService.record("UPDATE", "MANUSCRIPT", manuscript.getUuid(), StoredText.of("audit.manuscript.songs", manuscript.getTitle()));
        return MaterialDtos.toDto(manuscript);
    }

    @Transactional
    public ManuscriptDto trashManuscript(final UUID id, final boolean trashed) {
        callerService.current().requireEditor();

        final Manuscript manuscript = manuscriptEntity(id);

        manuscript.setTrashedAt(trashed ? clock.instant() : null);
        auditService.record(trashed ? "TRASH" : "RESTORE", "MANUSCRIPT", manuscript.getUuid(),
                StoredText.of(trashed ? "audit.manuscript.trash" : "audit.manuscript.restore", manuscript.getTitle()));
        return MaterialDtos.toDto(manuscript);
    }

    @Transactional
    public void deleteManuscript(final UUID id) {
        callerService.current().requireAdmin();

        final Manuscript manuscript = manuscriptEntity(id);

        if (manuscript.getTrashedAt() == null) {
            throw new BadRequestException("error.delete.notTrashed");
        }
        List.copyOf(manuscript.getVersions()).forEach(this::deleteVersionEntity);
        manuscriptRepository.delete(manuscript);
        auditService.record("DELETE", "MANUSCRIPT", manuscript.getUuid(), StoredText.of("audit.manuscript.delete", manuscript.getTitle()));
    }

    @Transactional
    public ArrangementDto createArrangement(final ArrangementInput input) {
        callerService.current().requireEditor();
        if (input.numberId() == null) {
            throw new BadRequestException("error.arrangement.numberRequired");
        }

        final SpexNumber number = numberRepository.findByUuid(input.numberId())
                .orElseThrow(() -> new BadRequestException("error.number.notFound", input.numberId()));

        if (arrangementRepository.findByNumberId(number.getUuid()).isPresent()) {
            throw new ConflictException("error.arrangement.exists");
        }

        final Arrangement arrangement = new Arrangement();

        arrangement.setNumberId(number.getUuid());
        arrangement.setDescription(longText(input.description()));
        arrangementRepository.save(arrangement);

        final MaterialVersion version = newVersion(MaterialKind.ARRANGEMENT, "Original", number.getSpexId());

        version.setArrangement(arrangement);
        arrangement.getVersions().add(versionRepository.save(version));
        auditService.record("CREATE", "ARRANGEMENT", arrangement.getUuid(), StoredText.of("audit.arrangement.create", number.getTitle()));
        return MaterialDtos.toDto(arrangement);
    }

    @Transactional
    public ArrangementDto updateArrangement(final UUID id, final ArrangementInput input) {
        callerService.current().requireEditor();

        final Arrangement arrangement = arrangementEntity(id);

        arrangement.setDescription(longText(input.description()));
        auditService.record("UPDATE", "ARRANGEMENT", arrangement.getUuid(), StoredText.of("audit.arrangement.update", numberTitle(arrangement)));
        return MaterialDtos.toDto(arrangement);
    }

    @Transactional
    public ArrangementDto trashArrangement(final UUID id, final boolean trashed) {
        callerService.current().requireEditor();

        final Arrangement arrangement = arrangementEntity(id);

        arrangement.setTrashedAt(trashed ? clock.instant() : null);
        auditService.record(trashed ? "TRASH" : "RESTORE", "ARRANGEMENT", arrangement.getUuid(),
                StoredText.of(trashed ? "audit.arrangement.trash" : "audit.arrangement.restore", numberTitle(arrangement)));
        return MaterialDtos.toDto(arrangement);
    }

    @Transactional
    public void deleteArrangement(final UUID id) {
        callerService.current().requireAdmin();

        final Arrangement arrangement = arrangementEntity(id);

        if (arrangement.getTrashedAt() == null) {
            throw new BadRequestException("error.delete.notTrashed");
        }
        List.copyOf(arrangement.getVersions()).forEach(this::deleteVersionEntity);
        arrangementRepository.delete(arrangement);
        auditService.record("DELETE", "ARRANGEMENT", arrangement.getUuid(), StoredText.of("audit.arrangement.delete", numberTitle(arrangement)));
    }

    @Transactional
    public VersionDto createVersion(final UUID parentId, final VersionInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final Manuscript manuscript = manuscriptRepository.findByUuid(parentId).orElse(null);
        final Arrangement arrangement = manuscript != null ? null : arrangementRepository.findByUuid(parentId)
                .orElseThrow(() -> new ResourceNotFoundException("error.version.parentNotFound", parentId));
        final MaterialVersion version = newVersion(manuscript != null ? MaterialKind.MANUSCRIPT : MaterialKind.ARRANGEMENT, "", null);

        version.setManuscript(manuscript);
        version.setArrangement(arrangement);
        apply(version, input);
        versionRepository.save(version);
        (manuscript != null ? manuscript.getVersions() : Objects.requireNonNull(arrangement).getVersions()).add(version);
        auditService.record("CREATE", "VERSION", version.getUuid(), StoredText.of("audit.version.create", version.getLabel(), parentTitle(version)));
        return MaterialDtos.toDto(version, caller);
    }

    @Transactional
    public VersionDto updateVersion(final UUID id, final VersionInput input) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final MaterialVersion version = versionEntity(id);

        apply(version, input);
        auditService.record("UPDATE", "VERSION", version.getUuid(), StoredText.of("audit.version.update", version.getLabel(), parentTitle(version)));
        return MaterialDtos.toDto(version, caller);
    }

    @Transactional
    public VersionDto copyVersion(final UUID id) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final MaterialVersion source = versionEntity(id);
        final MaterialVersion copy = newVersion(source.getKind(), "Kopia av " + source.getLabel(), source.getUsedInSpexId());

        copy.setManuscript(source.getManuscript());
        copy.setArrangement(source.getArrangement());
        copy.setLabel(copy.getLabel().length() > MAX_TEXT ? copy.getLabel().substring(0, MAX_TEXT) : copy.getLabel());
        copy.setDate(source.getDate());
        copy.setNotes(source.getNotes());
        copy.setArranger(source.getArranger());
        copy.setKey(source.getKey());
        copy.getModulations().addAll(source.getModulations());
        copy.setTempo(source.getTempo());
        copy.setDuration(source.getDuration());
        copy.setRestricted(source.isRestricted());
        source.getInstrumentation().forEach(entry ->
                copy.getInstrumentation().add(new InstrumentationEntry(entry.getInstrument(), entry.getCount(), entry.getPosition())));
        versionRepository.save(copy);
        auditService.record("CREATE", "VERSION", copy.getUuid(), StoredText.of("audit.version.copy", source.getLabel(), parentTitle(source)));
        return MaterialDtos.toDto(copy, caller);
    }

    @Transactional
    public VersionDto publishVersion(final UUID id, final boolean published) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final MaterialVersion version = versionEntity(id);

        setPublished(version, published);
        return MaterialDtos.toDto(version, caller);
    }

    /**
     * EDITOR. Publishes the versions given, or without ids every unpublished version outside the trash (of the kind,
     * when given), each as {@link #publishVersion(UUID, boolean)} does (audit log). Versions already published, in the
     * trash, or without files and not a book's ({@link MaterialVersion#isBulkPublishable()}) are left as they are.
     * Returns how many were published.
     */
    @Transactional
    public int publishVersions(final @Nullable List<UUID> ids, final @Nullable MaterialKind kind) {
        callerService.current().requireEditor();
        if (ids != null && ids.size() > MAX_BULK) {
            throw new BadRequestException("error.version.tooMany", MAX_BULK);
        }

        final List<MaterialVersion> versions = ids == null ? versionRepository.findUnpublishedListed()
                : ids.stream().distinct().map(this::versionEntity).toList();
        int published = 0;

        for (final MaterialVersion version : versions) {
            if (!version.isPublished() && !version.isInTrash() && version.isBulkPublishable()
                    && (kind == null || version.getKind() == kind)) {
                setPublished(version, true);
                published++;
            }
        }
        return published;
    }

    /**
     * EDITOR. Unpublished versions outside the trash that publishing many at once takes (with files, or a book's),
     * oldest first, e.g. what an import brought.
     */
    @Transactional(readOnly = true)
    public List<VersionDto> unpublished() {
        final Caller caller = callerService.current();

        caller.requireEditor();
        return versionRepository.findUnpublishedListed().stream()
                .filter(MaterialVersion::isBulkPublishable)
                .map(version -> MaterialDtos.toDto(version, caller))
                .toList();
    }

    private void setPublished(final MaterialVersion version, final boolean published) {
        if (version.isPublished() != published) {
            version.setPublished(published);
            version.setPublishedAt(published ? clock.instant() : null);
            auditService.record(published ? "PUBLISH" : "UNPUBLISH", "VERSION", version.getUuid(),
                    StoredText.of(published ? "audit.version.publish" : "audit.version.unpublish", version.getLabel(), parentTitle(version)));
        }
    }

    @Transactional
    public VersionDto recommendVersion(final UUID id, final boolean recommended) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final MaterialVersion version = versionEntity(id);
        final List<MaterialVersion> siblings = version.getManuscript() != null ? version.getManuscript().getVersions()
                : Objects.requireNonNull(version.getArrangement()).getVersions();

        if (recommended) {
            siblings.forEach(sibling -> sibling.setRecommended(sibling.getId().equals(version.getId())));
        } else {
            version.setRecommended(false);
        }
        auditService.record("UPDATE", "VERSION", version.getUuid(),
                StoredText.of(recommended ? "audit.version.recommend" : "audit.version.unrecommend", version.getLabel(), parentTitle(version)));
        return MaterialDtos.toDto(version, caller);
    }

    @Transactional
    public VersionDto trashVersion(final UUID id, final boolean trashed) {
        final Caller caller = callerService.current();

        caller.requireEditor();

        final MaterialVersion version = versionEntity(id);

        version.setTrashedAt(trashed ? clock.instant() : null);
        if (trashed) {
            version.setRecommended(false);
        }
        auditService.record(trashed ? "TRASH" : "RESTORE", "VERSION", version.getUuid(),
                StoredText.of(trashed ? "audit.version.trash" : "audit.version.restore", version.getLabel(), parentTitle(version)));
        return MaterialDtos.toDto(version, caller);
    }

    @Transactional
    public void deleteVersion(final UUID id) {
        callerService.current().requireAdmin();

        final MaterialVersion version = versionEntity(id);

        if (!version.isInTrash()) {
            throw new BadRequestException("error.delete.notTrashed");
        }
        deleteVersionEntity(version);
        auditService.record("DELETE", "VERSION", version.getUuid(), StoredText.of("audit.version.delete", version.getLabel(), parentTitle(version)));
    }

    /**
     * Deletes everything in the trash with its files.
     *
     * @return how many manuscripts, arrangements, versions and files trashed on their own were deleted
     */
    @Transactional
    public int emptyTrash() {
        callerService.current().requireAdmin();

        int deleted = 0;

        for (final Manuscript manuscript : manuscriptRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()) {
            List.copyOf(manuscript.getVersions()).forEach(this::deleteVersionEntity);
            manuscriptRepository.delete(manuscript);
            deleted++;
        }
        for (final Arrangement arrangement : arrangementRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()) {
            List.copyOf(arrangement.getVersions()).forEach(this::deleteVersionEntity);
            arrangementRepository.delete(arrangement);
            deleted++;
        }
        for (final MaterialVersion version : versionRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc()) {
            deleteVersionEntity(version);
            deleted++;
        }
        // Those of the versions above are gone with them
        final List<ArchiveFile> files = fileService.trashed();

        fileService.deleteAll(files);
        deleted += files.size();
        auditService.record("DELETE", "TRASH", null, StoredText.of("audit.trash.empty", deleted));
        return deleted;
    }

    /**
     * What is in the trash: manuscripts and arrangements, and versions and files trashed on their own.
     */
    @Transactional(readOnly = true)
    public TrashDto trash() {
        final Caller caller = callerService.current();

        caller.requireEditor();
        return new TrashDto(
                manuscriptRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream().map(MaterialDtos::toDto).toList(),
                arrangementRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream().map(MaterialDtos::toDto).toList(),
                versionRepository.findByTrashedAtIsNotNullOrderByTrashedAtDesc().stream()
                        .filter(version -> (version.getManuscript() == null || version.getManuscript().getTrashedAt() == null)
                                && (version.getArrangement() == null || version.getArrangement().getTrashedAt() == null))
                        .map(version -> MaterialDtos.toDto(version, caller))
                        .toList(),
                fileService.trashed().stream()
                        .map(file -> new TrashedFileDto(FileDtos.toDto(file, false, true), MaterialDtos.toDto(file.getVersion(), caller)))
                        .toList());
    }

    private void deleteVersionEntity(final MaterialVersion version) {
        fileService.deleteAll(fileService.allOf(version));
        if (version.getManuscript() != null) {
            version.getManuscript().getVersions().remove(version);
        }
        if (version.getArrangement() != null) {
            version.getArrangement().getVersions().remove(version);
        }
        versionRepository.delete(version);
    }

    private MaterialVersion newVersion(final MaterialKind kind, final String label, final @Nullable UUID usedIn) {
        final MaterialVersion version = new MaterialVersion();
        final var settings = settingsService.current();

        version.setKind(kind);
        version.setLabel(label);
        version.setUsedInSpexId(usedIn);
        version.setRestricted(kind == MaterialKind.ARRANGEMENT ? settings.isArrangementRestricted() : settings.isManuscriptRestricted());
        return version;
    }

    private void apply(final MaterialVersion version, final VersionInput input) {
        final String label = text(input.label(), MAX_TEXT);

        if (label == null) {
            throw new BadRequestException("error.version.labelRequired");
        }
        version.setLabel(label);
        final @Nullable UUID family = input.usedInSpexId() == null ? null : familySpex(version);

        if (input.usedInSpexId() != null && (family == null || !spexService.family(family).contains(input.usedInSpexId()))) {
            throw new BadRequestException("error.version.usedIn");
        }
        version.setUsedInSpexId(input.usedInSpexId());
        version.setDate(date(input.date()));
        version.setNotes(longText(input.notes()));
        if (input.restricted() != null) {
            version.setRestricted(input.restricted());
        }
        if (version.getKind() == MaterialKind.ARRANGEMENT) {
            version.setArranger(text(input.arranger(), MAX_TEXT));
            version.setKey(input.key());
            if (input.modulations() != null) {
                if (input.modulations().size() > MAX_MODULATIONS) {
                    throw new BadRequestException("error.version.modulations", MAX_MODULATIONS);
                }
                version.getModulations().clear();
                version.getModulations().addAll(input.modulations());
            }
            version.setTempo(text(input.tempo(), 100));
            version.setDuration(text(input.duration(), 100));
            if (input.instrumentation() != null) {
                setInstrumentation(version, input.instrumentation());
            }
        }
    }

    private void setInstrumentation(final MaterialVersion version, final List<InstrumentationInput> entries) {
        final Map<UUID, Instrument> instruments = new HashMap<>();
        final Set<UUID> seen = new HashSet<>();

        version.getInstrumentation().clear();
        for (final InstrumentationInput entry : entries) {
            if (entry.count() < 1 || entry.count() > MAX_INSTRUMENT_COUNT || !seen.add(entry.instrumentId())) {
                throw new BadRequestException("error.version.instrumentation");
            }

            final Instrument instrument = instruments.computeIfAbsent(entry.instrumentId(), instrumentId -> instrumentRepository.findByUuid(instrumentId)
                    .orElseThrow(() -> new BadRequestException("error.instrument.notFound", instrumentId)));

            version.getInstrumentation().add(new InstrumentationEntry(instrument, entry.count(), version.getInstrumentation().size() + 1));
        }
    }

    /**
     * The spex a document belongs to: an original or a revival.
     */
    private Spex original(final UUID spexId) {
        return spexService.require(spexId);
    }

    /**
     * The spex whose family a version may be used in: the manuscript's spex or the arrangement's number's spex; none
     * for a document of FGV's own.
     */
    private @Nullable UUID familySpex(final MaterialVersion version) {
        if (version.getManuscript() != null) {
            return version.getManuscript().getSpexId();
        }
        return numberRepository.findByUuid(Objects.requireNonNull(version.getArrangement()).getNumberId())
                .map(SpexNumber::getSpexId)
                .orElseThrow(() -> new BadRequestException("error.number.notFound", version.getArrangement().getNumberId()));
    }

    /**
     * For the audit log: the manuscript's title or the arrangement's number's.
     */
    private Object parentTitle(final MaterialVersion version) {
        return version.getManuscript() != null ? version.getManuscript().getTitle()
                : numberTitle(Objects.requireNonNull(version.getArrangement()));
    }

    /**
     * For the audit log: the number's title, or that it is unknown.
     */
    private Object numberTitle(final Arrangement arrangement) {
        return numberRepository.findByUuid(arrangement.getNumberId()).<Object>map(SpexNumber::getTitle).orElse(StoredText.of("audit.unknownNumber"));
    }

    private Manuscript manuscriptEntity(final UUID id) {
        return manuscriptRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.manuscript.notFound", id));
    }

    private Arrangement arrangementEntity(final UUID id) {
        return arrangementRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.arrangement.notFound", id));
    }

    // ------------------------------------------------------------------------------------------- the import API

    /**
     * The optimistic-lock version of a document, an arrangement or a version, or null when it is gone.
     */
    @Transactional(readOnly = true)
    public @Nullable Long recordVersion(final UUID id) {
        return manuscriptRepository.findByUuid(id).map(Manuscript::getLockVersion)
                .or(() -> arrangementRepository.findByUuid(id).map(Arrangement::getLockVersion))
                .or(() -> versionRepository.findByUuid(id).map(MaterialVersion::getLockVersion))
                .orElse(null);
    }

    /**
     * The arrangement of a number, if it has one: an import adds to it instead of failing on a second one.
     */
    @Transactional(readOnly = true)
    public @Nullable UUID arrangementOfNumber(final UUID numberId) {
        return arrangementRepository.findByNumberId(numberId).map(Arrangement::getUuid).orElse(null);
    }

    /**
     * The version a new document or arrangement starts with ("Original", without files, also in the trash), when it is
     * still its only one: the import's first version takes it over instead of adding a second.
     */
    @Transactional(readOnly = true)
    public @Nullable UUID untouchedOriginal(final UUID parentId) {
        final List<MaterialVersion> versions = manuscriptRepository.findByUuid(parentId).map(Manuscript::getVersions)
                .or(() -> arrangementRepository.findByUuid(parentId).map(Arrangement::getVersions))
                .orElse(List.of());

        return versions.size() == 1 && fileService.allOf(versions.getFirst()).isEmpty() && !versions.getFirst().isPublished()
                ? versions.getFirst().getUuid() : null;
    }

    /**
     * EDITOR (an import's forget). Deletes an imported document, arrangement or version that nobody has published,
     * with its files; returns whether it was deleted.
     */
    @Transactional
    public boolean forget(final UUID id) {
        callerService.current().requireEditor();

        final Manuscript manuscript = manuscriptRepository.findByUuid(id).orElse(null);

        if (manuscript != null) {
            if (manuscript.getVersions().stream().anyMatch(MaterialVersion::isPublished)) {
                return false;
            }
            List.copyOf(manuscript.getVersions()).forEach(this::deleteVersionEntity);
            manuscriptRepository.delete(manuscript);
            auditService.record("DELETE", "MANUSCRIPT", id, StoredText.of("audit.manuscript.forgetImported", manuscript.getTitle()));
            return true;
        }

        final Arrangement arrangement = arrangementRepository.findByUuid(id).orElse(null);

        if (arrangement != null) {
            if (arrangement.getVersions().stream().anyMatch(MaterialVersion::isPublished)) {
                return false;
            }
            List.copyOf(arrangement.getVersions()).forEach(this::deleteVersionEntity);
            arrangementRepository.delete(arrangement);
            auditService.record("DELETE", "ARRANGEMENT", id, StoredText.of("audit.arrangement.forgetImported", numberTitle(arrangement)));
            return true;
        }

        final MaterialVersion version = versionRepository.findByUuid(id).orElse(null);

        if (version == null || version.isPublished()) {
            return false;
        }
        deleteVersionEntity(version);
        auditService.record("DELETE", "VERSION", id, StoredText.of("audit.version.forgetImported", version.getLabel()));
        return true;
    }

    private MaterialVersion versionEntity(final UUID id) {
        return versionRepository.findByUuid(id).orElseThrow(() -> new ResourceNotFoundException("error.version.notFound", id));
    }

    /**
     * Narrows the lists of missing material: a category, an original spex (with its revivals' numbers), text in the
     * title (the spex' or the number's), and whether what has only unpublished versions counts as missing.
     */
    public record MissingFilter(@Nullable UUID categoryId, @Nullable UUID spexId, @Nullable String q,
                                @Nullable Boolean unpublished) {

        static final MissingFilter NONE = new MissingFilter(null, null, null, null);

        boolean withUnpublished() {
            return Boolean.TRUE.equals(unpublished);
        }

        /**
         * The text to look for, in lower case, or null for any.
         */
        @Nullable String text() {
            return StringUtils.hasText(q) ? q.strip().toLowerCase(Locale.ROOT) : null;
        }
    }

    /**
     * How many manuscripts and arrangements a spex' family has that the caller sees.
     */
    public record MaterialCount(int manuscripts, int arrangements) {
    }

    public record TrashDto(List<ManuscriptDto> manuscripts, List<ArrangementDto> arrangements,
                           List<VersionDto> versions, List<TrashedFileDto> files) {
    }

    /**
     * A file trashed on its own, with the version it goes back to.
     */
    public record TrashedFileDto(FileDtos.FileDto file, VersionDto version) {
    }
}
