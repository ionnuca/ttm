package md.ttm.service.tournament;

import jakarta.persistence.EntityManager;
import md.ttm.IntegrationTest;
import md.ttm.common.BusinessException;
import md.ttm.model.player.Player;
import md.ttm.model.tournament.TournamentMatch;
import md.ttm.repository.PlayerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithMockUser;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@IntegrationTest
@WithMockUser(username = "admin", roles = "ADMIN")
class PrizeEditingIT {

    @Autowired
    TournamentService tournamentService;
    @Autowired
    PlayerRepository playerRepository;
    @Autowired
    EntityManager entityManager;

    @Test
    void turneuInDesfasurare_devineComercialSiInapoi() {
        Long id = tournamentWith(4);
        tournamentService.start(id, TournamentSettings.roundRobin(5));
        assertThat(details(id).prizePool()).isNull();

        tournamentService.updatePrizes(id, new PrizeSettings(true, 2, new BigDecimal("100"), Set.of()));
        TournamentDetails commercial = details(id);
        assertThat(commercial.tournament().isCommercial()).isTrue();
        assertThat(commercial.prizePool()).isEqualByComparingTo("400");
        assertThat(commercial.prizes()).hasSize(2);

        tournamentService.updatePrizes(id, new PrizeSettings(true, 3, new BigDecimal("50"), Set.of()));
        assertThat(details(id).prizes()).hasSize(3);
        assertThat(details(id).prizePool()).isEqualByComparingTo("200");

        tournamentService.updatePrizes(id, new PrizeSettings(false, null, null, Set.of()));
        assertThat(details(id).prizePool()).isNull();
        assertThat(details(id).tournament().getEntryFee()).isNull();
    }

    @Test
    void finale_seAlegFinaleleCuTaxaReturnata() {
        Long id = tournamentWith(8);
        tournamentService.start(id, TournamentSettings.twoStages(5, 2));
        playFavourites(id);
        tournamentService.startFinals(id, new FinalsSettings(3, 1, Set.of()));

        tournamentService.updatePrizes(id, new PrizeSettings(true, 1, new BigDecimal("50"), Set.of(2, 3)));
        TournamentDetails details = details(id);
        assertThat(details.finals()).filteredOn(g -> g.group().isFeeRefund())
                .extracting(g -> g.group().getPosition()).containsExactlyInAnyOrder(2, 3);
        // 8 × 50 = 400: câte 50 pentru câștigătorii F2 și F3, restul de 300 pentru F1
        assertThat(details.prizes()).extracting(PrizePlace::amount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("300"), new BigDecimal("50"), new BigDecimal("50"));

        assertThatThrownBy(() -> tournamentService.updatePrizes(id, new PrizeSettings(true, 1, new BigDecimal("50"), Set.of(4))))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void validare() {
        Long id = tournamentWith(4);
        assertThatThrownBy(() -> tournamentService.updatePrizes(id, new PrizeSettings(true, 1, new BigDecimal("50"), Set.of())))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("în desfășurare");
        tournamentService.start(id, TournamentSettings.roundRobin(5));
        assertThatThrownBy(() -> tournamentService.updatePrizes(id, new PrizeSettings(true, 1, null, Set.of())))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> tournamentService.updatePrizes(id, new PrizeSettings(true, 4, new BigDecimal("50"), Set.of())))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @WithMockUser(username = "jucator", roles = "USER")
    void jucatorulObisnuitNuPoateModifica() {
        assertThatThrownBy(() -> tournamentService.updatePrizes(1L, new PrizeSettings(false, null, null, Set.of())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    private void playFavourites(Long id) {
        for (TournamentMatch m : new ArrayList<>(details(id).matches())) {
            if (m.isPlayed()) {
                continue;
            }
            boolean aStronger = m.getParticipantA().getSeed() < m.getParticipantB().getSeed();
            tournamentService.recordResult(m.getId(), aStronger ? MatchResultForm.sets(3, 1) : MatchResultForm.sets(1, 3));
        }
    }

    private Long tournamentWith(int players) {
        Long id = tournamentService.create(new TournamentForm("Premii", LocalDate.of(2026, 3, 1))).getId();
        for (int i = 1; i <= players; i++) {
            Player p = new Player("P" + i, "Test");
            p.setInitialRating(1500 - i * 10);
            p.setRating(1500 - i * 10);
            tournamentService.addParticipant(id, playerRepository.save(p).getId());
        }
        return id;
    }

    private TournamentDetails details(Long id) {
        entityManager.flush();
        entityManager.clear();
        return tournamentService.findDetails(id).orElseThrow();
    }
}
