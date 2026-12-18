package md.ttm.service.tournament;

import md.ttm.common.BusinessException;
import md.ttm.common.Texts;
import md.ttm.model.player.Player;
import md.ttm.model.tournament.MatchOutcome;
import md.ttm.model.tournament.PrizeDistribution;
import md.ttm.model.tournament.Tournament;
import md.ttm.model.tournament.TournamentMatch;
import md.ttm.model.tournament.TournamentFormat;
import md.ttm.model.tournament.TournamentGroup;
import md.ttm.model.tournament.TournamentGroupMember;
import md.ttm.model.tournament.TournamentParticipant;
import md.ttm.model.tournament.TournamentStage;
import md.ttm.model.tournament.TournamentStatus;
import md.ttm.model.tournament.KnockoutType;
import md.ttm.model.tournament.ParticipantStatus;
import md.ttm.model.notification.NotificationType;
import md.ttm.service.notification.NotificationService;
import md.ttm.model.tournament.TournamentTiebreak;
import md.ttm.repository.TournamentTiebreakRepository;
import md.ttm.model.user.AppUser;
import md.ttm.model.rating.RatingHistory;
import md.ttm.repository.AppUserRepository;
import md.ttm.repository.RatingHistoryRepository;
import md.ttm.repository.TournamentGroupMemberRepository;
import md.ttm.repository.TournamentGroupRepository;
import md.ttm.repository.PlayerRepository;
import md.ttm.repository.TournamentMatchRepository;
import md.ttm.repository.TournamentParticipantRepository;
import md.ttm.repository.TournamentRepository;
import md.ttm.security.SecurityUtils;
import md.ttm.service.rating.RatingService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.random.RandomGenerator;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.TreeMap;

