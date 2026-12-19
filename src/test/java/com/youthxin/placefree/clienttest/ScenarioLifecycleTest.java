package com.youthxin.placefree.clienttest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Proves the once-only scenario lifecycle shared by both smoke modes: the scenario starts
 * exactly once, and continued ticks after success or failure return the latched decision
 * without rebuilding or re-ticking it.
 */
class ScenarioLifecycleTest {
    private static final int RUNNING_TICKS = 3;
    private static final int EXTRA_TICKS = 50;
    private static final String FAILURE_REASON = "client_synchronized: probe timed out";

    @Test
    void clientSuccessCompletesOnceAndContinuedTicksNeverRestart() {
        assertOnceOnly(
                ScenarioLifecycle.Mode.CLIENT, true, null, ScenarioLifecycle.Step.CLIENT_COMPLETE);
    }

    @Test
    void clientFailureAbortsOnceAndContinuedTicksNeverRestart() {
        assertOnceOnly(
                ScenarioLifecycle.Mode.CLIENT, false, FAILURE_REASON,
                ScenarioLifecycle.Step.CLIENT_ABORT);
    }

    @Test
    void visualSuccessContinuesOnceAndContinuedTicksNeverRestart() {
        assertOnceOnly(
                ScenarioLifecycle.Mode.VISUAL, true, null, ScenarioLifecycle.Step.VISUAL_CONTINUE);
    }

    @Test
    void visualFailureCarriesReasonAndContinuedTicksNeverRestart() {
        assertOnceOnly(
                ScenarioLifecycle.Mode.VISUAL, false, FAILURE_REASON,
                ScenarioLifecycle.Step.VISUAL_CONTINUE);
    }

    @Test
    void immediatelyTerminalScenarioStillStartsExactlyOnce() {
        Run run = new Run(
                ScenarioLifecycle.Mode.CLIENT, 0, new ScenarioLifecycle.Outcome(true, null));
        assertEquals(ScenarioLifecycle.Step.CLIENT_COMPLETE, run.lifecycle.tick());
        assertEquals(1, run.starts.size());
        for (int i = 0; i < EXTRA_TICKS; i++) {
            assertEquals(ScenarioLifecycle.Step.CLIENT_COMPLETE, run.lifecycle.tick());
        }
        assertEquals(1, run.starts.size());
        assertEquals(1, run.starts.get(0).ticks);
    }

    private static void assertOnceOnly(
            ScenarioLifecycle.Mode mode,
            boolean passed,
            String failureReason,
            ScenarioLifecycle.Step expectedStep) {
        ScenarioLifecycle.Outcome terminal = new ScenarioLifecycle.Outcome(passed, failureReason);
        Run run = new Run(mode, RUNNING_TICKS, terminal);
        for (int i = 0; i < RUNNING_TICKS; i++) {
            assertEquals(ScenarioLifecycle.Step.RUNNING, run.lifecycle.tick());
            assertNull(run.lifecycle.outcome());
            assertEquals(1, run.starts.size());
        }
        assertEquals(expectedStep, run.lifecycle.tick());
        assertSame(terminal, run.lifecycle.outcome());
        int ticksAtCompletion = run.starts.get(0).ticks;
        for (int i = 0; i < EXTRA_TICKS; i++) {
            assertEquals(expectedStep, run.lifecycle.tick());
            assertSame(terminal, run.lifecycle.outcome());
        }
        assertEquals(1, run.starts.size());
        assertEquals(ticksAtCompletion, run.starts.get(0).ticks);
    }

    /** Wires the lifecycle as the smoke does, with a factory that records every start. */
    private static final class Run {
        final List<CountingScenario> starts = new ArrayList<>();
        final ScenarioLifecycle<CountingScenario> lifecycle;

        Run(ScenarioLifecycle.Mode mode, int runningTicks, ScenarioLifecycle.Outcome terminal) {
            this.lifecycle = new ScenarioLifecycle<>(mode, () -> {
                CountingScenario scenario = new CountingScenario(runningTicks, terminal);
                this.starts.add(scenario);
                return scenario;
            }, CountingScenario::tick);
        }
    }

    private static final class CountingScenario {
        int ticks;
        private final int runningTicks;
        private final ScenarioLifecycle.Outcome terminal;

        CountingScenario(int runningTicks, ScenarioLifecycle.Outcome terminal) {
            this.runningTicks = runningTicks;
            this.terminal = terminal;
        }

        ScenarioLifecycle.Outcome tick() {
            this.ticks++;
            return this.ticks <= this.runningTicks ? null : this.terminal;
        }
    }
}
