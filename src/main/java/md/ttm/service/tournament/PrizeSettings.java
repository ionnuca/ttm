package md.ttm.service.tournament;

import java.math.BigDecimal;
import java.util.Set;

/**
 * Premiile unui turneu, modificabile și după începere: turneu comercial sau nu, taxa de participare, numărul de
 * câștigători și (la finale) finalele al căror câștigător primește cât taxa.
 *
 * @param feeRefundFinals pozițiile finalelor (de la 2) cu taxa returnată; contează doar după începerea finalelor
 */
public record PrizeSettings(boolean commercial, Integer winnersCount, BigDecimal entryFee, Set<Integer> feeRefundFinals) {

    public PrizeSettings {
        feeRefundFinals = feeRefundFinals == null ? Set.of() : Set.copyOf(feeRefundFinals);
    }
}
