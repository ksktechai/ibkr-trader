package nz.co.ksktech.tigertrader;

import nz.co.ksktech.tigertrader.Broker.OrderState;
import nz.co.ksktech.tigertrader.Broker.OrderState.Proof;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What counts as a fill (review of ad1d878): this order, exactly this quantity. Everything unclear stops, nothing is resent. */
class ExecutorProofTest {

    private static final long ID = 1000;
    private static final LocalDate EXP = LocalDate.of(2027, 1, 29);
    private static final Broker.Put PUT = new Broker.Put("SPY", EXP, new BigDecimal("690.0"));

    /** Answers from a script; the last one is repeated. */
    private static final class Scripted extends FakeBroker {
        final Deque<Supplier<OrderState>> beforeCancel = new ArrayDeque<>(), afterCancel = new ArrayDeque<>();
        RuntimeException placing, cancelling;
        int placed, cancels;
        boolean answersTheIdAsked;

        @Override
        public long placeLimit(Put put, boolean buy, int qty, double limit) {
            placed++;
            if (placing != null) throw placing;
            return ID + placed - 1;
        }

        @Override
        public OrderState order(long id) {
            Deque<Supplier<OrderState>> script = cancels == 0 || afterCancel.isEmpty() ? beforeCancel : afterCancel;
            OrderState s = (script.size() > 1 ? script.poll() : script.peek()).get();
            return answersTheIdAsked ? new OrderState(id, s.status(), s.filled(), s.avgPrice(), s.commission(), s.reason()) : s;
        }

        @Override
        public void cancel(long id) {
            cancels++;
            if (cancelling != null) throw cancelling;
        }
    }

    private Scripted broker;

    @BeforeEach
    void setUp() {
        broker = new Scripted();
        broker.spot = FakeBroker.spotAt(700, java.time.Instant.EPOCH);
        broker.chains.put(EXP, List.of(FakeBroker.put(EXP, 690, 4.00, 4.10, 0)));
    }

    private static OrderState answer(long id, String status, long filled) {
        return new OrderState(id, status, filled, 2.00, 9.99, "");
    }

    private void before(OrderState... s) {
        for (OrderState x : s) broker.beforeCancel.add(() -> x);
    }

    private void after(OrderState... s) {
        for (OrderState x : s) broker.afterCancel.add(() -> x);
    }

