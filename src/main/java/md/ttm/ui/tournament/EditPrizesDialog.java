package md.ttm.ui.tournament;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.checkbox.CheckboxGroup;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.radiobutton.RadioButtonGroup;
import com.vaadin.flow.component.textfield.BigDecimalField;
import com.vaadin.flow.data.value.ValueChangeMode;
import md.ttm.i18n.Tr;
import md.ttm.model.tournament.PrizeDistribution;
import md.ttm.model.tournament.Tournament;
import md.ttm.service.tournament.GroupView;
import md.ttm.service.tournament.PrizeSettings;
import md.ttm.ui.components.Notifications;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * „Editează premiile” la un turneu în desfășurare: turneu comercial sau nu, taxa de participare, numărul de
 * câștigători și, după începerea finalelor, finalele al căror câștigător primește cât taxa. Previzualizarea arată
 * sumele cu participanții de acum.
 */
class EditPrizesDialog extends Dialog {

    private final Checkbox commercial = new Checkbox(Tr.t("Turneu comercial (cu taxă de participare și premii)"));
    private final RadioButtonGroup<Integer> winners = new RadioButtonGroup<>(Tr.t("Numărul de câștigători"));
    private final BigDecimalField entryFee = new BigDecimalField(Tr.t("Taxa de participare"));
    private final CheckboxGroup<Integer> feeRefunds = new CheckboxGroup<>(Tr.t("Câștigătorul primește cât taxa de participare"));
    private final Span preview = new Span();
    private final int participants;
    /** Câștigătorul părții a doua (F2 / Tabloul 2) primește taxa, când nu se aleg finalele una câte una. */
    private final boolean secondPartRefund;

    EditPrizesDialog(Tournament tournament, int participants, List<GroupView> finals, boolean secondPartRefund,
                     Consumer<PrizeSettings> onSave) {
        this.participants = participants;
        this.secondPartRefund = secondPartRefund && finals.isEmpty();
        setHeaderTitle(Tr.t("Editează premiile"));
        setWidth("min(95vw, 30rem)");

        winners.setItems(1, 2, 3);
        winners.setItemLabelGenerator(n -> PrizeDistribution.forWinners(n).getLabel());
        winners.addThemeName("vertical");
        entryFee.setSuffixComponent(new Span("lei"));
        entryFee.setValueChangeMode(ValueChangeMode.EAGER);
        entryFee.setWidthFull();

        List<Integer> candidates = finals.stream()
                .map(g -> g.group().getPosition())
                .filter(p -> p >= 2)
                .toList();
        feeRefunds.setItems(candidates);
        feeRefunds.setItemLabelGenerator(n -> "F" + n);
        feeRefunds.setHelperText(Tr.t("Restul sumei se împarte între premiații Finalei 1"));
        feeRefunds.setValue(finals.stream()
                .filter(g -> g.group().isFeeRefund())
                .map(g -> g.group().getPosition())
                .collect(Collectors.toSet()));

        commercial.setValue(tournament.isCommercial());
        winners.setValue(tournament.getWinnersCount() != null ? tournament.getWinnersCount() : 3);
        entryFee.setValue(tournament.getEntryFee());

        Div commercialSection = new Div(winners, entryFee, feeRefunds, preview);
        commercialSection.getStyle()
                .set("display", "flex").set("flex-direction", "column").set("gap", "var(--lumo-space-s)")
                .set("padding", "var(--lumo-space-s) var(--lumo-space-m)")
                .set("border-radius", "var(--lumo-border-radius-l)")
                .set("background", "var(--lumo-contrast-5pct)");
        preview.getStyle().set("font-size", "var(--lumo-font-size-s)");
        feeRefunds.setVisible(!candidates.isEmpty());

        commercial.addValueChangeListener(e -> {
            commercialSection.setVisible(e.getValue());
            update();
        });
        winners.addValueChangeListener(e -> update());
        entryFee.addValueChangeListener(e -> update());
        feeRefunds.addValueChangeListener(e -> update());
        commercialSection.setVisible(commercial.getValue());

        Span note = new Span(Tr.t("Sumele se recalculează din participanții de acum; câștigătorii se stabilesc la încheierea turneului."));
        note.getStyle().set("font-size", "var(--lumo-font-size-s)").set("color", "var(--lumo-secondary-text-color)");
        Div content = new Div(commercial, commercialSection, note);
        content.getStyle().set("display", "flex").set("flex-direction", "column").set("gap", "var(--lumo-space-m)");
        add(content);
        update();

        Button save = new Button(Tr.t("Salvează"), VaadinIcon.CHECK.create(), e -> {
            boolean isCommercial = commercial.getValue();
            if (isCommercial && (entryFee.getValue() == null || entryFee.getValue().signum() <= 0)) {
                entryFee.setInvalid(true);
                entryFee.setErrorMessage(Tr.t("Introduceți taxa de participare"));
                return;
            }
            try {
                onSave.accept(new PrizeSettings(isCommercial, isCommercial ? winners.getValue() : null,
                        isCommercial ? entryFee.getValue() : null, isCommercial ? feeRefunds.getValue() : Set.of()));
                close();
            } catch (RuntimeException ex) {
                Notifications.error(Notifications.saveError(ex));
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        getFooter().add(new Button(Tr.t("Anulează"), e -> close()), save);
    }

    /** Suma acumulată și premiile cu valorile din formular. */
    private void update() {
        BigDecimal fee = entryFee.getValue();
        if (!commercial.getValue() || fee == null || fee.signum() <= 0 || winners.getValue() == null) {
            preview.setText(Tr.t("Suma acumulată = taxa × {0} participanți.", participants));
            return;
        }
        int refunds = feeRefunds.isVisible() ? feeRefunds.getValue().size() : (secondPartRefund ? 1 : 0);
        BigDecimal pool = fee.multiply(BigDecimal.valueOf(participants));
        BigDecimal toSplit = pool.subtract(fee.multiply(BigDecimal.valueOf(refunds))).max(BigDecimal.ZERO);
        List<BigDecimal> amounts = PrizeDistribution.forWinners(winners.getValue()).split(toSplit);
        List<String> places = new ArrayList<>();
        for (int i = 0; i < amounts.size(); i++) {
            places.add(Tr.t("locul {0}", i + 1) + ": " + TournamentLabels.money(amounts.get(i)));
        }
        if (feeRefunds.isVisible()) {
            feeRefunds.getValue().stream().sorted()
                    .forEach(f -> places.add(Tr.t("câștigătorul F{0}", f) + ": " + TournamentLabels.money(fee)));
        } else if (secondPartRefund) {
            places.add(Tr.t("câștigătorul F2 (Tabloului 2)") + ": " + TournamentLabels.money(fee));
        }
        preview.setText(Tr.t("Suma acumulată: {0} ({1} participanți) — {2}.",
                TournamentLabels.money(pool), participants, String.join(", ", places)));
    }
}
