package com.openmc.minecraftwrapper.service;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.openmc.minecraftwrapper.exception.MessageDeliveryException;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ShutdownService Tests")
class ShutdownServiceTest {

    @Mock
    private MessageService messageService;

    @InjectMocks
    private ShutdownService shutdownService;

    @BeforeEach
    void setUp() {
        // Disable countdown to avoid 30 second test delay
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", false);
    }

    @Test
    @DisplayName("Should execute stop command when countdown disabled")
    void shouldExecuteStopCommandWhenCountdownDisabled() {
        Runnable stopCommand = mock(Runnable.class);

        shutdownService.performGracefulShutdown(stopCommand);

        // Verify stop command is called without messages
        verify(stopCommand, times(1)).run();
        verify(messageService, never()).sendMessage(anyString(), anyString());
    }

    @Test
    @DisplayName("Should send countdown messages when enabled")
    void shouldSendCountdownMessagesWhenEnabled() {
        // Re-enable countdown for this specific test
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        Runnable stopCommand = mock(Runnable.class);

        List<Long> waits = new ArrayList<>();
        ReflectionTestUtils.setField(shutdownService, "sleeper", (ShutdownService.Sleeper) waits::add);

        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, times(1)).sendMessage("Server is shutting down in 30 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 20 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 10 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 5 seconds!", "MINECRAFT");
        verify(stopCommand, times(1)).run();
        assertEquals(List.of(10_000L, 10_000L, 5_000L, 5_000L), waits);
    }

    @Test
    @DisplayName("Should still stop, skip the remaining waits and restore the interrupt flag when a wait is interrupted")
    void shouldStopAndRestoreInterruptFlagWhenSleepIsInterrupted() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        List<Long> waits = new ArrayList<>();
        ReflectionTestUtils.setField(shutdownService, "sleeper", (ShutdownService.Sleeper) millis -> {
            waits.add(millis);
            throw new InterruptedException("test");
        });
        boolean[] flagDuringStop = new boolean[1];
        Runnable stopCommand = mock(Runnable.class);
        doAnswer(inv -> {
            flagDuringStop[0] = Thread.currentThread().isInterrupted();
            return null;
        }).when(stopCommand).run();

        try {
            shutdownService.performGracefulShutdown(stopCommand);

            verify(stopCommand, times(1)).run();
            assertEquals(1, waits.size());
            verify(messageService, times(1)).sendMessage(anyString(), anyString());
            assertFalse(flagDuringStop[0], "stop must run with the flag clear so its wait for the exit works");
            assertTrue(Thread.currentThread().isInterrupted(), "flag restored after the stop");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("Should stop with the interrupt flag clear when the thread was already interrupted")
    void shouldRunStopWithFlagClearWhenAlreadyInterrupted() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        boolean[] flagDuringStop = new boolean[1];
        Runnable stopCommand = () -> flagDuringStop[0] = Thread.currentThread().isInterrupted();

        Thread.currentThread().interrupt();
        try {
            shutdownService.performGracefulShutdown(stopCommand);

            verify(messageService, never()).sendMessage(anyString(), anyString());
            assertFalse(flagDuringStop[0]);
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("Should use the configured countdown length")
    void shouldUseConfiguredCountdownLength() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        ReflectionTestUtils.setField(shutdownService, "countdownSeconds", 15);
        List<Long> waits = new ArrayList<>();
        ReflectionTestUtils.setField(shutdownService, "sleeper", (ShutdownService.Sleeper) waits::add);
        Runnable stopCommand = mock(Runnable.class);

        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, times(1)).sendMessage("Server is shutting down in 15 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 10 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 5 seconds!", "MINECRAFT");
        verify(messageService, times(3)).sendMessage(anyString(), anyString());
        verify(stopCommand, times(1)).run();
        assertEquals(List.of(5_000L, 5_000L, 5_000L), waits);
    }

    @Test
    @DisplayName("Should say \"1 second\" for a one-second countdown")
    void shouldUseSingularForOneSecond() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        ReflectionTestUtils.setField(shutdownService, "countdownSeconds", 1);
        ReflectionTestUtils.setField(shutdownService, "sleeper", (ShutdownService.Sleeper) millis -> { });
        Runnable stopCommand = mock(Runnable.class);

        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, times(1)).sendMessage("Server is shutting down in 1 second!", "MINECRAFT");
        verify(stopCommand, times(1)).run();
    }

    @Test
    @DisplayName("Should list the countdown length, then the standard marks below it")
    void shouldListWarningMarks() {
        assertEquals(List.of(30, 20, 10, 5), ShutdownService.warningMarks(30));
        assertEquals(List.of(45, 30, 20, 10, 5), ShutdownService.warningMarks(45));
        assertEquals(List.of(7, 5), ShutdownService.warningMarks(7));
        assertEquals(List.of(3), ShutdownService.warningMarks(3));
        assertEquals(List.of(600, 30, 20, 10, 5), ShutdownService.warningMarks(600));
    }

    @Test
    @DisplayName("Should skip the countdown when its length is negative")
    void shouldSkipCountdownWhenLengthIsNegative() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        ReflectionTestUtils.setField(shutdownService, "countdownSeconds", -5);
        Runnable stopCommand = mock(Runnable.class);

        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, never()).sendMessage(anyString(), anyString());
        verify(stopCommand, times(1)).run();
    }

    @Test
    @DisplayName("Should skip the countdown when its length is zero")
    void shouldSkipCountdownWhenLengthIsZero() {
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        ReflectionTestUtils.setField(shutdownService, "countdownSeconds", 0);
        Runnable stopCommand = mock(Runnable.class);

        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, never()).sendMessage(anyString(), anyString());
        verify(stopCommand, times(1)).run();
    }

    @Test
    @DisplayName("Should still stop the server when a countdown message cannot be delivered")
    void shouldStopWhenCountdownMessageFails() {
        // Hosted servers have no alert manager: the first warning throws. The stop (and with it the
        // server's own save) must still happen, at once, without the rest of the countdown.
        ReflectionTestUtils.setField(shutdownService, "countdownEnabled", true);
        doThrow(new MessageDeliveryException("no alert manager is configured"))
                .when(messageService).sendMessage(anyString(), anyString());
        Runnable stopCommand = mock(Runnable.class);

        long start = System.nanoTime();
        shutdownService.performGracefulShutdown(stopCommand);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        verify(stopCommand, times(1)).run();
        verify(messageService, times(1)).sendMessage(anyString(), anyString());
        org.junit.jupiter.api.Assertions.assertTrue(elapsedMs < 5_000, "no countdown wait after the failure: " + elapsedMs + " ms");
    }
}
