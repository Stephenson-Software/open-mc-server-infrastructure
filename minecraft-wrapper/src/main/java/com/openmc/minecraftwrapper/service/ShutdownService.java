package com.openmc.minecraftwrapper.service;

import java.util.ArrayList;
import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Service for handling graceful server shutdown with player warnings.
 * Note: This service blocks for {@code shutdown.countdown.seconds} (default 30) during shutdown to warn
 * players. The countdown plus the server's own stop must fit inside the container's grace period
 * (compose {@code stop_grace_period}, helm {@code terminationGracePeriodSeconds}).
 */
@Slf4j
@Service
public class ShutdownService {

    /** Warnings go out at these many seconds before the stop, when they fall inside the countdown. */
    private static final int[] WARNING_MARKS = {30, 20, 10, 5};

    private final MessageService messageService;

    @Value("${shutdown.countdown.enabled:true}")
    private boolean countdownEnabled;

    @Value("${shutdown.countdown.seconds:30}")
    private int countdownSeconds = 30;

    /** Waits the given number of milliseconds; replaced in tests so they need not wait. */
    private Sleeper sleeper = Thread::sleep;

    /** A wait that reports an interrupt, so the countdown can stop waiting and still stop the server. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public ShutdownService(MessageService messageService) {
        this.messageService = messageService;
    }

    /**
     * Performs graceful shutdown with countdown warnings to players.
     * This method blocks for {@code shutdown.countdown.seconds} when the countdown is enabled.
     * @param stopCommand The command to execute after countdown completes
     */
    public void performGracefulShutdown(Runnable stopCommand) {
        log.info("Initiating graceful server shutdown...");

        // Clear any pending interrupt for now: left set, it makes the stop path's wait for the server
        // to exit throw at once, which force-kills the server before it has saved. It is restored below.
        boolean interrupted = Thread.interrupted();
        try {
            if (!interrupted && countdownEnabled && countdownSeconds > 0) {
                // Warn players before shutdown with countdown
                log.info("Warning players of impending shutdown...");
                List<Integer> marks = warningMarks(countdownSeconds);
                for (int i = 0; i < marks.size(); i++) {
                    int remaining = marks.get(i);
                    messageService.sendMessage("Server is shutting down in " + remaining + (remaining == 1 ? " second!" : " seconds!"), "MINECRAFT");
                    int next = i + 1 < marks.size() ? marks.get(i + 1) : 0;
                    sleeper.sleep((remaining - next) * 1000L);
                }
            }
        } catch (InterruptedException e) {
            // Skip the remaining warnings and waits, but never the stop.
            interrupted = true;
            log.warn("Shutdown countdown interrupted, stopping now");
        } catch (RuntimeException e) {
            // The warnings are best effort. A failed one (for example no alert manager configured, as on
            // hosted servers) must never skip the stop below: without it the server is killed unsaved.
            log.warn("Shutdown countdown skipped, stopping now: {}", e.getMessage());
        } finally {
            log.info("Sending stop command to Minecraft server...");
            try {
                stopCommand.run();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        log.info("Server shutdown initiated");
    }

    /** The countdown length first, then each standard mark below it, highest first. */
    static List<Integer> warningMarks(int seconds) {
        List<Integer> marks = new ArrayList<>();
        marks.add(seconds);
        for (int mark : WARNING_MARKS) {
            if (mark < seconds) {
                marks.add(mark);
            }
        }
        return marks;
    }
}