    private Executor.Fill work() {
        return new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000).work(PUT, true, 1, null);
    }

    private void stuckAfterOneOrder(String why) {
        Executor.Fill f = work();
        assertThat(f.outcome()).isEqualTo(Executor.Outcome.STUCK);
        assertThat(f.isFilled()).isFalse();
        assertThat(f.fee()).isZero();
        assertThat(f.note()).contains(why);
        assertThat(broker.placed).as("orders sent").isEqualTo(1);
    }

    @Test
    void filledWithoutAnOrderNumberOrQuantity() {   // the review's own example
        before(answer(-1, "Filled", 0));
        stuckAfterOneOrder("no order number");
    }

    @Test
    void filledWithNothingExecuted() {
        before(answer(ID, "Filled", 0));
        stuckAfterOneOrder("contradict");
    }

    @Test
    void anotherOrdersFill() {
        before(answer(ID + 77, "Filled", 1));
        stuckAfterOneOrder("was about order " + (ID + 77));
    }

    @Test
    void moreThanOrdered() {
        before(answer(ID, "Filled", 2));
        stuckAfterOneOrder("2 filled, but only 1 ordered");
    }

    @Test
    void theQuantityMayArriveAMomentAfterTheStatus() {
        before(answer(ID, "Filled", 0), answer(ID, "Filled", 1));
        Executor.Fill f = work();
        assertThat(f.isFilled()).isTrue();
        assertThat(f.fee()).isEqualTo(9.99);
        assertThat(broker.cancels).isZero();
    }

    /** First "Filled", then "Cancelled, nothing filled": one of the two is wrong, so no second order. */
    @Test
    void contradictionAfterTheCancel() {
        before(answer(ID, "Filled", 0));
        after(answer(ID, "Cancelled", 0));
        stuckAfterOneOrder("contradict");
    }

    @Test
    void unclearAnswersAfterTheCancel() {
        for (OrderState bad : List.of(answer(-1, "Cancelled", 0), answer(ID + 5, "Cancelled", 0), answer(ID, "Filled", 2),
                answer(ID, "Unknown", 0), answer(ID, "Rejected", 1), answer(ID, "Submitted", 0))) {
            setUp();
            before(answer(ID, "Submitted", 0));
            after(bad);
            Executor.Fill f = work();
            assertThat(f.outcome()).as(bad.toString()).isEqualTo(Executor.Outcome.STUCK);
            assertThat(broker.placed).as(bad.toString()).isEqualTo(1);
        }
    }

    @Test
    void aFillThatRacesTheCancelCounts() {
        before(answer(ID, "Submitted", 0));
        after(answer(ID, "Submitted", 0), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
        assertThat(broker.placed).isEqualTo(1);
    }

    @Test
    void aFailedCancelIsFollowedByAQuestionNotByAnotherOrder() {
        before(answer(ID, "Submitted", 0));
        after(answer(ID, "Filled", 1));
        broker.cancelling = new IllegalStateException("Tiger 1200: order already filled");
        assertThat(work().isFilled()).isTrue();

        setUp();
        before(answer(ID, "Submitted", 0));
        broker.cancelling = new IllegalStateException("Tiger 2: timeout");
        stuckAfterOneOrder("not confirmed cancelled");
    }

    @Test
    void noAnswerAtAll() {
        broker.beforeCancel.add(() -> { throw new IllegalStateException("Tiger 1: server error"); });
        stuckAfterOneOrder("no answer about it");
    }

    @Test
    void aTimeoutWhenSendingIsNotARefusal() {
        broker.placing = new IllegalStateException("Tiger 2: network read time out");
        stuckAfterOneOrder("the order may exist");
        setUp();
        broker.placing = new Broker.OrderRefused("Tiger 1200: price is not valid");
        assertThatThrownBy(this::work).isInstanceOf(Broker.OrderRefused.class);
        assertThat(broker.placed).isEqualTo(1);
    }

    @Test
    void whichErrorsAreRefusals() {
        assertThat(TigerApi.refused(1200, "BAD_REQUEST: Orders cannot be placed at this moment")).isTrue();
        assertThat(TigerApi.refused(1000, "common param error")).isTrue();
        assertThat(TigerApi.refused(5, "rate limit error")).isTrue();
        assertThat(TigerApi.refused(1, "server error")).isFalse();
        assertThat(TigerApi.refused(2, "network read time out")).isFalse();
        assertThat(TigerApi.refused(1200, "request timed out")).isFalse();
        assertThat(TigerApi.refused(-1, null)).isFalse();
    }

    @Test
    void anOrdinaryCancelStillTriesTheNextPrice() {
        before(answer(ID, "Submitted", 0));
        after(answer(ID, "Cancelled", 0));
        broker.answersTheIdAsked = true;
        Executor.Fill f = work();
        assertThat(f.outcome()).isEqualTo(Executor.Outcome.NOT_FILLED);
        assertThat(broker.placed).isEqualTo(5);
    }

    @Test
    void theProofTable() {
        assertThat(answer(ID, "Filled", 1).proof(ID, 1)).isEqualTo(Proof.FILLED);
        assertThat(answer(ID, "Cancelled", 1).proof(ID, 1)).isEqualTo(Proof.FILLED);   // filled just before the cancel arrived
        assertThat(answer(ID, "Submitted", 0).proof(ID, 1)).isEqualTo(Proof.WORKING);
        assertThat(answer(ID, "Submitted", 1).proof(ID, 2)).isEqualTo(Proof.WORKING);
        assertThat(answer(ID, "Cancelled", 1).proof(ID, 2)).isEqualTo(Proof.UNCLEAR);
        assertThat(answer(ID, "Cancelled", 0).proof(ID, 1)).isEqualTo(Proof.NOTHING_DONE);
        assertThat(answer(ID, "Filled", -1).proof(ID, 1)).isEqualTo(Proof.UNCLEAR);
        assertThat(answer(ID, null, 1).proof(ID, 1)).isEqualTo(Proof.UNCLEAR);
        List<Proof> all = new ArrayList<>(List.of(Proof.values()));
        assertThat(all).hasSize(4);
    }
}
