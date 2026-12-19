package com.youthxin.placefree.clienttest;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Once-only lifecycle for the real-client placement scenario, shared by the client and visual
 * smoke modes. The scenario is created lazily on the first tick and never rebuilt: once it
 * reports a terminal outcome (pass or fail), the decision is latched and every later tick
 * returns it without creating or ticking the scenario again, so continued client ticks after
 * success or failure cannot restart the scenario.
 *
 * @param <S> scenario type; generic so this class carries no Minecraft dependency
 */
public final class ScenarioLifecycle<S> {
    public enum Mode {
        CLIENT,
        VISUAL
    }

    /** What the smoke should do after a tick; terminal steps repeat unchanged once latched. */
    public enum Step {
        RUNNING,
        CLIENT_COMPLETE,
        CLIENT_ABORT,
        VISUAL_CONTINUE
    }

    /** Terminal scenario outcome; a null return from the ticker means "still running". */
    public record Outcome(boolean passed, String failureReason) {}

    private final Mode mode;
    private final Supplier<S> factory;
    private final Function<S, Outcome> ticker;
    private S scenario;
    private boolean done;
    private Outcome outcome;
    private Step terminalStep;

    public ScenarioLifecycle(Mode mode, Supplier<S> factory, Function<S, Outcome> ticker) {
        this.mode = mode;
        this.factory = factory;
        this.ticker = ticker;
    }

    /**
     * Ticks the scenario until it finishes, then returns the latched terminal step forever.
     * The factory runs exactly once, on the first tick.
     */
    public Step tick() {
        if (this.done) {
            return this.terminalStep;
        }
        if (this.scenario == null) {
            this.scenario = this.factory.get();
        }
        Outcome result = this.ticker.apply(this.scenario);
        if (result == null) {
            return Step.RUNNING;
        }
        this.done = true;
        this.outcome = result;
        // Release the scenario only behind the completion latch; without the latch a null
        // instance would be rebuilt and re-run on every later tick.
        this.scenario = null;
        this.terminalStep = this.mode == Mode.CLIENT
                ? (result.passed() ? Step.CLIENT_COMPLETE : Step.CLIENT_ABORT)
                : Step.VISUAL_CONTINUE;
        return this.terminalStep;
    }

    /** The latched terminal outcome, or null while the scenario has not finished. */
    public Outcome outcome() {
        return this.outcome;
    }
}
