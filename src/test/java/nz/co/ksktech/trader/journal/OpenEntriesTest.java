package nz.co.ksktech.trader.journal;

import nz.co.ksktech.trader.journal.JournalEvent.Type;
import nz.co.ksktech.trader.reconcile.PaperDay;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static nz.co.ksktech.trader.TestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;

class OpenEntriesTest {

    private final List<JournalEvent> journal = new ArrayList<>();

    private void line(Type type, String symbol, Long quantity, String detail) {
        line(at(DAY, 9, 33), type, symbol, quantity, detail);
    }

    private void line(Instant when, Type type, String symbol, Long quantity, String detail) {
        journal.add(new JournalEvent(when, type, symbol, quantity, new BigDecimal("6.60"), null, null, null, detail));
    }

    private void sent(String symbol, String id) {
        line(Type.ENTRY_SUBMITTED, symbol, 100L, id == null ? "corr a | break" : OpenEntries.withNumber("corr a | break", id));
    }

    private List<String> open() {
        return OpenEntries.find(journal, ET).stream().map(o -> o.symbol() + " " + o.orderId() + " " + o.bought()).toList();
    }

    @Test
    void openUntilItsOwnEnd() {
        sent("DFLI", "41");
        assertThat(open()).containsExactly("DFLI 41 0");
        line(Type.ORDER_REJECTED, "DFLI", 0L, "TAKE_PROFIT order 42: no");
        line(Type.ORDER_REJECTED, "DFLI", 0L, "STOP_LOSS order 43: no");
        line(Type.EXITED, "DFLI", 40L, "STOP_LOSS order 43");
        line(Type.ENTRY_EXPIRED, "OTHER", null, "order 41");
        line(Type.ENTRY_EXPIRED, "DFLI", null, "order 38");
        assertThat(open()).containsExactly("DFLI 41 0");
        line(Type.ORDER_REJECTED, "DFLI", 0L, "ENTRY order 41: no");
        assertThat(open()).isEmpty();
    }

    @Test
    void openUntilAllSharesAreBoughtOrTheRestIsCancelled() {
        sent("DFLI", "41");
        line(Type.ENTRY_FILLED, "DFLI", 40L, "order 41");
        assertThat(open()).containsExactly("DFLI 41 40");
        line(Type.ENTRY_FILLED, "DFLI", 60L, "order 41");
        assertThat(open()).isEmpty();
        sent("RGP", "44");
        line(Type.ENTRY_FILLED, "RGP", 40L, "order 44, partial, rest cancelled");
        assertThat(open()).isEmpty();
    }

    /** Lines of older versions have no number; then the stock decides. */
    @Test
    void olderLines() {
        sent("DFLI", null);
        sent("RGP", "44");
        assertThat(open()).containsExactly("DFLI null 0", "RGP 44 0");
        line(Type.ORDER_REJECTED, "DFLI", 0L, "TAKE_PROFIT order 42: no");
        assertThat(open()).containsExactly("DFLI null 0", "RGP 44 0");
        line(Type.ENTRY_EXPIRED, "DFLI", null, "order 41");
        assertThat(open()).containsExactly("RGP 44 0");
    }

    /** The daily comparison: a refused target doesn't make the purchase a refused one. */
    @Test
    void theDaysListKeepsAnOrderWhoseTargetWasRefused() {
        sent("DFLI", "41");
        line(Type.ORDER_REJECTED, "DFLI", 0L, "TAKE_PROFIT order 42: no");
        String waiting = PaperDay.from(journal, DAY, ET).trades().getFirst().toString();
        line(Type.ORDER_REJECTED, "DFLI", 0L, "ENTRY order 41: no");
        assertThat(waiting).doesNotContain("rejected");
        assertThat(PaperDay.from(journal, DAY, ET).trades().getFirst().toString()).contains("rejected");
    }

    /** The lines as the bot wrote them until now, without numbers: bought, a part bought, expired, refused. None stays open. */
    @Test
    void ordersOfTheOldVersionThatEndedAreNotAskedAbout() {
        for (String s : List.of("A", "B", "C", "D")) sent(s, null);
        line(Type.ENTRY_FILLED, "A", 100L, "order 1");
        line(Type.ENTRY_FILLED, "B", 75L, "order 1, partial, rest cancelled");
        line(Type.ENTRY_EXPIRED, "C", null, "order 4 ");
        line(Type.ORDER_REJECTED, "D", 0L, "ENTRY order 7: ");
        line(Type.ORDER_REJECTED, "D", 0L, "TAKE_PROFIT order 8: ");
        assertThat(open()).isEmpty();
    }

    /** Neither a new day nor its summary is an end, however long ago it was. Its own end counts on any later day. */
    @Test
    void openAcrossDays() {
        line(at(DAY.minusDays(40), 9, 33), Type.ENTRY_SUBMITTED, "DFLI", 100L, OpenEntries.withNumber("corr a | break", "41"));
        line(at(DAY.minusDays(40), 16, 10), Type.DAY_SUMMARY, null, null, "entries 1");
        assertThat(open()).containsExactly("DFLI 41 0");
        line(Type.ENTRY_EXPIRED, "DFLI", null, "order 41 ");
        assertThat(open()).isEmpty();
    }

    /** The owner's answer: a /resume after the bot asked about exactly this order. */
    @Test
    void onlyTheAnswerToItsOwnQuestionCounts() {
        sent("DFLI", "41");
        String question = OpenEntries.question(OpenEntries.find(journal, ET).getFirst(), ET);
        line(Type.PAUSED, null, null, "by hand");
        line(Type.RESUMED, null, null, "resumed");
        line(Type.PAUSED, null, null, question.replace("41", "44"));
        line(Type.RESUMED, null, null, "resumed");
        line(Type.PAUSED, null, null, question);
        assertThat(open()).containsExactly("DFLI 41 0");
        sent("DFLI", "50");
        line(Type.RESUMED, null, null, "resumed");
        assertThat(open()).containsExactly("DFLI 50 0");
    }

    /** The broker lists it after the answer: open and not asked. But not if the number was given to a newer order since. */
    @Test
    void anAnswerCanBeTakenBack() {
        sent("DFLI", "41");
        var o = OpenEntries.find(journal, ET).getFirst();
        line(Type.PAUSED, null, null, OpenEntries.question(o, ET));
        assertThat(OpenEntries.find(journal, ET).getFirst().asked()).isTrue();
        line(Type.RESUMED, null, null, "resumed");
        assertThat(OpenEntries.endedByOwner(journal, ET)).hasSize(1);
        line(Type.ERROR, null, null, OpenEntries.openAgain(o, ET));
        assertThat(OpenEntries.find(journal, ET)).containsExactly(o);
        assertThat(OpenEntries.endedByOwner(journal, ET)).isEmpty();
        line(Type.PAUSED, null, null, OpenEntries.question(o, ET));
        line(Type.RESUMED, null, null, "resumed");
        sent("RGP", "41");
        assertThat(OpenEntries.endedByOwner(journal, ET)).isEmpty();
        assertThat(open()).containsExactly("RGP 41 0");
    }
}
