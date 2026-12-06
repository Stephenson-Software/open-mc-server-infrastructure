package com.openmc.minecraftwrapper.server.adapters;

import com.openmc.minecraftwrapper.server.ports.RunningServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The production console adapters against a real named pipe and real child processes
 * ({@code mkfifo}, {@code sh}, {@code head}, {@code sleep}). Linux only: production is Linux,
 * and the clean-up relies on Linux's non-blocking read-write open of a FIFO.
 *
 * <p>Opening a FIFO blocks until the other end is opened, so a broken keeper or console hangs
 * instead of failing; the separate-thread timeout turns such a hang into a test failure.
 */
@DisplayName("FifoServerLauncher / FifoRunningServer")
@EnabledOnOs(OS.LINUX)
@Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FifoServerLauncherTest {

    /** {@code S_IFMT} / {@code S_IFIFO} from {@code <sys/stat.h>}. */
    private static final int FILE_TYPE_MASK = 0170000;
    private static final int NAMED_PIPE = 0010000;

    @TempDir
    Path dir;

    private RunningServer server;

    @AfterEach
    void cleanUp() throws IOException {
        if (server != null) {
            try (RandomAccessFile ignored = holdPipeOpen()) {
                if (server.isAlive()) {
                    server.destroyForcibly();
                }
                server.release();
            }
        }
    }

    private RunningServer prepare() throws IOException, InterruptedException {
        server = new FifoServerLauncher().prepare(dir.toString());
        return server;
    }

    /**
     * Opening one end of a FIFO blocks in native code, uninterruptibly, until the other end is
     * opened: the keeper's open-for-write waits for a reader (in production, the started server),
     * and {@code start()}'s open-for-read waits for a writer (the keeper). A thread stuck there
     * outlives a test timeout and keeps the test JVM from exiting. A read-write open never blocks
     * on Linux and counts as both ends, so holding one releases any such thread, whenever it gets
     * to its open. Held across {@code release()}, it also lets the keeper of a never-started
     * server get past its open to the interrupted sleep, so {@code release()} does not wait out
     * its 5 s join.
     *
     * @return the open handle, or {@code null} when there is no pipe
     */
    private RandomAccessFile holdPipeOpen() throws IOException {
        Path fifo = dir.resolve("server_input");
        return Files.exists(fifo) ? new RandomAccessFile(fifo.toFile(), "rw") : null;
    }

    private static boolean isNamedPipe(Path path) throws IOException {
        int mode = (Integer) Files.getAttribute(path, "unix:mode");
        return (mode & FILE_TYPE_MASK) == NAMED_PIPE;
    }

    @Test
    void missingServerDirectoryIsRejected() {
        String missing = dir.resolve("no-such-server").toString();

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new FifoServerLauncher().prepare(missing));
        assertEquals("Server directory does not exist: " + missing, e.getMessage());
    }

    @Test
    void aRegularFileIsNotAServerDirectory() throws IOException {
        Path file = Files.writeString(dir.resolve("server.jar"), "not a directory");

        assertThrows(IllegalStateException.class, () -> new FifoServerLauncher().prepare(file.toString()));
    }

    @Test
    void preparesANamedPipeCalledServerInput() throws Exception {
        prepare();

        assertTrue(isNamedPipe(dir.resolve("server_input")));
    }

    @Test
    void replacesAStaleServerInputFile() throws Exception {
        Files.writeString(dir.resolve("server_input"), "left over from a crashed wrapper");

        prepare();

        assertTrue(isNamedPipe(dir.resolve("server_input")));
    }

    @Test
    void preparedServerIsNotAliveUntilStarted() throws Exception {
        assertFalse(prepare().isAlive());
    }

    @Test
    void consoleLinesReachTheProcessStdinOneLineEach() throws Exception {
        RunningServer s = prepare();
        // Relative output path: also proves the process runs in the server directory.
        s.start(List.of("sh", "-c", "head -n 2 > received.txt"));

        s.send("say one");
        s.send("say two");

        assertTrue(s.awaitExit(Duration.ofSeconds(10)), "head should exit after reading two lines");
        assertEquals(List.of("say one", "say two"), Files.readAllLines(dir.resolve("received.txt")));
    }

    @Test
    void awaitExitReturnsTheExitCode() throws Exception {
        RunningServer s = prepare();
        s.start(List.of("sh", "-c", "exit 3"));

        assertEquals(3, s.awaitExit());
        assertFalse(s.isAlive());
    }

    @Test
    void startedServerReportsItsPidAndStartTime() throws Exception {
        Instant before = Instant.now().minusSeconds(5);
        RunningServer s = prepare();
        s.start(List.of("sleep", "30"));

        assertTrue(s.isAlive());
        assertTrue(s.pid() > 0);
        Instant startedAt = s.startedAt().orElseThrow();
        assertFalse(startedAt.isBefore(before), "start time " + startedAt + " is before " + before);
    }

    @Test
    void timedAwaitReportsARunningServerAndDestroyTerminatesIt() throws Exception {
        RunningServer s = prepare();
        s.start(List.of("sleep", "30"));

        assertFalse(s.awaitExit(Duration.ofMillis(200)));

        s.destroy();
        assertEquals(128 + 15, s.awaitExit(), "destroy sends SIGTERM");
        assertFalse(s.isAlive());
    }

    @Test
    void destroyForciblyKillsTheServer() throws Exception {
        RunningServer s = prepare();
        s.start(List.of("sleep", "30"));

        s.destroyForcibly();

        assertEquals(128 + 9, s.awaitExit(), "destroyForcibly sends SIGKILL");
    }

    @Test
    void releaseRemovesThePipeAndCanBeRepeated() throws Exception {
        RunningServer s = prepare();

        try (RandomAccessFile ignored = holdPipeOpen()) {
            s.release();
        }
        assertFalse(Files.exists(dir.resolve("server_input")));

        assertDoesNotThrow(s::release);
    }
}
