package nz.co.ksktech.tigertrader;

import nz.co.ksktech.tigertrader.Broker.OrderState;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/** The smoke test must not say OK to answers the bot itself would stop at (sixth-round review). */
class SmokeTestRoundTripTest {

    private static final long ID = 1000;

    /** Answers from a script, before and after the cancel; the last one is repeated. */
    private static final class Scripted extends FakeBroker {
        final Deque<Supplier<OrderState>> before = new ArrayDeque<>(), after = new ArrayDeque<>();
        int cancels;

        @Override
        public OrderState order(long id) {
            Deque<Supplier<OrderState>> script = cancels == 0 ? before : after;
            return (script.size() > 1 ? script.poll() : script.peek()).get();
        }

        @Override
        public void cancel(long id) {
            cancels++;
        }
    }

    private final Scripted broker = new Scripted();
    private final List<String> said = new ArrayList<>();

    private static OrderState answer(String status, long filled, Double price, Double commission) {
        return new OrderState(ID, status, filled, price, commission, null);
    }

    private static OrderState clean(String status) {
        return answer(status, 0, 0.0, 0.0);
    }

    private void before(OrderState... s) {
        for (OrderState x : s) broker.before.add(() -> x);
    }

    private void after(OrderState... s) {
        for (OrderState x : s) broker.after.add(() -> x);
    }

    private boolean roundTrip() {
        return SmokeTest.roundTrip(broker, ms -> { }, said::add, "order", () -> ID);
    }

    private void failsAfterCancelling() {
        assertThat(roundTrip()).as(String.join("\n", said)).isFalse();
        assertThat(broker.cancels).as("a working order is still cancelled").isEqualTo(1);
        assertThat(said.getLast()).contains("the bot would stop").doesNotContain("OK");
    }

    @Test
    void anOrdinaryRoundTripIsOk() {
        before(clean("PendingSubmit"));
        after(clean("PendingCancel"), clean("Cancelled"));
        assertThat(roundTrip()).isTrue();
        assertThat(said.getLast()).endsWith("OK");
        assertThat(broker.cancels).isEqualTo(1);
    }

    @Test
    void aCommissionBeforeTheCancelIsNotForgotten() {   // the review's example
        before(answer("Submitted", 0, 0.0, 3.02));
        after(clean("Cancelled"));
        failsAfterCancelling();
    }

    @Test
    void aPriceBeforeTheCancelIsNotForgotten() {
        before(answer("Submitted", 0, 2.02, 0.0));
        after(clean("Cancelled"));
        failsAfterCancelling();
    }

    @Test
    void signsSeenWhileWaitingForTheCancelAreNotForgotten() {
        for (OrderState hint : List.of(answer("PendingCancel", 0, 0.0, 3.02), answer("PendingCancel", 0, 2.02, 0.0),
                answer("PendingCancel", 1, 0.05, 0.0), new OrderState(-1, "PendingCancel", 0, 0.0, 3.02, null))) {
            broker.cancels = 0;
            broker.before.clear();
            broker.after.clear();
            before(clean("Submitted"));
            after(hint, clean("Cancelled"));
            failsAfterCancelling();
        }
    }

    /** More filled than ordered, yet still working: a rest may be open, so it is cancelled as well. */
    @Test
    void aWorkingOrderWithSomethingFilledIsStillCancelled() {
        before(answer("Submitted", 2, 0.05, 3.02));
        after(clean("Cancelled"));
        failsAfterCancelling();
    }

    @Test
    void anOrderThatIsOverIsNotCancelledAgain() {
        before(answer("Filled", 1, 0.05, 3.02));
        assertThat(roundTrip()).isFalse();
        assertThat(broker.cancels).isZero();
        assertThat(said.getLast()).contains("FILLED unexpectedly");
    }

    @Test
    void aFailedQuestionDoesNotLeaveTheOrderWorking() {
        broker.before.add(() -> { throw new IllegalStateException("Tiger 1: server error"); });
        broker.after.add(() -> { throw new IllegalStateException("Tiger 1: server error"); });
        after(clean("Cancelled"));
        assertThat(roundTrip()).isTrue();
        assertThat(broker.cancels).isEqualTo(1);
    }

    @Test
    void noAnswerAtAllIsNotOk() {
        broker.before.add(() -> { throw new IllegalStateException("Tiger 1: server error"); });
        broker.after.add(() -> { throw new IllegalStateException("Tiger 1: server error"); });
        assertThat(roundTrip()).isFalse();
        assertThat(broker.cancels).isEqualTo(1);
    }

    @Test
    void anotherOrdersAnswerSaysNothing() {
        before(clean("Submitted"));
        after(new OrderState(ID + 77, "Filled", 1, 2.0, 3.02, null), clean("Cancelled"));
        assertThat(roundTrip()).isTrue();
    }
}