/**
 * Turneele: creare, înscriere, începere, rezultate și clasament.
 * <ul>
 *     <li>Oricine poate vedea turneele.</li>
 *     <li>Utilizatorul logat se poate înscrie / retrage cât timp înscrierea e deschisă.</li>
 *     <li>Participanții unui turneu început pot introduce rezultatele meciurilor lui.</li>
 *     <li>Administratorul și managerul de turnee fac orice cu turneele: creează turneul (nume și dată), îl pornește alegând
 *     configurarea (tip, seturi, turneu comercial), corectează rezultate.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class TournamentService {

    private static final Set<Integer> ALLOWED_BEST_OF = Set.of(3, 5, 7);

    private final TournamentRepository tournamentRepository;
    private final TournamentParticipantRepository participantRepository;
    private final TournamentMatchRepository matchRepository;
    private final PlayerRepository playerRepository;
    private final AppUserRepository userRepository;
    private final RatingHistoryRepository historyRepository;
    private final RatingService ratingService;
    private final TournamentGroupRepository groupRepository;
    private final TournamentGroupMemberRepository memberRepository;
    private final TournamentTiebreakRepository tiebreakRepository;
    private final NotificationService notificationService;

    public TournamentService(TournamentRepository tournamentRepository,
                             TournamentParticipantRepository participantRepository,
                             TournamentMatchRepository matchRepository,
                             PlayerRepository playerRepository,
                             AppUserRepository userRepository,
                             RatingHistoryRepository historyRepository,
                             RatingService ratingService,
                             TournamentGroupRepository groupRepository,
                             TournamentGroupMemberRepository memberRepository,
                             TournamentTiebreakRepository tiebreakRepository,
                             NotificationService notificationService) {
        this.tiebreakRepository = tiebreakRepository;
        this.notificationService = notificationService;
        this.groupRepository = groupRepository;
        this.memberRepository = memberRepository;
        this.historyRepository = historyRepository;
        this.ratingService = ratingService;
        this.tournamentRepository = tournamentRepository;
        this.participantRepository = participantRepository;
        this.matchRepository = matchRepository;
        this.playerRepository = playerRepository;
        this.userRepository = userRepository;
    }

    // ------------------------------------------------------------------
    // Citire
    // ------------------------------------------------------------------

    /** Toate turneele, cele mai recente primele. */
    public List<TournamentSummary> findAll() {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : participantRepository.countByTournament()) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        Map<Long, Long> pending = new HashMap<>();
        if (SecurityUtils.canManageTournaments()) {
            for (Object[] row : participantRepository.countPendingByTournament()) {
                pending.put((Long) row[0], (Long) row[1]);
            }
        }
        return tournamentRepository.findAllByOrderByTournamentDateDescIdDesc().stream()
                .map(t -> new TournamentSummary(t, counts.getOrDefault(t.getId(), 0L), pending.getOrDefault(t.getId(), 0L)))
                .toList();
    }

    /**
     * Locurile 1, 2, 3 (și câștigarea Finalei 2) ale fiecărui jucător în turneele încheiate, după id-ul jucătorului.
     * Locurile împărțite se numără pentru fiecare jucător de pe ele.
     */
    @Transactional(readOnly = true)
    public Map<Long, Podium> podiums() {
        Map<Long, int[]> counts = new HashMap<>();
        for (Tournament tournament : tournamentRepository.findByStatusOrderByTournamentDateAscIdAsc(TournamentStatus.FINISHED)) {
            TournamentDetails details = details(tournament);
            Map<Long, Long> playerOf = new HashMap<>();
            details.participants().forEach(p -> playerOf.put(p.getId(), p.getPlayer().getId()));
            java.util.function.BiConsumer<Long, Integer> count = (participantId, index) -> {
                Long playerId = playerOf.get(participantId);
                if (playerId != null) {
                    counts.computeIfAbsent(playerId, k -> new int[4])[index]++;
                }
            };
            if (tournament.isKnockoutFormat()) {
                List<KnockoutView> brackets = details.knockouts();
                if (!brackets.isEmpty()) {
                    brackets.get(0).state().placings().stream()
                            .filter(p -> p.place() <= 3)
                            .forEach(p -> count.accept(p.participantId(), p.place() - 1));
                }
                if (brackets.size() > 1) {
                    brackets.get(1).state().placings().stream()
                            .filter(p -> p.place() == 1)
                            .forEach(p -> count.accept(p.participantId(), 3));
                }
            } else if (tournament.isGroupsFormat()) {
                if (!details.finals().isEmpty()) {
                    details.finals().get(0).standings().stream()
                            .filter(r -> r.place() <= 3)
                            .forEach(r -> count.accept(r.id(), r.place() - 1));
                }
                if (details.finals().size() > 1) {
                    details.finals().get(1).standings().stream()
                            .filter(r -> r.place() == 1)
                            .forEach(r -> count.accept(r.id(), 3));
                }
            } else {
                details.standings().stream()
                        .filter(r -> r.place() <= 3)
                        .forEach(r -> count.accept(r.id(), r.place() - 1));
            }
        }
        Map<Long, Podium> result = new HashMap<>();
        counts.forEach((playerId, c) -> result.put(playerId, new Podium(c[0], c[1], c[2], c[3])));
        return result;
    }

    public Optional<TournamentDetails> findDetails(Long tournamentId) {
        return tournamentRepository.findById(tournamentId).map(this::details);
    }

    /** Jucătorii care pot fi adăugați de organizator (încă neînscriși), după rating. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    public List<Player> findPlayersNotRegistered(Long tournamentId) {
        Set<Long> registered = new HashSet<>();
        participantRepository.findByTournamentIdWithPlayer(tournamentId)
                .forEach(p -> registered.add(p.getPlayer().getId()));
        // cererile neconfirmate rămân în listă: adăugarea de către organizator le confirmă
        return playerRepository.findAllByOrderByRatingDescLastNameAscFirstNameAsc().stream()
                .filter(p -> !registered.contains(p.getId()))
                .toList();
    }

    // ------------------------------------------------------------------
    // Administrare turneu
    // ------------------------------------------------------------------

    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public Tournament create(TournamentForm form) {
        Tournament tournament = new Tournament();
        apply(form, tournament);
        return tournamentRepository.save(tournament);
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public Tournament update(Long tournamentId, TournamentForm form) {
        Tournament tournament = requireTournament(tournamentId);
        if (!tournament.isRegistrationOpen()) {
            throw new BusinessException("Turneul a început; datele lui nu mai pot fi modificate");
        }
        apply(form, tournament);
        return tournamentRepository.save(tournament);
    }

    /** Șterge turneul cu toți participanții și meciurile lui. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void delete(Long tournamentId) {
        Tournament tournament = requireTournament(tournamentId);
        boolean rated = tournament.getStatus() == TournamentStatus.FINISHED;
        tournamentRepository.deleteWithChildren(tournament.getId());
        if (rated) {
            ratingService.recalculateAll();
        }
    }

    // ------------------------------------------------------------------
    // Înscriere
    // ------------------------------------------------------------------

    /**
     * Utilizatorul curent cere înscrierea la turneu. Cererea așteaptă confirmarea unui organizator,
     * care primește o notificare; organizatorii (administrator, manager de turnee) și utilizatorii marcați
     * „fără confirmare” se înscriu direct.
     */
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public TournamentParticipant registerSelf(Long tournamentId) {
        Player player = currentPlayer()
                .orElseThrow(() -> new BusinessException("Contul nu are un profil de jucător"));
        Tournament tournament = requireTournament(tournamentId);
        boolean direct = SecurityUtils.canManageTournaments()
                || SecurityUtils.currentUsername().flatMap(userRepository::findByUsername).map(AppUser::isTrusted).orElse(false);
        TournamentParticipant participant = register(tournament, player,
                direct ? ParticipantStatus.CONFIRMED : ParticipantStatus.PENDING);
        if (!direct) {
            notificationService.notifyOrganizers(NotificationType.REGISTRATION_REQUESTED, tournament, player.getDisplayName());
        }
        return participant;
    }

    /** Organizatorul confirmă o cerere de înscriere; jucătorul primește o notificare. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void confirmParticipant(Long tournamentId, Long participantId) {
        Tournament tournament = requireOpenTournament(tournamentId);
        TournamentParticipant participant = requirePending(tournamentId, participantId);
        participant.setStatus(ParticipantStatus.CONFIRMED);
        participantRepository.save(participant);
        notificationService.notifyPlayer(participant.getPlayer(), NotificationType.REGISTRATION_CONFIRMED, tournament);
    }

    /** Organizatorul respinge o cerere de înscriere; jucătorul primește o notificare. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void rejectParticipant(Long tournamentId, Long participantId) {
        Tournament tournament = requireOpenTournament(tournamentId);
        TournamentParticipant participant = requirePending(tournamentId, participantId);
        participantRepository.delete(participant);
        notificationService.notifyPlayer(participant.getPlayer(), NotificationType.REGISTRATION_REJECTED, tournament);
    }

    private TournamentParticipant requirePending(Long tournamentId, Long participantId) {
        return participantRepository.findById(participantId)
                .filter(p -> p.getTournament().getId().equals(tournamentId) && !p.isConfirmed())
                .orElseThrow(() -> new BusinessException("Cererea de înscriere nu mai există"));
    }

    /** Utilizatorul curent se retrage de la turneu (doar înainte de începere). */
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public void unregisterSelf(Long tournamentId) {
        Tournament tournament = requireOpenTournament(tournamentId);
        Player player = currentPlayer()
                .orElseThrow(() -> new BusinessException("Contul nu are un profil de jucător"));
        TournamentParticipant participant = participantRepository
                .findByTournamentIdAndPlayerId(tournament.getId(), player.getId())
                .orElseThrow(() -> new BusinessException("Nu sunteți înscris la acest turneu"));
        participantRepository.delete(participant);
        if (!participant.isConfirmed()) {
            notificationService.withdrawRequest(player, tournament);
        }
    }

    /** Organizatorul înscrie un jucător, confirmat direct; dacă jucătorul ceruse deja înscrierea, cererea se confirmă. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public TournamentParticipant addParticipant(Long tournamentId, Long playerId) {
        Player player = playerRepository.findById(playerId)
                .orElseThrow(() -> new BusinessException("Jucătorul nu mai există"));
        Tournament tournament = requireTournament(tournamentId);
        Optional<TournamentParticipant> request = participantRepository.findByTournamentIdAndPlayerId(tournamentId, playerId)
                .filter(p -> !p.isConfirmed());
        if (request.isPresent() && tournament.isRegistrationOpen()) {
            confirmParticipant(tournamentId, request.get().getId());
            return request.get();
        }
        return register(tournament, player, ParticipantStatus.CONFIRMED);
    }

    /** Organizatorul înscrie deodată mai mulți jucători; dacă unul nu poate fi înscris, nu se înscrie niciunul. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public int addParticipants(Long tournamentId, Collection<Long> playerIds) {
        if (playerIds == null || playerIds.isEmpty()) {
            throw new BusinessException("Alegeți cel puțin un jucător");
        }
        for (Long playerId : new LinkedHashSet<>(playerIds)) {
            addParticipant(tournamentId, playerId);
        }
        return new LinkedHashSet<>(playerIds).size();
    }

    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void removeParticipant(Long tournamentId, Long participantId) {
        requireOpenTournament(tournamentId);
        TournamentParticipant participant = participantRepository.findById(participantId)
                .filter(p -> p.getTournament().getId().equals(tournamentId))
                .orElseThrow(() -> new BusinessException("Participantul nu mai este înscris"));
        participantRepository.delete(participant);
    }

    // ------------------------------------------------------------------
    // Editarea grupelor după începere
    // ------------------------------------------------------------------

    /**
     * Adaugă jucători într-un turneu început: în tabelul Round Robin ({@code groupId == null}), într-o grupă (cât
     * timp se joacă etapa grupelor) sau într-o finală (în etapa finalelor). Fiecare jucător nou primește meciuri cu
     * toți ceilalți din tabel, puse în tururile în care amândoi sunt liberi (altfel în tururi noi).
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public int addPlayersToTable(Long tournamentId, Long groupId, Collection<Long> playerIds) {
        if (playerIds == null || playerIds.isEmpty()) {
            throw new BusinessException("Alegeți cel puțin un jucător");
        }
        Tournament tournament = requireTournament(tournamentId);
        TournamentGroup group = requireEditableTable(tournament, groupId);
        int added = 0;
        for (Long playerId : new LinkedHashSet<>(playerIds)) {
            Player player = playerRepository.findById(playerId)
                    .orElseThrow(() -> new BusinessException("Jucătorul nu mai există"));
            List<TournamentParticipant> participants = participantRepository.findByTournamentIdWithPlayer(tournamentId);
            TournamentParticipant existing = participants.stream()
                    .filter(p -> p.getPlayer().getId().equals(playerId))
                    .findFirst().orElse(null);
            if (existing != null) {
                // un jucător scos dintr-o finală (dar rămas în turneu) poate fi pus înapoi într-o finală
                if (group == null || !group.isFinal() || inAnyFinal(tournamentId, existing.getId())) {
                    throw new BusinessException("{0} este deja înscris la acest turneu", player.getDisplayName());
                }
                List<TournamentGroupMember> all = memberRepository.findByTournamentIdWithParticipants(tournamentId);
                Set<Long> stageOneMates = all.stream()
                        .filter(m -> m.getGroup().isGroupStage() && m.getParticipant().getId().equals(existing.getId()))
                        .map(m -> m.getGroup().getId())
                        .flatMap(gid -> all.stream().filter(m -> m.getGroup().getId().equals(gid)))
                        .map(m -> m.getParticipant().getId())
                        .collect(Collectors.toSet());
                List<TournamentGroupMember> members = all.stream()
                        .filter(m -> m.getGroup().getId().equals(group.getId()))
                        .toList();
                memberRepository.saveAndFlush(new TournamentGroupMember(group, existing, members.size() + 1));
                // cu cei din aceeași grupă nu se mai joacă: rezultatul din etapa 1 se preia în finală
                List<TournamentParticipant> opponents = members.stream()
                        .map(TournamentGroupMember::getParticipant)
                        .filter(p -> !stageOneMates.contains(p.getId()))
                        .toList();
                scheduleNewPlayer(tournament, group, existing, opponents);
                added++;
                continue;
            }
            TournamentParticipant participant = new TournamentParticipant(tournament, player);
            participant.setStatus(ParticipantStatus.CONFIRMED);
            participant.setSeed(participants.stream().mapToInt(p -> p.getSeed() != null ? p.getSeed() : 0).max().orElse(0) + 1);
            participant.setSeedRating(player.getRating());
            participantRepository.saveAndFlush(participant);

            List<TournamentParticipant> opponents;
            if (group == null) {
                opponents = participants;
            } else {
                List<TournamentGroupMember> members = memberRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                        .filter(m -> m.getGroup().getId().equals(group.getId()))
                        .toList();
                opponents = members.stream().map(TournamentGroupMember::getParticipant).toList();
                memberRepository.saveAndFlush(new TournamentGroupMember(group, participant, members.size() + 1));
            }
            scheduleNewPlayer(tournament, group, participant, opponents);
            added++;
        }
        deleteTiebreaks(tournamentId, group);
        return added;
    }

    /**
     * Scoate un jucător dintr-un tabel al unui turneu început; meciurile lui din acel tabel (cu rezultate cu tot) se
     * șterg. Din tabelul Round Robin sau dintr-o grupă jucătorul iese din turneu; dintr-o finală iese doar din finală.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void removePlayerFromTable(Long tournamentId, Long groupId, Long participantId) {
        Tournament tournament = requireTournament(tournamentId);
        TournamentGroup group = requireEditableTable(tournament, groupId);
        TournamentParticipant participant = participantRepository.findById(participantId)
                .filter(p -> p.getTournament().getId().equals(tournamentId))
                .orElseThrow(() -> new BusinessException("Participantul nu mai este înscris"));
        Long tableId = group != null ? group.getId() : null;
        matchRepository.deleteAll(matchRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                .filter(m -> java.util.Objects.equals(m.getGroup() != null ? m.getGroup().getId() : null, tableId))
                .filter(m -> m.getParticipantA().getId().equals(participantId) || m.getParticipantB().getId().equals(participantId))
                .toList());
        matchRepository.flush();
        deleteTiebreaks(tournamentId, group);
        if (group == null || group.isGroupStage()) {
            // iese din turneu: și din celelalte tabele ale lui (nu există altele în etapa grupelor)
            memberRepository.deleteAll(memberRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                    .filter(m -> m.getParticipant().getId().equals(participantId))
                    .toList());
            memberRepository.flush();
            participantRepository.delete(participant);
            participantRepository.flush();
        } else {
            memberRepository.deleteAll(memberRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                    .filter(m -> m.getGroup().getId().equals(group.getId()) && m.getParticipant().getId().equals(participantId))
                    .toList());
            memberRepository.flush();
        }
    }

    private boolean inAnyFinal(Long tournamentId, Long participantId) {
        return memberRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                .anyMatch(m -> m.getGroup().isFinal() && m.getParticipant().getId().equals(participantId));
    }

    /**
     * Jucătorii care se pot adăuga într-un tabel al unui turneu început: cei neînscriși și, la o finală, și jucătorii
     * turneului care nu mai sunt în nicio finală (scoși dintr-una), primii în listă.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional(readOnly = true)
    public List<Player> findPlayersForTable(Long tournamentId, Long groupId) {
        List<Player> result = new ArrayList<>();
        TournamentGroup group = groupId == null ? null : groupRepository.findById(groupId).orElse(null);
        if (group != null && group.isFinal()) {
            Set<Long> inFinals = memberRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                    .filter(m -> m.getGroup().isFinal())
                    .map(m -> m.getParticipant().getId())
                    .collect(Collectors.toSet());
            participantRepository.findByTournamentIdWithPlayer(tournamentId).stream()
                    .filter(p -> p.getStatus() == ParticipantStatus.CONFIRMED && !inFinals.contains(p.getId()))
                    .map(TournamentParticipant::getPlayer)
                    .forEach(result::add);
        }
        result.addAll(findPlayersNotRegistered(tournamentId));
        return result;
    }

    /** Tabelul care se poate edita acum: Round Robin în desfășurare, o grupă în etapa grupelor, o finală în etapa finalelor. */
    private TournamentGroup requireEditableTable(Tournament tournament, Long groupId) {
        if (tournament.getStatus() != TournamentStatus.IN_PROGRESS) {
            throw new BusinessException("Jucătorii se pot adăuga sau scoate doar cât timp turneul e în desfășurare");
        }
        if (groupId == null) {
            if (!tournament.isRoundRobin()) {
                throw new BusinessException("Alegeți grupa");
            }
            return null;
        }
        TournamentGroup group = groupRepository.findById(groupId)
                .filter(g -> g.getTournament().getId().equals(tournament.getId()))
                .orElseThrow(() -> new BusinessException("Grupa nu mai există"));
        boolean editable = (group.isGroupStage() && tournament.getStage() == TournamentStage.GROUPS)
                || (group.getStage() == TournamentStage.FINALS && tournament.getStage() == TournamentStage.FINALS);
        if (!editable) {
            throw new BusinessException("Această grupă nu se mai poate modifica");
        }
        return group;
    }

    /** Meciurile unui jucător nou cu adversarii din tabel, în tururile în care amândoi sunt liberi. */
    private void scheduleNewPlayer(Tournament tournament, TournamentGroup group, TournamentParticipant player,
                                   List<TournamentParticipant> opponents) {
        Long tableId = group != null ? group.getId() : null;
        Map<Integer, java.util.Set<Long>> busy = new java.util.TreeMap<>();
        for (TournamentMatch m : matchRepository.findByTournamentIdWithParticipants(tournament.getId())) {
            if (java.util.Objects.equals(m.getGroup() != null ? m.getGroup().getId() : null, tableId)) {
                java.util.Set<Long> ids = busy.computeIfAbsent(m.getRoundNo(), r -> new java.util.HashSet<>());
                ids.add(m.getParticipantA().getId());
                ids.add(m.getParticipantB().getId());
            }
        }
        List<TournamentMatch> created = new ArrayList<>();
        for (TournamentParticipant opponent : opponents) {
            int round = 1;
            while (busy.containsKey(round)
                    && (busy.get(round).contains(player.getId()) || busy.get(round).contains(opponent.getId()))) {
                round++;
            }
            java.util.Set<Long> ids = busy.computeIfAbsent(round, r -> new java.util.HashSet<>());
            ids.add(player.getId());
            ids.add(opponent.getId());
            created.add(group != null
                    ? new TournamentMatch(tournament, group, round, opponent, player)
                    : new TournamentMatch(tournament, round, opponent, player));
        }
        matchRepository.saveAll(created);
        matchRepository.flush();
    }

    private TournamentParticipant register(Tournament tournament, Player player, ParticipantStatus status) {
        if (!tournament.isRegistrationOpen()) {
            throw new BusinessException("Înscrierea la acest turneu este închisă");
        }
        if (participantRepository.existsByTournamentIdAndPlayerId(tournament.getId(), player.getId())) {
            throw new BusinessException("{0} este deja înscris la acest turneu", player.getDisplayName());
        }
        TournamentParticipant participant = new TournamentParticipant(tournament, player);
        participant.setStatus(status);
        return participantRepository.save(participant);
    }

    // ------------------------------------------------------------------
    // Începerea turneului
    // ------------------------------------------------------------------

    /**
     * Stabilește configurarea turneului (tip, seturi, turneu comercial), închide înscrierea,
     * formează grupa (jucătorii ordonați după rating, descrescător) și generează toate meciurile.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void start(Long tournamentId, TournamentSettings settings) {
        Tournament tournament = requireOpenTournament(tournamentId);
        List<TournamentParticipant> participants = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournamentId));
        if (participants.size() < 2) {
            throw new BusinessException("Pentru a începe turneul sunt necesari cel puțin 2 participanți");
        }
        applySettings(settings, tournament, participants.size());
        // cererile rămase neconfirmate nu intră în turneu; jucătorii sunt anunțați
        for (TournamentParticipant request : participantRepository.findPendingByTournamentIdWithPlayer(tournamentId)) {
            participantRepository.delete(request);
            notificationService.notifyPlayer(request.getPlayer(), NotificationType.REGISTRATION_EXPIRED, tournament);
        }
        participants.sort(BY_RATING);
        for (int i = 0; i < participants.size(); i++) {
            TournamentParticipant participant = participants.get(i);
            participant.setSeed(i + 1);
            participant.setSeedRating(participant.getPlayer().getRating());
        }
        participantRepository.saveAll(participants);

        if (tournament.isGroupsFormat()) {
            createGroupStage(tournament, participants);
        } else if (tournament.isSingleKnockout()) {
            // o etapă pe tablou: toți jucătorii, așezați după rating
            createBracket(tournament, 1, "Tablou eliminatoriu", participants);
            tournament.setStage(TournamentStage.KNOCKOUT);
        } else {
            List<TournamentMatch> matches = new ArrayList<>();
            for (RoundRobinScheduler.Pairing pairing : RoundRobinScheduler.schedule(participants.size())) {
                matches.add(new TournamentMatch(tournament, pairing.round(),
                        participants.get(pairing.first()), participants.get(pairing.second())));
            }
            matchRepository.saveAll(matches);
        }

        tournament.setStatus(TournamentStatus.IN_PROGRESS);
        tournament.setStartedAt(Instant.now());
        tournamentRepository.saveAndFlush(tournament);
        if (tournament.isSingleKnockout()) {
            syncBracket(tournament);
        }
    }

    /**
     * Etapa 1: grupele, cu jucătorii repartizați pe urne după rating și trași la sorți în fiecare urnă
     * ({@link GroupStagePlanner#draw}), și meciurile lor. În grupă jucătorii rămân ordonați după rating.
     */
    private void createGroupStage(Tournament tournament, List<TournamentParticipant> byRating) {
        List<List<Integer>> plan = GroupStagePlanner.draw(byRating.size(), tournament.getGroupCount(), RANDOM);
        List<TournamentMatch> matches = new ArrayList<>();
        for (int g = 0; g < plan.size(); g++) {
            TournamentGroup group = groupRepository.save(new TournamentGroup(tournament, TournamentStage.GROUPS,
                    g + 1, TournamentGroup.groupName(g + 1)));
            List<TournamentParticipant> members = plan.get(g).stream().map(byRating::get).toList();
            for (int i = 0; i < members.size(); i++) {
                memberRepository.save(new TournamentGroupMember(group, members.get(i), i + 1));
            }
            for (RoundRobinScheduler.Pairing pairing : RoundRobinScheduler.schedule(members.size())) {
                matches.add(new TournamentMatch(tournament, group, pairing.round(),
                        members.get(pairing.first()), members.get(pairing.second())));
            }
        }
        matchRepository.saveAll(matches);
        tournament.setStage(TournamentStage.GROUPS);
    }

    /**
     * Reîmparte grupele etapei 1 printr-o nouă tragere la sorți (doar administratorul), cât timp
     * nu s-a înregistrat niciun rezultat. Meciurile grupelor se generează din nou.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public void redrawGroups(Long tournamentId) {
        Tournament tournament = requireTournament(tournamentId);
        if (!canRedrawGroups(tournament)) {
            throw new BusinessException("Grupele se pot reîmpărți doar în etapa grupelor");
        }
        List<TournamentMatch> matches = matchRepository.findByTournamentIdWithParticipants(tournamentId);
        if (matches.stream().anyMatch(TournamentMatch::isPlayed)) {
            throw new BusinessException("Grupele nu se mai pot reîmpărți: există deja rezultate înregistrate");
        }
        matchRepository.deleteAll(matches);
        matchRepository.flush();
        List<TournamentGroup> groups = groupRepository.findByTournamentIdOrderByStageAscPositionAsc(tournamentId);
        memberRepository.deleteAll(memberRepository.findByTournamentIdWithParticipants(tournamentId));
        memberRepository.flush();
        groupRepository.deleteAll(groups);
        groupRepository.flush();

        // ordinea după rating, stabilită la începerea turneului
        List<TournamentParticipant> bySeed = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournamentId));
        bySeed.sort(Comparator.comparing(TournamentParticipant::getSeed));
        createGroupStage(tournament, bySeed);
        tournamentRepository.save(tournament);
    }

    /** Grupele se pot reîmpărți: turneu „Grupe + finale” în etapa 1 (verificarea rezultatelor se face separat). */
    static boolean canRedrawGroups(Tournament tournament) {
        return tournament.isGroupsFormat() && tournament.getStatus() == TournamentStatus.IN_PROGRESS
                && tournament.getStage() == TournamentStage.GROUPS;
    }

    /** Etapa 2 cu două finale: primii {@code qualifiers} din fiecare grupă în Finala 1, ceilalți în Finala 2. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void startFinals(Long tournamentId, int qualifiers) {
        startFinals(tournamentId, FinalsSettings.twoFinals(qualifiers));
    }

    /**
     * Etapa 2 la „Grupe + finale”: Finala k primește locurile (k-1)·q+1 … k·q din fiecare grupă, iar ultima finală
     * pe toți cei rămași. Toate finalele se joacă Round Robin; perechile care s-au întâlnit deja
     * în aceeași grupă nu mai joacă, iar rezultatul lor se preia în tabelul finalei.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void startFinals(Long tournamentId, FinalsSettings settings) {
        Tournament tournament = requireTournament(tournamentId);
        if (!tournament.isGroupsFormat() || tournament.getStatus() != TournamentStatus.IN_PROGRESS
                || tournament.getStage() != TournamentStage.GROUPS) {
            throw new BusinessException("Etapa 2 se poate începe doar după etapa grupelor");
        }
        List<TournamentParticipant> participants = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournamentId));
        List<TournamentMatch> matches = matchRepository.findByTournamentIdWithParticipants(tournamentId);
        List<GroupView> groups = groupViews(tournament, matches, tiebreakRepository.findByTournamentIdWithParticipants(tournamentId));
        long unplayed = groups.stream().mapToLong(g -> g.matches().size() - g.playedMatches()).sum();
        if (unplayed > 0) {
            throw new BusinessException("Etapa 1 nu s-a terminat: mai sunt {0} meciuri fără rezultat", unplayed);
        }
        long tiebreaks = groups.stream().mapToLong(g -> g.pendingTiebreaks().size()).sum();
        if (tiebreaks > 0) {
            throw new BusinessException("Etapa 1 nu s-a terminat: mai sunt {0} seturi de departajare de jucat", tiebreaks);
        }
        List<Integer> sizes = groups.stream().map(g -> g.members().size()).toList();
        int finalCount = settings.finalCount();
        int maxQualifiers = FinalsSettings.maxQualifiers(finalCount, sizes);
        if (maxQualifiers < 1) {
            throw new BusinessException("Cu aceste grupe nu se pot forma {0} finale", finalCount);
        }
        int minQualifiers = FinalsSettings.minQualifiers(sizes.size());
        if (settings.qualifiers() < minQualifiers || settings.qualifiers() > maxQualifiers) {
            throw new BusinessException("Din fiecare grupă pot trece în fiecare finală între {0} și {1} jucători",
                    minQualifiers, maxQualifiers);
        }
        if (settings.feeRefunds().stream().anyMatch(f -> f < 2 || f > finalCount)) {
            throw new BusinessException("Taxa de participare se poate returna doar în finalele 2 … {0}", finalCount);
        }

        // locul fiecărui jucător în grupa lui
        Map<Long, Integer> placeOf = new HashMap<>();
        Map<Long, Long> groupOf = new HashMap<>();
        for (GroupView g : groups) {
            g.standings().forEach(row -> placeOf.put(row.id(), row.place()));
            g.members().forEach(p -> groupOf.put(p.getId(), g.group().getId()));
        }
        // ordinea în fiecare finală: întâi locurile mai bune din grupe, la același loc după rating
        Comparator<TournamentParticipant> order = Comparator
                .comparingInt((TournamentParticipant p) -> placeOf.get(p.getId()))
                .thenComparingInt(p -> -p.getSeedRating())
                .thenComparingInt(TournamentParticipant::getSeed);
        List<List<TournamentParticipant>> finals = new ArrayList<>();
        for (int k = 0; k < finalCount; k++) {
            finals.add(new ArrayList<>());
        }
        participants.stream().sorted(order)
                .forEach(p -> finals.get(settings.finalFor(placeOf.get(p.getId())) - 1).add(p));

        List<TournamentMatch> newMatches = new ArrayList<>();
        for (int k = 1; k <= finalCount; k++) {
            boolean feeRefund = tournament.isCommercial() && settings.feeRefunds().contains(k);
            newMatches.addAll(createFinal(tournament, k, "Finala " + k, finals.get(k - 1), groupOf, feeRefund));
        }
        matchRepository.saveAll(newMatches);

        // tipul etapei 2 se stabilește acum: finale Round Robin
        tournament.setFormat(TournamentFormat.GROUPS_FINALS);
        tournament.setKnockoutType(null);
        tournament.setStage(TournamentStage.FINALS);
        tournament.setQualifiersPerGroup(settings.qualifiers());
        tournament.setFinalCount(finalCount);
        tournamentRepository.saveAndFlush(tournament);
    }

    /**
     * Etapa 2 la „Grupe + eliminare”: primii {@code qualifiers} din fiecare grupă intră în tabloul eliminatoriu,
     * așezați după locul din grupă (întâi câștigătorii de grupă), apoi după rating. Meciurile tabloului se creează
     * pe măsură ce se știu jucătorii lor.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void startKnockout(Long tournamentId, int qualifiers, KnockoutType type) {
        Tournament tournament = requireTournament(tournamentId);
        if (!tournament.isGroupsFormat() || tournament.getStatus() != TournamentStatus.IN_PROGRESS
                || tournament.getStage() != TournamentStage.GROUPS) {
            throw new BusinessException("Etapa 2 se poate începe doar după etapa grupelor");
        }
        if (type == null) {
            throw new BusinessException("Alegeți tipul tabloului eliminatoriu");
        }
        List<TournamentParticipant> participants = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournamentId));
        List<TournamentMatch> matches = matchRepository.findByTournamentIdWithParticipants(tournamentId);
        List<GroupView> groups = groupViews(tournament, matches, tiebreakRepository.findByTournamentIdWithParticipants(tournamentId));
        long unplayed = groups.stream().mapToLong(g -> g.matches().size() - g.playedMatches()).sum();
        if (unplayed > 0) {
            throw new BusinessException("Etapa 1 nu s-a terminat: mai sunt {0} meciuri fără rezultat", unplayed);
        }
        long tiebreaks = groups.stream().mapToLong(g -> g.pendingTiebreaks().size()).sum();
        if (tiebreaks > 0) {
            throw new BusinessException("Etapa 1 nu s-a terminat: mai sunt {0} seturi de departajare de jucat", tiebreaks);
        }
        int smallest = groups.stream().mapToInt(g -> g.members().size()).min().orElse(0);
        if (qualifiers < 1 || qualifiers > smallest) {
            throw new BusinessException("Din fiecare grupă se pot califica între 1 și {0} jucători", smallest);
        }
        Map<Long, Integer> placeOf = new HashMap<>();
        for (GroupView g : groups) {
            g.standings().forEach(row -> placeOf.put(row.id(), row.place()));
        }
        Comparator<TournamentParticipant> order = Comparator
                .comparingInt((TournamentParticipant p) -> placeOf.getOrDefault(p.getId(), Integer.MAX_VALUE))
                .thenComparingInt(p -> -p.getSeedRating())
                .thenComparingInt(TournamentParticipant::getSeed);
        List<TournamentParticipant> qualified = participants.stream()
                .filter(p -> placeOf.getOrDefault(p.getId(), Integer.MAX_VALUE) <= qualifiers)
                .sorted(order)
                .toList();
        if (qualified.size() < 2) {
            throw new BusinessException("În tabloul eliminatoriu sunt necesari cel puțin 2 jucători");
        }
        // ceilalți joacă Tabloul 2 (la fel organizat), pentru câștigătorul părții a doua
        List<TournamentParticipant> others = participants.stream()
                .filter(p -> !qualified.contains(p))
                .sorted(order)
                .toList();
        createBracket(tournament, 1, others.isEmpty() ? "Tablou eliminatoriu" : "Tabloul 1", qualified);
        if (!others.isEmpty()) {
            createBracket(tournament, 2, "Tabloul 2", others);
        }
        // tipul etapei 2 se stabilește acum: tablou eliminatoriu
        tournament.setFormat(TournamentFormat.GROUPS_KNOCKOUT);
        tournament.setFinalCount(null);
        tournament.setStage(TournamentStage.KNOCKOUT);
        tournament.setQualifiersPerGroup(qualifiers);
        tournament.setKnockoutType(type);
        tournamentRepository.saveAndFlush(tournament);
        syncBracket(tournament);
    }

    private void createBracket(Tournament tournament, int position, String name, List<TournamentParticipant> members) {
        TournamentGroup bracket = groupRepository.save(
                new TournamentGroup(tournament, TournamentStage.KNOCKOUT, position, name));
        for (int i = 0; i < members.size(); i++) {
            memberRepository.save(new TournamentGroupMember(bracket, members.get(i), i + 1));
        }
    }

    /**
     * Pune meciurile tabloului eliminatoriu în acord cu rezultatele: creează meciurile ai căror jucători s-au aflat
     * și le șterge pe cele care nu mai sunt valabile (după corectarea unui rezultat). Un meci următor care are deja
     * rezultat nu se șterge: corectura e refuzată.
     */
    private List<KnockoutView> syncBracket(Tournament tournament) {
        List<KnockoutView> views = knockoutViews(tournament);
        for (KnockoutView view : views) {
            syncBracket(tournament, view);
        }
        matchRepository.flush();
        return views;
    }

    private void syncBracket(Tournament tournament, KnockoutView view) {
        Map<String, long[]> playable = Bracket.playable(view.state());
        Map<String, TournamentMatch> kept = new HashMap<>();
        for (TournamentMatch row : view.matches().values()) {
            long[] pair = playable.get(row.getBracketSlot());
            boolean valid = pair != null && row.getParticipantA().getId() == pair[0] && row.getParticipantB().getId() == pair[1];
            if (valid) {
                kept.put(row.getBracketSlot(), row);
            } else if (row.isPlayed()) {
                throw new BusinessException("Rezultatul nu se mai poate schimba: meciurile următoare din tablou au deja rezultat. Ștergeți întâi rezultatele lor.");
            } else {
                matchRepository.delete(row);
            }
        }
        List<Bracket.Match> all = view.state().matches();
        for (int i = 0; i < all.size(); i++) {
            Bracket.Match m = all.get(i);
            if (m.playable() && !kept.containsKey(m.key())) {
                TournamentMatch match = new TournamentMatch(tournament, view.group(), i + 1,
                        view.participant(m.a()), view.participant(m.b()));
                match.setBracketSlot(m.key());
                matchRepository.save(match);
            }
        }
    }

    /**
     * Verifică, înainte de a modifica meciul, că noul câștigător (sau {@code null}, la ștergerea rezultatului) nu
     * schimbă jucătorii unui meci următor din tablou care are deja rezultat.
     */
    private void requireBracketChangeAllowed(TournamentMatch match, Long newWinner) {
        if (match.getGroup() == null || !match.getGroup().isKnockout() || match.getBracketSlot() == null) {
            return;
        }
        KnockoutView view = knockoutViews(match.getTournament()).stream()
                .filter(v -> v.group().getId().equals(match.getGroup().getId()))
                .findFirst().orElse(null);
        if (view == null) {
            return;
        }
        Map<String, Long> winners = new HashMap<>();
        view.matches().forEach((slot, row) -> {
            if (row.isPlayed()) {
                winners.put(slot, row.getWinner().getId());
            }
        });
        if (newWinner == null) {
            winners.remove(match.getBracketSlot());
        } else {
            winners.put(match.getBracketSlot(), newWinner);
        }
        Map<String, long[]> playable = Bracket.playable(Bracket.compute(match.getTournament().getKnockoutType(),
                view.members().stream().map(TournamentParticipant::getId).toList(), winners));
        for (TournamentMatch row : view.matches().values()) {
            if (!row.isPlayed() || row.getBracketSlot().equals(match.getBracketSlot())) {
                continue;
            }
            long[] pair = playable.get(row.getBracketSlot());
            if (pair == null || row.getParticipantA().getId() != pair[0] || row.getParticipantB().getId() != pair[1]) {
                throw new BusinessException("Rezultatul nu se mai poate schimba: meciurile următoare din tablou au deja rezultat. Ștergeți întâi rezultatele lor.");
            }
        }
    }

    /** Un rezultat corectat într-un turneu încheiat a redeschis tabloul (de exemplu, e nevoie de meciul decisiv). */
    private void reopenIfBracketIncomplete(Tournament tournament, List<KnockoutView> views) {
        boolean incomplete = views.stream().anyMatch(v -> !v.state().complete());
        if (incomplete && tournament.getStatus() == TournamentStatus.FINISHED) {
            tournament.setStatus(TournamentStatus.IN_PROGRESS);
            tournament.setFinishedAt(null);
            tournamentRepository.saveAndFlush(tournament);
            ratingService.recalculateAll();
        }
    }

    /** Tablourile eliminatorii (Tabloul 1 și, dacă există, Tabloul 2) calculate din baza de date; goală dacă nu există încă. */
    private List<KnockoutView> knockoutViews(Tournament tournament) {
        if (!tournament.isKnockoutFormat() || tournament.getKnockoutType() == null) {
            return List.of();
        }
        List<TournamentGroup> groups = groupRepository.findByTournamentIdOrderByStageAscPositionAsc(tournament.getId()).stream()
                .filter(TournamentGroup::isKnockout)
                .sorted(Comparator.comparingInt(TournamentGroup::getPosition))
                .toList();
        if (groups.isEmpty()) {
            return List.of();
        }
        List<TournamentGroupMember> allMembers = memberRepository.findByTournamentIdWithParticipants(tournament.getId());
        List<TournamentMatch> allMatches = matchRepository.findByTournamentIdWithParticipants(tournament.getId());
        List<KnockoutView> views = new ArrayList<>();
        for (TournamentGroup group : groups) {
            List<TournamentParticipant> members = allMembers.stream()
                    .filter(m -> m.getGroup().getId().equals(group.getId()))
                    .sorted(Comparator.comparingInt(TournamentGroupMember::getSeed))
                    .map(TournamentGroupMember::getParticipant)
                    .toList();
            Map<String, TournamentMatch> rows = new java.util.LinkedHashMap<>();
            Map<String, Long> winners = new HashMap<>();
            for (TournamentMatch m : allMatches) {
                if (m.getGroup() != null && m.getGroup().getId().equals(group.getId()) && m.getBracketSlot() != null) {
                    rows.put(m.getBracketSlot(), m);
                    if (m.isPlayed()) {
                        winners.put(m.getBracketSlot(), m.getWinner().getId());
                    }
                }
            }
            Bracket.State state = Bracket.compute(tournament.getKnockoutType(),
                    members.stream().map(TournamentParticipant::getId).toList(), winners);
            views.add(new KnockoutView(group, members, rows, state));
        }
        return views;
    }

    private List<TournamentMatch> createFinal(Tournament tournament, int position, String name,
                                              List<TournamentParticipant> members, Map<Long, Long> groupOf,
                                              boolean feeRefund) {
        if (members.isEmpty()) {
            return List.of();
        }
        TournamentGroup finalGroup = new TournamentGroup(tournament, TournamentStage.FINALS, position, name);
        finalGroup.setFeeRefund(feeRefund);
        TournamentGroup group = groupRepository.save(finalGroup);
        for (int i = 0; i < members.size(); i++) {
            memberRepository.save(new TournamentGroupMember(group, members.get(i), i + 1));
        }
        List<TournamentMatch> matches = new ArrayList<>();
        for (RoundRobinScheduler.Pairing pairing : GroupStagePlanner.scheduleWithout(members.size(),
                (a, b) -> groupOf.get(members.get(a).getId()).equals(groupOf.get(members.get(b).getId())))) {
            matches.add(new TournamentMatch(tournament, group, pairing.round(),
                    members.get(pairing.first()), members.get(pairing.second())));
        }
        return matches;
    }

    /**
     * Încheie manual un turneu în desfășurare (administrator sau manager de turnee). Meciurile fără rezultat
     * rămân nejucate și nu contează la rating; clasamentul și premiile se stabilesc din meciurile jucate.
     *
     * @return numărul meciurilor rămase fără rezultat
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public long finishManually(Long tournamentId) {
        Tournament tournament = tournamentRepository.findById(tournamentId)
                .orElseThrow(() -> new BusinessException("Turneul nu mai există"));
        if (tournament.getStatus() != TournamentStatus.IN_PROGRESS) {
            throw new BusinessException("Doar un turneu în desfășurare poate fi încheiat");
        }
        if (requiresFinalsBeforeFinish(tournament)) {
            throw new BusinessException("La un turneu comercial cu două etape premiile se acordă în finale: începeți etapa 2 înainte de încheiere");
        }
        long unplayed = matchRepository.countByTournamentIdAndOutcomeIsNull(tournamentId);
        finish(tournament);
        ratingService.recalculateAll();
        return unplayed;
    }

    /**
     * La un turneu comercial „Grupe + finale”, premiile se acordă în finale (Finala 1 și finalele care returnează taxa),
     * deci turneul se poate încheia doar după formarea finalelor.
     */
    static boolean requiresFinalsBeforeFinish(Tournament tournament) {
        return tournament.isGroupsFormat() && tournament.isCommercial()
                && tournament.getStage() == TournamentStage.GROUPS;
    }

    private void finish(Tournament tournament) {
        tournament.setStatus(TournamentStatus.FINISHED);
        tournament.setFinishedAt(Instant.now());
        tournamentRepository.saveAndFlush(tournament);
    }

    /**
     * După începerea etapei 2, rezultatele din grupe (care au decis calificarea) le mai poate corecta doar
     * organizatorul; etapa 2 se construiește atunci din nou ({@link #rebuildStage2}).
     */
    private static void requireEditableStage(TournamentMatch match) {
        requireEditableStage(match.getTournament(), match.getGroup());
    }

    private static void requireEditableStage(Tournament tournament, TournamentGroup group) {
        if (afterGroupStage(tournament, group) && !SecurityUtils.canManageTournaments()) {
            throw new BusinessException("Rezultatele etapei 1 nu mai pot fi modificate după începerea etapei 2");
        }
    }

    /** Un rezultat din grupe, într-un turneu care a trecut deja la etapa 2. */
    private static boolean afterGroupStage(Tournament tournament, TournamentGroup group) {
        return group != null && group.isGroupStage() && tournament.getStage() != TournamentStage.GROUPS;
    }

    /**
     * Etapa 2 se construiește din nou după corectarea unui rezultat din grupe: meciurile ei, seturile de departajare
     * și grupele ei se șterg. Dacă etapa 1 e completă, etapa 2 pornește din nou cu aceleași setări (câți se califică,
     * tipul tabloului) și rezultatele meciurilor care rămân aceleași se păstrează: la finale, aceeași pereche în
     * aceeași finală; în tablou, aceeași pereche pe aceeași poziție. Altfel turneul revine la etapa grupelor.
     */
    private void rebuildStage2(Tournament tournament) {
        TournamentStage previous = tournament.getStage();
        Integer qualifiers = tournament.getQualifiersPerGroup();
        KnockoutType type = tournament.getKnockoutType();
        Long id = tournament.getId();
        List<TournamentGroup> stage2 = groupRepository.findByTournamentIdOrderByStageAscPositionAsc(id).stream()
                .filter(g -> !g.isGroupStage())
                .toList();
        FinalsSettings finalsSettings = qualifiers == null ? null : new FinalsSettings(
                tournament.getFinalCount() != null ? tournament.getFinalCount() : 2, qualifiers,
                stage2.stream().filter(TournamentGroup::isFeeRefund).map(TournamentGroup::getPosition)
                        .collect(java.util.stream.Collectors.toSet()));
        java.util.Set<Long> stage2Ids = stage2.stream().map(TournamentGroup::getId).collect(java.util.stream.Collectors.toSet());
        Map<String, SavedResult> saved = new HashMap<>();
        matchRepository.findByTournamentIdWithParticipants(id).stream()
                .filter(m -> m.getGroup() != null && stage2Ids.contains(m.getGroup().getId()) && m.isPlayed())
                .forEach(m -> saved.put(stage2Key(m), SavedResult.of(m)));
        matchRepository.deleteAll(matchRepository.findByTournamentIdWithParticipants(id).stream()
                .filter(m -> m.getGroup() != null && stage2Ids.contains(m.getGroup().getId()))
                .toList());
        matchRepository.flush();
        tiebreakRepository.deleteAll(tiebreakRepository.findByTournamentIdWithParticipants(id).stream()
                .filter(t -> t.groupId() != null && stage2Ids.contains(t.groupId()))
                .toList());
        tiebreakRepository.flush();
        memberRepository.deleteAll(memberRepository.findByTournamentIdWithParticipants(id).stream()
                .filter(m -> stage2Ids.contains(m.getGroup().getId()))
                .toList());
        memberRepository.flush();
        groupRepository.deleteAll(stage2);
        groupRepository.flush();

        boolean wasFinished = tournament.getStatus() == TournamentStatus.FINISHED;
        Instant finishedAt = tournament.getFinishedAt();
        tournament.setStage(TournamentStage.GROUPS);
        tournament.setStatus(TournamentStatus.IN_PROGRESS);
        tournament.setFinishedAt(null);
        tournamentRepository.saveAndFlush(tournament);

        List<GroupView> groups = groupViews(tournament, matchRepository.findByTournamentIdWithParticipants(id),
                tiebreakRepository.findByTournamentIdWithParticipants(id));
        boolean complete = groups.stream().allMatch(g -> g.playedMatches() == g.matches().size() && g.pendingTiebreaks().isEmpty());
        if (complete && qualifiers != null) {
            if (previous == TournamentStage.KNOCKOUT && type != null) {
                startKnockout(id, qualifiers, type);
                // meciurile tabloului apar tur cu tur: după fiecare rezultat păstrat se pot crea cele următoare
                boolean restored = true;
                while (restored) {
                    restored = false;
                    for (KnockoutView view : syncBracket(tournament)) {
                        for (TournamentMatch row : view.matches().values()) {
                            restored |= restore(row, saved);
                        }
                    }
                }
            } else if (previous == TournamentStage.FINALS) {
                startFinals(id, finalsSettings);
                matchRepository.findByTournamentIdWithParticipants(id).stream()
                        .filter(m -> m.getGroup() != null && !m.getGroup().isGroupStage())
                        .forEach(m -> restore(m, saved));
            }
        }
        // un turneu încheiat rămâne încheiat dacă, după corectură, etapa 2 e tot completă (rezultatele s-au păstrat)
        if (wasFinished) {
            matchRepository.flush();
            if (details(tournament).readyToFinish()) {
                tournament.setStatus(TournamentStatus.FINISHED);
                tournament.setFinishedAt(finishedAt);
                tournamentRepository.saveAndFlush(tournament);
            }
        }
    }

    /** Rezultatul unui meci din etapa 2, păstrat cât timp etapa se construiește din nou. */
    private record SavedResult(MatchOutcome outcome, Long participantA, Integer setsA, Integer setsB, Long winnerId,
                               String recordedBy, Instant recordedAt) {
        static SavedResult of(TournamentMatch m) {
            return new SavedResult(m.getOutcome(), m.getParticipantA().getId(), m.getSetsA(), m.getSetsB(),
                    m.getWinner().getId(), m.getRecordedBy(), m.getRecordedAt());
        }
    }

    /** Același meci după reconstruire: la finale aceeași pereche în aceeași finală, în tablou aceeași pereche pe aceeași poziție. */
    private static String stage2Key(TournamentMatch m) {
        long a = m.getParticipantA().getId();
        long b = m.getParticipantB().getId();
        TournamentGroup g = m.getGroup();
        if (g.isKnockout()) {
            return "K" + g.getPosition() + ":" + m.getBracketSlot() + ":" + a + "-" + b;
        }
        return "F" + g.getPosition() + ":" + Math.min(a, b) + "-" + Math.max(a, b);
    }

    private boolean restore(TournamentMatch m, Map<String, SavedResult> saved) {
        if (m.isPlayed()) {
            return false;
        }
        SavedResult r = saved.get(stage2Key(m));
        if (r == null) {
            return false;
        }
        boolean sameOrder = m.getParticipantA().getId().equals(r.participantA());
        m.setOutcome(r.outcome());
        m.setSetsA(sameOrder ? r.setsA() : r.setsB());
        m.setSetsB(sameOrder ? r.setsB() : r.setsA());
        m.setWinner(m.getParticipantA().getId().equals(r.winnerId()) ? m.getParticipantA() : m.getParticipantB());
        m.setRecordedBy(r.recordedBy());
        m.setRecordedAt(r.recordedAt());
        matchRepository.saveAndFlush(m);
        return true;
    }

    // ------------------------------------------------------------------
    // Rezultate
    // ------------------------------------------------------------------

    /**
     * Înregistrează (sau corectează) rezultatul unui meci. Permis administratorului, managerului de turnee și,
     * cât timp turneul e în desfășurare, oricărui participant al turneului.
     * Când toate meciurile au rezultat, turneul trece automat în starea „Încheiat”.
     */
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public TournamentMatch recordResult(Long matchId, MatchResultForm result) {
        TournamentMatch match = matchRepository.findByIdWithParticipants(matchId)
                .orElseThrow(() -> new BusinessException("Meciul nu mai există"));
        Tournament tournament = match.getTournament();
        requireCanRecord(tournament);
        requireEditableStage(match);
        boolean wasFinished = tournament.getStatus() == TournamentStatus.FINISHED;

        if (result == null || result.outcome() == null) {
            throw new BusinessException("Alegeți tipul rezultatului");
        }
        if (result.outcome() == MatchOutcome.NORMAL) {
            int setsToWin = tournament.getSetsToWin();
            Integer a = result.setsA();
            Integer b = result.setsB();
            boolean valid = a != null && b != null && a >= 0 && b >= 0
                    && ((a == setsToWin && b < setsToWin) || (b == setsToWin && a < setsToWin));
            if (!valid) {
                throw new BusinessException("Scor invalid: câștigătorul trebuie să aibă {0} seturi, iar adversarul mai puține", setsToWin);
            }
            TournamentParticipant winner = a > b ? match.getParticipantA() : match.getParticipantB();
            requireBracketChangeAllowed(match, winner.getId());
            match.setSetsA(a);
            match.setSetsB(b);
            match.setWinner(winner);
        } else {
            Long winnerId = result.walkoverWinner();
            TournamentParticipant winner;
            if (match.getParticipantA().getId().equals(winnerId)) {
                winner = match.getParticipantA();
            } else if (match.getParticipantB().getId().equals(winnerId)) {
                winner = match.getParticipantB();
            } else {
                throw new BusinessException("Alegeți jucătorul care câștigă tehnic");
            }
            requireBracketChangeAllowed(match, winner.getId());
            match.setSetsA(null);
            match.setSetsB(null);
            match.setWinner(winner);
        }
        match.setOutcome(result.outcome());
        match.setRecordedBy(SecurityUtils.currentUsername().orElse(null));
        match.setRecordedAt(Instant.now());
        matchRepository.saveAndFlush(match);
        // un rezultat nou schimbă egalitățile: seturile de departajare ale tabelului nu mai sunt valabile
        deleteTiebreaks(tournament.getId(), match.getGroup());
        if (afterGroupStage(tournament, match.getGroup())) {
            rebuildStage2(tournament);
        } else if (match.getGroup() != null && match.getGroup().isKnockout()) {
            reopenIfBracketIncomplete(tournament, syncBracket(tournament));
        }

        // turneu redeschis sau rezultat corectat într-un turneu încheiat: ratingul se recalculează
        if (wasFinished || tournament.getStatus() == TournamentStatus.FINISHED) {
            ratingService.recalculateAll();
        }
        return match;
    }

    /**
     * Înregistrează (sau corectează) scorul unui set de departajare. Setul trebuie să fie unul cerut de tabel
     * (o pereche de jucători rămași la egalitate) sau unul deja jucat. La corectare, rundele de după el se șterg.
     */
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public TournamentTiebreak recordTiebreak(Long tournamentId, Long groupId, int round, long participantA,
                                             long participantB, int pointsA, int pointsB) {
        Tournament tournament = requireTournament(tournamentId);
        requireCanRecord(tournament);
        validateSetScore(pointsA, pointsB);
        TournamentGroup group = null;
        if (groupId != null) {
            group = groupRepository.findById(groupId)
                    .filter(g -> g.getTournament().getId().equals(tournamentId))
                    .orElseThrow(() -> new BusinessException("Grupa nu mai există"));
            requireEditableStage(tournament, group);
        }
        List<TournamentTiebreak> all = tiebreakRepository.findByTournamentIdWithParticipants(tournamentId);
        TournamentTiebreak tiebreak = all.stream()
                .filter(t -> java.util.Objects.equals(t.groupId(), groupId) && t.getRoundNo() == round
                        && t.between(participantA, participantB))
                .findFirst()
                .orElse(null);
        if (tiebreak == null) {
            boolean required = pendingTiebreaks(tournament, all).stream().anyMatch(p ->
                    java.util.Objects.equals(p.groupId(), groupId) && p.pairing().round() == round
                            && ((p.pairing().a() == participantA && p.pairing().b() == participantB)
                            || (p.pairing().a() == participantB && p.pairing().b() == participantA)));
            if (!required) {
                throw new BusinessException("Acest set de departajare nu mai este necesar");
            }
            tiebreak = new TournamentTiebreak(tournament, group, round,
                    participantRepository.getReferenceById(participantA), participantRepository.getReferenceById(participantB));
            tiebreak.setPoints(pointsA, pointsB);
        } else {
            boolean sameOrder = tiebreak.getParticipantA().getId() == participantA;
            tiebreak.setPoints(sameOrder ? pointsA : pointsB, sameOrder ? pointsB : pointsA);
            // rundele următoare au fost jucate după vechiul scor
            Long table = groupId;
            tiebreakRepository.deleteAll(all.stream()
                    .filter(t -> java.util.Objects.equals(t.groupId(), table) && t.getRoundNo() > round)
                    .toList());
        }
        tiebreak.setRecordedBy(SecurityUtils.currentUsername().orElse(null));
        tiebreak.setRecordedAt(Instant.now());
        tiebreakRepository.saveAndFlush(tiebreak);
        boolean wasFinished = tournament.getStatus() == TournamentStatus.FINISHED;
        if (afterGroupStage(tournament, group)) {
            rebuildStage2(tournament);
            if (wasFinished) {
                ratingService.recalculateAll();
            }
        }
        return tiebreak;
    }

    /** Un set: câștigă primul la 11 puncte, cu cel puțin 2 puncte diferență (după 10:10, la diferență de 2). */
    static void validateSetScore(int a, int b) {
        int high = Math.max(a, b);
        int low = Math.min(a, b);
        boolean valid = low >= 0 && (high == 11 && low <= 9 || high > 11 && high - low == 2);
        if (!valid) {
            throw new BusinessException("Scor invalid pentru un set: câștigă primul la 11 puncte, cu 2 puncte diferență (ex. 11:7 sau 12:10)");
        }
    }

    /** Un set de departajare de jucat, cu grupa lui ({@code null} la Round Robin). */
    record PendingTiebreak(Long groupId, StandingsCalculator.Pairing pairing) {
    }

    private List<PendingTiebreak> pendingTiebreaks(Tournament tournament, List<TournamentTiebreak> tiebreaks) {
        List<TournamentMatch> matches = matchRepository.findByTournamentIdWithParticipants(tournament.getId());
        List<PendingTiebreak> pending = new ArrayList<>();
        if (tournament.isGroupsFormat()) {
            for (GroupView g : groupViews(tournament, matches, tiebreaks)) {
                g.pendingTiebreaks().forEach(p -> pending.add(new PendingTiebreak(g.group().getId(), p)));
            }
        } else if (tournament.isRoundRobin()) {
            List<TournamentParticipant> participants = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournament.getId()));
            standings(tournament, participants, matches, tiebreaks).tiebreaks()
                    .forEach(p -> pending.add(new PendingTiebreak(null, p)));
        }
        return pending;
    }

    private void deleteTiebreaks(Long tournamentId, TournamentGroup group) {
        Long groupId = group != null ? group.getId() : null;
        tiebreakRepository.deleteAll(tiebreakRepository.findByTournamentIdWithParticipants(tournamentId).stream()
                .filter(t -> java.util.Objects.equals(t.groupId(), groupId))
                .toList());
        tiebreakRepository.flush();
    }

    /** Șterge rezultatul unui meci (administrator sau manager de turnee). Un turneu încheiat redevine „în desfășurare”. */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void clearResult(Long matchId) {
        TournamentMatch match = matchRepository.findByIdWithParticipants(matchId)
                .orElseThrow(() -> new BusinessException("Meciul nu mai există"));
        requireEditableStage(match);
        requireBracketChangeAllowed(match, null);
        match.clearResult();
        matchRepository.saveAndFlush(match);
        deleteTiebreaks(match.getTournament().getId(), match.getGroup());
        Tournament tournament = match.getTournament();
        if (afterGroupStage(tournament, match.getGroup())) {
            boolean wasFinished = tournament.getStatus() == TournamentStatus.FINISHED;
            rebuildStage2(tournament);
            if (wasFinished) {
                ratingService.recalculateAll();
            }
            return;
        }
        if (match.getGroup() != null && match.getGroup().isKnockout()) {
            syncBracket(tournament);
        }
        if (tournament.getStatus() == TournamentStatus.FINISHED) {
            tournament.setStatus(TournamentStatus.IN_PROGRESS);
            tournament.setFinishedAt(null);
            tournamentRepository.saveAndFlush(tournament);
            // turneul redeschis nu mai contează la rating până la încheiere
            ratingService.recalculateAll();
        }
    }

    // ------------------------------------------------------------------
    // Ștergerea jucătorilor
    // ------------------------------------------------------------------

    /**
     * Pregătește ștergerea unui jucător: îl scoate din turneele încă neîncepute. Dacă a jucat
     * într-un turneu început, ștergerea e refuzată, ca rezultatele să rămână complete.
     */
    @Transactional
    public void releasePlayer(Long playerId) {
        if (participantRepository.existsByPlayerIdAndTournamentStatusNot(playerId, TournamentStatus.REGISTRATION)) {
            throw new BusinessException("Jucătorul a participat la turnee începute și nu poate fi șters");
        }
        participantRepository.deleteAll(participantRepository.findByPlayerId(playerId));
        participantRepository.flush();
    }

    // ------------------------------------------------------------------

    private TournamentDetails details(Tournament tournament) {
        List<TournamentParticipant> participants = new ArrayList<>(participantRepository.findByTournamentIdWithPlayer(tournament.getId()));
        List<TournamentMatch> matches = tournament.isStarted()
                ? matchRepository.findByTournamentIdWithParticipants(tournament.getId())
                : List.of();
        if (tournament.isStarted()) {
            participants.sort(Comparator.comparing(TournamentParticipant::getSeed));
        } else {
            participants.sort(BY_RATING);
        }

        List<TournamentTiebreak> tiebreaks = tournament.isStarted()
                ? tiebreakRepository.findByTournamentIdWithParticipants(tournament.getId())
                : List.of();
        List<GroupView> groups = tournament.isStarted() && tournament.isGroupsFormat()
                ? groupViews(tournament, matches, tiebreaks)
                : List.of();
        StandingsCalculator.Table table = tournament.isStarted() && tournament.isRoundRobin()
                ? standings(tournament, participants, matches, tiebreaks)
                : new StandingsCalculator.Table(List.of(), List.of());
        List<StandingsCalculator.Row> standings = table.rows();
        List<KnockoutView> knockouts = tournament.getStage() == TournamentStage.KNOCKOUT ? knockoutViews(tournament) : List.of();

        BigDecimal pool = null;
        List<PrizePlace> prizes = List.of();
        PrizeDistribution distribution = tournament.getPrizeDistribution();
        if (distribution != null && tournament.getEntryFee() != null) {
            pool = tournament.getEntryFee().multiply(BigDecimal.valueOf(participants.size()));
            if (tournament.isKnockoutFormat()) {
                prizes = knockoutPrizes(tournament, distribution, pool, knockouts);
            } else if (tournament.isGroupsFormat()) {
                prizes = groupPrizes(tournament, distribution, pool, groups);
            } else {
                prizes = prizes(tournament, distribution, pool, participants, standings);
            }
        }

        Optional<Player> currentPlayer = currentPlayer();
        List<TournamentParticipant> pending = tournament.isRegistrationOpen()
                ? participantRepository.findPendingByTournamentIdWithPlayer(tournament.getId())
                : List.of();
        TournamentParticipant own = currentPlayer
                .flatMap(player -> java.util.stream.Stream.concat(participants.stream(), pending.stream())
                        .filter(p -> p.getPlayer().getId().equals(player.getId()))
                        .findFirst())
                .orElse(null);
        boolean manager = SecurityUtils.canManageTournaments();
        boolean canSelfRegister = tournament.isRegistrationOpen() && currentPlayer.isPresent() && own == null;
        boolean canRecord = (tournament.getStatus() == TournamentStatus.IN_PROGRESS && (manager || (own != null && own.isConfirmed())))
                || (tournament.getStatus() == TournamentStatus.FINISHED && manager);

        Map<Long, RatingHistory> ratingChanges = new HashMap<>();
        if (tournament.getStatus() == TournamentStatus.FINISHED) {
            historyRepository.findByTournamentId(tournament.getId())
                    .forEach(h -> ratingChanges.put(h.getPlayer().getId(), h));
        }

        return new TournamentDetails(tournament, participants, matches, standings, pool, prizes, own,
                manager, canSelfRegister, canRecord, ratingChanges, groups,
                tournament.isRoundRobin() ? tiebreaks : List.of(), table.tiebreaks(),
                manager ? pending : List.of(), knockouts);
    }

    /**
     * Premiile la „Grupe + eliminare”, ca la „Grupe + finale”: câștigătorul Tabloului 2 primește cât taxa de
     * participare, iar restul sumei se împarte (100% / 60-40% / 50-30-20%) după locurile din Tabloul 1. Dacă toți
     * jucătorii au intrat într-un singur tablou, se împarte toată suma. La locurile împărțite premiile se adună
     * și se împart egal.
     */
    private static List<PrizePlace> knockoutPrizes(Tournament tournament, PrizeDistribution distribution,
                                                   BigDecimal pool, List<KnockoutView> brackets) {
        boolean finished = tournament.getStatus() == TournamentStatus.FINISHED;
        boolean secondBracket = brackets.isEmpty() || brackets.size() > 1; // înainte de etapa 2 se presupune Tabloul 2
        BigDecimal fee = tournament.getEntryFee();
        BigDecimal toSplit = secondBracket ? pool.subtract(fee).max(BigDecimal.ZERO) : pool;
        Map<Integer, List<String>> byPlace = finished && !brackets.isEmpty() ? namesByPlace(brackets.get(0)) : Map.of();
        List<BigDecimal> amounts = distribution.split(toSplit);
        List<Integer> percentages = distribution.percentages();
        List<PrizePlace> prizes = new ArrayList<>();
        for (int i = 0; i < amounts.size(); i++) {
            int place = i + 1;
            List<String> winners = byPlace.entrySet().stream()
                    .filter(e -> place >= e.getKey() && place < e.getKey() + e.getValue().size())
                    .findFirst().map(Map.Entry::getValue).orElse(List.of());
            prizes.add(new PrizePlace(place, secondBracket ? "Tabloul 1 · locul " + place : "Locul " + place,
                    percentages.get(i), amounts.get(i),
                    winners.isEmpty() ? null : String.join(", ", winners), winners.size() > 1));
        }
        if (secondBracket) {
            List<String> winners = finished && brackets.size() > 1
                    ? namesByPlace(brackets.get(1)).getOrDefault(1, List.of())
                    : List.of();
            prizes.add(new PrizePlace(1, "Tabloul 2 · locul 1", null, fee.setScale(2, RoundingMode.HALF_UP),
                    winners.isEmpty() ? null : String.join(", ", winners), winners.size() > 1));
        }
        return prizes;
    }

    private static Map<Integer, List<String>> namesByPlace(KnockoutView bracket) {
        Map<Integer, List<String>> byPlace = new java.util.TreeMap<>();
        for (Bracket.Placing placing : bracket.state().placings()) {
            TournamentParticipant p = bracket.participant(placing.participantId());
            byPlace.computeIfAbsent(placing.place(), k -> new ArrayList<>()).add(p.getPlayer().getDisplayName());
        }
        return byPlace;
    }

    private static StandingsCalculator.Table standings(Tournament tournament,
                                                       List<TournamentParticipant> participants,
                                                       List<TournamentMatch> matches,
                                                       List<TournamentTiebreak> tiebreaks) {
        List<StandingsCalculator.Competitor> competitors = participants.stream()
                .map(p -> new StandingsCalculator.Competitor(p.getId(), p.getSeed()))
                .toList();
        List<StandingsCalculator.Result> results = matches.stream()
                .filter(TournamentMatch::isPlayed)
                .map(m -> new StandingsCalculator.Result(
                        m.getParticipantA().getId(), m.getParticipantB().getId(),
                        m.getSetsA() != null ? m.getSetsA() : 0, m.getSetsB() != null ? m.getSetsB() : 0,
                        m.getWinner().getId(), m.isWalkover()))
                .toList();
        boolean allPlayed = matches.stream().allMatch(TournamentMatch::isPlayed);
        List<StandingsCalculator.Tiebreak> recorded = tiebreakResults(tiebreaks, null);
        return StandingsCalculator.table(competitors, results, tournament.getSetsToWin(),
                allPlayed && tiebreaksDecide(tournament, null, recorded), recorded);
    }

    private static List<StandingsCalculator.Tiebreak> tiebreakResults(List<TournamentTiebreak> tiebreaks, Long groupId) {
        return tiebreaks.stream()
                .filter(t -> java.util.Objects.equals(t.groupId(), groupId))
                .map(t -> new StandingsCalculator.Tiebreak(t.getRoundNo(), t.getParticipantA().getId(),
                        t.getParticipantB().getId(), t.getPointsA(), t.getPointsB()))
                .toList();
    }

    private static List<PrizePlace> prizes(Tournament tournament, PrizeDistribution distribution, BigDecimal pool,
                                           List<TournamentParticipant> participants,
                                           List<StandingsCalculator.Row> standings) {
        boolean finished = tournament.getStatus() == TournamentStatus.FINISHED;
        Map<Long, String> names = new HashMap<>();
        participants.forEach(p -> names.put(p.getId(), p.getPlayer().getDisplayName()));
        List<BigDecimal> amounts = distribution.split(pool);
        List<Integer> percentages = distribution.percentages();
        List<PrizePlace> prizes = new ArrayList<>();
        for (int i = 0; i < amounts.size(); i++) {
            List<String> winners = finished ? namesCovering(standings, names, i + 1) : List.of();
            prizes.add(new PrizePlace(i + 1, "Locul " + (i + 1), percentages.get(i), amounts.get(i),
                    winners.isEmpty() ? null : String.join(", ", winners), winners.size() > 1));
        }
        return prizes;
    }

    /**
     * Jucătorii care ocupă locul dat. La o egalitate nedepartajată, jucătorii împart locurile ocupate
     * împreună: trei jucători pe locul 1 ocupă locurile 1, 2 și 3.
     */
    static List<String> namesCovering(List<StandingsCalculator.Row> rows, Map<Long, String> names, int place) {
        Map<Integer, List<StandingsCalculator.Row>> byPlace = new HashMap<>();
        rows.stream().filter(r -> r.place() > 0)
                .forEach(r -> byPlace.computeIfAbsent(r.place(), k -> new ArrayList<>()).add(r));
        for (Map.Entry<Integer, List<StandingsCalculator.Row>> e : byPlace.entrySet()) {
            int first = e.getKey();
            int last = first + e.getValue().size() - 1;
            if (place >= first && place <= last) {
                return e.getValue().stream().map(r -> names.get(r.id())).toList();
            }
        }
        return List.of();
    }

    /** Grupele (etapa 1) și finalele (etapa 2), cu tabelele lor. */
    private List<GroupView> groupViews(Tournament tournament, List<TournamentMatch> matches,
                                       List<TournamentTiebreak> tiebreaks) {
        List<TournamentGroup> groups = new ArrayList<>(groupRepository.findByTournamentIdOrderByStageAscPositionAsc(tournament.getId()));
        groups.removeIf(TournamentGroup::isKnockout);
        groups.sort(Comparator.comparing((TournamentGroup g) -> g.getStage().ordinal())
                .thenComparingInt(TournamentGroup::getPosition));
        Map<Long, List<TournamentGroupMember>> membersByGroup = new HashMap<>();
        for (TournamentGroupMember m : memberRepository.findByTournamentIdWithParticipants(tournament.getId())) {
            membersByGroup.computeIfAbsent(m.getGroup().getId(), k -> new ArrayList<>()).add(m);
        }

        List<GroupView> views = new ArrayList<>();
        for (TournamentGroup group : groups) {
            List<TournamentParticipant> members = membersByGroup.getOrDefault(group.getId(), List.of()).stream()
                    .sorted(Comparator.comparingInt(TournamentGroupMember::getSeed))
                    .map(TournamentGroupMember::getParticipant)
                    .toList();
            Set<Long> ids = new HashSet<>();
            members.forEach(p -> ids.add(p.getId()));

            List<TournamentMatch> own = matches.stream()
                    .filter(m -> m.getGroup() != null && m.getGroup().getId().equals(group.getId()))
                    .toList();
            List<TournamentMatch> carried = group.isFinal()
                    ? matches.stream()
                        .filter(m -> m.getGroup() != null && !m.getGroup().isFinal())
                        .filter(m -> ids.contains(m.getParticipantA().getId()) && ids.contains(m.getParticipantB().getId()))
                        .toList()
                    : List.of();

            List<StandingsCalculator.Competitor> competitors = new ArrayList<>();
            for (int i = 0; i < members.size(); i++) {
                competitors.add(new StandingsCalculator.Competitor(members.get(i).getId(), i + 1));
            }
            List<TournamentMatch> counted = new ArrayList<>(own);
            counted.addAll(carried);
            boolean allPlayed = own.stream().allMatch(TournamentMatch::isPlayed);
            List<StandingsCalculator.Tiebreak> groupTiebreaks = tiebreakResults(tiebreaks, group.getId());
            StandingsCalculator.Table table = StandingsCalculator.table(competitors, results(counted),
                    tournament.getSetsToWin(), allPlayed && tiebreaksDecide(tournament, group, groupTiebreaks),
                    groupTiebreaks);
            views.add(new GroupView(group, members, own, carried, table.rows(),
                    tiebreaks.stream().filter(t -> group.getId().equals(t.groupId())).toList(),
                    table.tiebreaks()));
        }
        return views;
    }

    /**
     * Egalitățile nedepartajate se decid prin seturi de departajare în orice tabel, la orice turneu, ca fiecare
     * jucător să aibă un loc al lui. Excepții, pentru datele de dinainte de această regulă, la turneele necomerciale:
     * grupele etapei 1 trecute la etapa 2 fără seturi de departajare și tabelele turneelor deja încheiate fără ele
     * își păstrează locurile împărțite.
     */
    private static boolean tiebreaksDecide(Tournament tournament, TournamentGroup group,
                                           List<StandingsCalculator.Tiebreak> groupTiebreaks) {
        if (tournament.isCommercial() || !groupTiebreaks.isEmpty()) {
            return true;
        }
        if (group != null && group.isGroupStage()) {
            return tournament.getStage() == TournamentStage.GROUPS;
        }
        return tournament.getStatus() != TournamentStatus.FINISHED;
    }

    private static List<StandingsCalculator.Result> results(List<TournamentMatch> matches) {
        return matches.stream()
                .filter(TournamentMatch::isPlayed)
                .map(m -> new StandingsCalculator.Result(
                        m.getParticipantA().getId(), m.getParticipantB().getId(),
                        m.getSetsA() != null ? m.getSetsA() : 0, m.getSetsB() != null ? m.getSetsB() : 0,
                        m.getWinner().getId(), m.isWalkover()))
                .toList();
    }

    /**
     * Premiile la „Grupe + finale”: câștigătorul fiecărei finale marcate de organizator primește cât taxa
     * de participare, restul sumei se împarte între premiații Finalei 1 (100% / 60-40% / 50-30-20%).
     * Înainte de etapa 2 (finalele nu există încă) se arată varianta implicită: Finala 2 returnează taxa.
     */
    private static List<PrizePlace> groupPrizes(Tournament tournament, PrizeDistribution distribution,
                                                BigDecimal pool, List<GroupView> groups) {
        boolean finished = tournament.getStatus() == TournamentStatus.FINISHED;
        Map<Integer, GroupView> finals = new TreeMap<>();
        groups.stream().filter(g -> g.group().isFinal()).forEach(g -> finals.put(g.group().getPosition(), g));
        List<Integer> refunded = finals.isEmpty()
                ? List.of(2)
                : finals.values().stream().filter(g -> g.group().isFeeRefund()).map(g -> g.group().getPosition()).toList();

        List<PrizePlace> prizes = new ArrayList<>();
        BigDecimal fee = tournament.getEntryFee();
        BigDecimal rest = pool.subtract(fee.multiply(BigDecimal.valueOf(refunded.size()))).max(BigDecimal.ZERO);
        List<BigDecimal> amounts = distribution.split(rest);
        List<Integer> percentages = distribution.percentages();
        GroupView final1 = finals.get(TournamentGroup.FINAL_1);
        for (int i = 0; i < amounts.size(); i++) {
            List<String> winners = finished ? namesAtPlace(final1, i + 1) : List.of();
            prizes.add(new PrizePlace(i + 1, "Finala 1 · locul " + (i + 1), percentages.get(i), amounts.get(i),
                    winners.isEmpty() ? null : String.join(", ", winners), winners.size() > 1));
        }
        for (int position : refunded) {
            List<String> winners = finished ? namesAtPlace(finals.get(position), 1) : List.of();
            prizes.add(new PrizePlace(1, "Finala " + position + " · locul 1", null, fee.setScale(2, RoundingMode.HALF_UP),
                    winners.isEmpty() ? null : String.join(", ", winners), winners.size() > 1));
        }
        return prizes;
    }

    /**
     * Jucătorii de pe locul dat al unei finale. Dacă finala s-a încheiat (manual) fără niciun meci jucat,
     * contează ordinea de calificare din grupe (locul în grupă, apoi ratingul), deci premiile au mereu câștigător.
     */
    private static List<String> namesAtPlace(GroupView group, int place) {
        if (group == null) {
            return List.of();
        }
        boolean noStandings = group.standings().stream().allMatch(r -> r.place() == 0);
        if (noStandings) {
            return place <= group.members().size()
                    ? List.of(group.members().get(place - 1).getPlayer().getDisplayName())
                    : List.of();
        }
        Map<Long, String> names = new HashMap<>();
        group.members().forEach(p -> names.put(p.getId(), p.getPlayer().getDisplayName()));
        return namesCovering(group.standings(), names, place);
    }

    private void requireCanRecord(Tournament tournament) {
        if (tournament.getStatus() == TournamentStatus.REGISTRATION) {
            throw new BusinessException("Turneul nu a început încă");
        }
        if (SecurityUtils.canManageTournaments()) {
            return;
        }
        if (tournament.getStatus() == TournamentStatus.FINISHED) {
            throw new BusinessException("Turneul s-a încheiat; rezultatele pot fi corectate doar de administrator sau de managerul de turnee");
        }
        boolean participant = currentPlayer()
                .map(player -> participantRepository.existsByTournamentIdAndPlayerId(tournament.getId(), player.getId()))
                .orElse(false);
        if (!participant) {
            throw new BusinessException("Doar participanții turneului pot introduce rezultate");
        }
    }

    private static void apply(TournamentForm form, Tournament tournament) {
        String name = Texts.trimToNull(form.getName());
        if (name == null) {
            throw new BusinessException("Introduceți numele turneului");
        }
        if (name.length() > 150) {
            throw new BusinessException("Numele turneului poate avea cel mult 150 de caractere");
        }
        if (form.getDate() == null) {
            throw new BusinessException("Alegeți data turneului");
        }
        tournament.setName(name);
        tournament.setTournamentDate(form.getDate());
    }

    /** Validează întâi toată configurarea, apoi o aplică (turneul nu rămâne pe jumătate modificat). */
    private static void applySettings(TournamentSettings settings, Tournament tournament, int participants) {
        if (settings == null || settings.getFormat() == null) {
            throw new BusinessException("Alegeți tipul turneului");
        }
        if (settings.getBestOf() == null || !ALLOWED_BEST_OF.contains(settings.getBestOf())) {
            throw new BusinessException("Numărul de seturi trebuie să fie 3, 5 sau 7");
        }
        Integer groupCount = null;
        KnockoutType knockoutType = null;
        if (settings.getFormat() == TournamentFormat.KNOCKOUT) {
            knockoutType = settings.getKnockoutType();
            if (knockoutType == null) {
                throw new BusinessException("Alegeți tipul tabloului eliminatoriu");
            }
        }
        if (settings.getFormat() == TournamentFormat.GROUPS || settings.getFormat() == TournamentFormat.GROUPS_FINALS
                || settings.getFormat() == TournamentFormat.GROUPS_KNOCKOUT) {
            groupCount = settings.getGroupCount();
            int minimum = settings.getFormat() == TournamentFormat.GROUPS_FINALS ? 2 : 1;
            if (groupCount == null || groupCount < minimum) {
                throw new BusinessException(minimum == 1 ? "Alegeți cel puțin o grupă" : "Alegeți cel puțin 2 grupe");
            }
            if (participants < groupCount * 2) {
                throw new BusinessException("Pentru {0} grupe sunt necesari cel puțin {1} participanți (minimum 2 în fiecare grupă)", groupCount, groupCount * 2);
            }
        }
        Integer winners = null;
        BigDecimal fee = null;
        if (settings.isCommercial()) {
            winners = settings.getWinnersCount();
            if (winners == null || winners < 1 || winners > 3) {
                throw new BusinessException("Alegeți numărul de câștigători (1, 2 sau 3)");
            }
            if (settings.getEntryFee() == null || settings.getEntryFee().signum() <= 0) {
                throw new BusinessException("Introduceți taxa de participare");
            }
            fee = settings.getEntryFee().setScale(2, RoundingMode.HALF_UP);
        }
        tournament.setFormat(settings.getFormat());
        tournament.setBestOf(settings.getBestOf());
        tournament.setCommercial(settings.isCommercial());
        tournament.setWinnersCount(winners);
        tournament.setEntryFee(fee);
        tournament.setGroupCount(groupCount);
        tournament.setKnockoutType(knockoutType);
    }

    /**
     * Modifică premiile unui turneu în desfășurare: turneu comercial sau nu, taxa, numărul de câștigători și
     * finalele cu taxa returnată. Sumele se recalculează la afișare, din participanții și clasamentele de acum.
     */
    @PreAuthorize("hasAnyRole('ADMIN', 'TOURNAMENT_MANAGER')")
    @Transactional
    public void updatePrizes(Long tournamentId, PrizeSettings settings) {
        Tournament tournament = requireTournament(tournamentId);
        if (tournament.getStatus() != TournamentStatus.IN_PROGRESS) {
            throw new BusinessException("Premiile se pot modifica doar la un turneu în desfășurare");
        }
        Integer winners = null;
        BigDecimal fee = null;
        if (settings.commercial()) {
            winners = settings.winnersCount();
            if (winners == null || winners < 1 || winners > 3) {
                throw new BusinessException("Alegeți numărul de câștigători (1, 2 sau 3)");
            }
            if (settings.entryFee() == null || settings.entryFee().signum() <= 0) {
                throw new BusinessException("Introduceți taxa de participare");
            }
            fee = settings.entryFee().setScale(2, RoundingMode.HALF_UP);
        }
        List<TournamentGroup> finals = groupRepository.findByTournamentIdOrderByStageAscPositionAsc(tournamentId).stream()
                .filter(TournamentGroup::isFinal)
                .toList();
        int finalCount = finals.size();
        if (settings.commercial() && settings.feeRefundFinals().stream().anyMatch(f -> f < 2 || f > finalCount)) {
            throw new BusinessException("Taxa se poate returna doar câștigătorilor finalelor 2–{0}", Math.max(2, finalCount));
        }
        tournament.setCommercial(settings.commercial());
        tournament.setWinnersCount(winners);
        tournament.setEntryFee(fee);
        tournamentRepository.save(tournament);
        for (TournamentGroup group : finals) {
            group.setFeeRefund(settings.commercial() && settings.feeRefundFinals().contains(group.getPosition()));
            groupRepository.save(group);
        }
    }

    private Tournament requireTournament(Long tournamentId) {
        return tournamentRepository.findById(tournamentId)
                .orElseThrow(() -> new BusinessException("Turneul nu mai există"));
    }

    private Tournament requireOpenTournament(Long tournamentId) {
        Tournament tournament = requireTournament(tournamentId);
        if (!tournament.isRegistrationOpen()) {
            throw new BusinessException("Turneul a început deja; înscrierea este închisă");
        }
        return tournament;
    }

    private Optional<Player> currentPlayer() {
        return SecurityUtils.currentUsername()
                .flatMap(userRepository::findByUsername)
                .map(AppUser::getPlayer);
    }

    private static final RandomGenerator RANDOM = new SecureRandom();

    /** Ordinea inițială: rating descrescător, apoi alfabetic. */
    private static final Comparator<TournamentParticipant> BY_RATING = Comparator
            .comparingInt((TournamentParticipant p) -> -p.getPlayer().getRating())
            .thenComparing(p -> p.getPlayer().getLastName(), String.CASE_INSENSITIVE_ORDER)
            .thenComparing(p -> p.getPlayer().getFirstName(), String.CASE_INSENSITIVE_ORDER);
}
