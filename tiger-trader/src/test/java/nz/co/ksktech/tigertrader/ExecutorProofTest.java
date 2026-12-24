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
        return new OrderState(id, status, filled, filled == 0 ? 0.0 : 2.00, filled == 0 ? 0.0 : 9.99, "");   // price and fee are 0 until something fills
    }

    private void before(OrderState... s) {
        for (OrderState x : s) broker.beforeCancel.add(() -> x);
    }

    private void after(OrderState... s) {
        for (OrderState x : s) broker.afterCancel.add(() -> x);
    }

    private Executor.Fill work() {
        return work(1);
    }

    private Executor.Fill work(int qty) {
        return new Executor(broker, ms -> { }, s -> { }, 4, 10_000, 5_000).work(PUT, true, qty, null);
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

    /** Review of 01ef4ec: only an answer Tiger documents as a clear no counts as one. */
    @Test
    void whichErrorsAreRefusals() {
        for (String m : List.of("BAD_REQUEST:Orders cannot be place at this moment", "BAD_REQUEST: Orders cannot be placed at this moment",
                "BAD_REQUEST:You cannot place market or stop order during pre-market and after-hours trading",
                "The order quantity you entered exceeds your currently available position",
                "bad_request:We don't support trading of this stock now",
                "paper account response error\nBAD_REQUEST:Orders cannot be\nplace at this moment")) {
            assertThat(TigerApi.refused(1200, m)).as(m).isTrue();
            assertThat(TigerApi.refused(1300, m)).as(m).isTrue();
        }
        assertThat(TigerApi.refused(1100, "TRADE ORDER NOT ALLOWED")).isTrue();
        assertThat(TigerApi.refused(1000, "common param error(field 'account' cannot be empty)")).isTrue();
        assertThat(TigerApi.refused(1010, "biz param error(option symbol format error)")).isTrue();
        assertThat(TigerApi.refused(5, "rate limit error")).isTrue();
        assertThat(TigerApi.refused(4, "5:rate limit error(current limiting interface:place_order, up to 60 times per minute)")).isTrue();
        assertThat(TigerApi.refused(4, "4000:permission denied(current device does not have permission)")).isTrue();
        assertThat(TigerApi.refused(4, "access forbidden")).isTrue();
    }

    @Test
    void everyOtherErrorLeavesItOpen() {
        // the three cases reproduced in the review
        assertThat(TigerApi.refused(1100, "TRADE DUPLICATE ORDER ID")).isFalse();
        assertThat(TigerApi.refused(1300, null)).isFalse();
        assertThat(TigerApi.refused(1300, "paper account response error\nrequest timed out")).isFalse();

        for (int code : new int[]{4, 5, 1000, 1010, 1100, 1200, 1300}) {
            for (String m : new String[]{null, "", " \n ", "duplicate order id", "TIMED\nOUT", "time out", "read time-out", "Timeout",
                    "Orders cannot be placed at this moment\r\nrequest timed out", "TRADE ORDER NOT ALLOWED: DUPLICATE",
                    "internal_error:A system error occurred, please try again later"}) {
                assertThat(TigerApi.refused(code, m)).as(code + " " + m).isFalse();
            }
        }
        for (int code : new int[]{1100, 1200, 1300}) {
            assertThat(TigerApi.refused(code, "paper account response error")).as("no reason given").isFalse();
            assertThat(TigerApi.refused(code, "something new")).isFalse();
        }
        for (int code : new int[]{-1, 0, 1, 2, 3, 6, 999, 1001, 1050, 1201, 1399, 1400, 40013}) {
            assertThat(TigerApi.refused(code, "Orders cannot be placed at this moment")).as("code " + code).isFalse();
        }
    }

    // --- Review of 01ef4ec: what Tiger once said about an order is never forgotten ---

    @Test
    void tooMuchFilledIsNotForgottenWhenTheNextAnswerLooksRight() {   // the review's example: 2, then 1
        before(answer(ID, "Filled", 2), answer(ID, "Filled", 1));
        stuckAfterOneOrder("2 filled, but only 1 ordered");
    }

    @Test
    void tooMuchFilledAfterTheCancelIsNotForgottenEither() {
        before(answer(ID, "Submitted", 0));
        after(answer(ID, "Cancelled", 3), answer(ID, "Filled", 1));
        stuckAfterOneOrder("3 filled, but only 1 ordered");
    }

    @Test
    void tooMuchFilledInAnAnswerWithoutAnOrderNumber() {
        before(answer(-1, "Filled", 2), answer(ID, "Filled", 1));
        stuckAfterOneOrder("2 filled, but only 1 ordered");
    }

    @Test
    void aNegativeQuantityIsNotForgotten() {
        before(answer(ID, "Submitted", -1), answer(ID, "Filled", 1));
        stuckAfterOneOrder("-1 filled");
    }

    @Test
    void aFilledQuantityNeverGoesDown() {
        before(answer(ID, "Submitted", 2), answer(ID, "Submitted", 1), answer(ID, "Filled", 3));
        Executor.Fill f = work(3);
        assertThat(f.outcome()).isEqualTo(Executor.Outcome.STUCK);
        assertThat(f.note()).contains("went down from 2 to 1");
        assertThat(broker.placed).isEqualTo(1);
        assertThat(broker.cancels).as("a rest may still be working").isEqualTo(1);
    }

    @Test
    void aFillThatDisappearsAfterTheCancel() {
        before(answer(ID, "Submitted", 1));
        after(answer(ID, "Cancelled", 0));
        Executor.Fill f = work(2);
        assertThat(f.outcome()).isEqualTo(Executor.Outcome.STUCK);
        assertThat(f.note()).contains("went down from 1 to 0");
        assertThat(broker.placed).isEqualTo(1);
    }

    @Test
    void aFilledQuantityMayGrow() {
        before(answer(ID, "Submitted", 0), answer(ID, "Submitted", 1), answer(ID, "Filled", 3));
        assertThat(work(3).isFilled()).isTrue();
        assertThat(broker.cancels).isZero();
    }

    /** Another order's numbers say nothing about this one, too many or too few. */
    @Test
    void anotherOrdersQuantityIsNotHeldAgainstThisOne() {
        before(answer(ID + 77, "Filled", 5), answer(ID, "Submitted", 0), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
    }

    @Test
    void aPriceWithNothingFilledIsAHintOfAFill() {   // the review's example, which sent every price of the ladder
        before(new OrderState(ID, "Cancelled", 0, 2.02, 3.02, null));
        broker.answersTheIdAsked = true;
        stuckAfterOneOrder("contradict");
    }

    @Test
    void aPriceSeenBeforeTheCancelIsNotForgotten() {
        before(new OrderState(ID, "Submitted", 0, 2.02, 0.0, null));
        after(answer(ID, "Cancelled", 0));
        broker.answersTheIdAsked = true;
        stuckAfterOneOrder("contradict");
    }

    // --- Fifth-round review: a commission is a sign of a fill too ---

    @Test
    void aCommissionWithNothingFilledIsAHintOfAFill() {   // the review's example, which sent every price of the ladder
        before(new OrderState(ID, "Cancelled", 0, 0.0, 3.02, null));
        broker.answersTheIdAsked = true;
        stuckAfterOneOrder("contradict");
    }

    @Test
    void anOddCommissionIsAHintToo() {
        for (double odd : new double[]{-3.02, Double.NaN, Double.POSITIVE_INFINITY}) {
            setUp();
            before(new OrderState(ID, "Cancelled", 0, null, odd, null));
            broker.answersTheIdAsked = true;
            stuckAfterOneOrder("contradict");
        }
    }

    @Test
    void aCommissionSeenOnceIsNotForgotten() {
        before(new OrderState(ID, "Submitted", 0, 0.0, 3.02, null), answer(ID, "Submitted", 0));
        after(answer(ID, "Submitted", 0), answer(ID, "Cancelled", 0));
        broker.answersTheIdAsked = true;
        stuckAfterOneOrder("contradict");
        assertThat(broker.cancels).as("the order is still cancelled").isEqualTo(1);
    }

    @Test
    void aCommissionInAnAnswerWithoutAnOrderNumberIsNotForgotten() {
        before(new OrderState(-1, "Submitted", 0, 0.0, 3.02, null), answer(ID, "Cancelled", 0));
        stuckAfterOneOrder("contradict");
    }

    @Test
    void aFullFillSettlesAnEarlyCommission() {
        before(new OrderState(ID, "Submitted", 0, 0.0, 3.02, null), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
        setUp();
        before(answer(ID, "Submitted", 0));
        after(new OrderState(ID, "Cancelled", 0, 0.0, 3.02, null), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
        assertThat(broker.placed).isEqualTo(1);
    }

    @Test
    void anotherOrdersCommissionSaysNothing() {
        OrderState s = new OrderState(ID, "Submitted", 0, 0.0, 3.02, null);
        assertThat(s.mayHaveExecuted(ID)).isTrue();
        assertThat(s.mayHaveExecuted(ID + 77)).isFalse();
    }

    @Test
    void thePriceMayArriveBeforeTheQuantity() {
        before(new OrderState(ID, "Submitted", 0, 2.02, 0.0, null), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
        setUp();
        before(answer(ID, "Submitted", 0));
        after(new OrderState(ID, "Cancelled", 0, 2.02, 3.02, null), answer(ID, "Filled", 1));
        assertThat(work().isFilled()).isTrue();
        assertThat(broker.placed).isEqualTo(1);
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
        for (Double price : new Double[]{null, 0.0}) {
            assertThat(new OrderState(ID, "Cancelled", 0, price, 0.0, null).proof(ID, 1)).isEqualTo(Proof.NOTHING_DONE);
        }
        for (double odd : new double[]{2.02, -1, Double.NaN}) {
            assertThat(new OrderState(ID, "Cancelled", 0, odd, 0.0, null).proof(ID, 1)).as("price " + odd).isEqualTo(Proof.UNCLEAR);
        }
        assertThat(new OrderState(ID, "Cancelled", 0, 0.0, null, null).proof(ID, 1)).as("no commission").isEqualTo(Proof.NOTHING_DONE);
        assertThat(new OrderState(ID, "Cancelled", 0, 0.0, 3.02, null).proof(ID, 1)).as("commission").isEqualTo(Proof.UNCLEAR);
        assertThat(answer(ID, "Filled", -1).proof(ID, 1)).isEqualTo(Proof.UNCLEAR);
        assertThat(answer(ID, null, 1).proof(ID, 1)).isEqualTo(Proof.UNCLEAR);
        List<Proof> all = new ArrayList<>(List.of(Proof.values()));
        assertThat(all).hasSize(4);
    }
}
