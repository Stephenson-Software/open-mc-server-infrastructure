package com.openmc.minecraftwrapper.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.openmc.minecraftwrapper.exception.MessageDeliveryException;
import org.springframework.test.util.ReflectionTestUtils;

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

        // Note: This test will take 30 seconds to run
        shutdownService.performGracefulShutdown(stopCommand);

        verify(messageService, times(1)).sendMessage("Server is shutting down in 30 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 20 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 10 seconds!", "MINECRAFT");
        verify(messageService, times(1)).sendMessage("Server is shutting down in 5 seconds!", "MINECRAFT");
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
