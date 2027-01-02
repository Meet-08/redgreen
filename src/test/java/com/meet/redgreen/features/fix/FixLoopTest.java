package com.meet.redgreen.features.fix;

import com.meet.redgreen.features.sandbox.WorkerSession;
import com.meet.redgreen.features.sandbox.WorkerSession.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FixLoopTest {
    private final UUID runId = UUID.randomUUID();
    @TempDir Path repo;
    private final WorkerSession worker = mock(WorkerSession.class);
    private final FixLoop.Agents agents = mock(FixLoop.Agents.class);
    private final List<FixPhase> phases = new ArrayList<>();
    private final FixPhase.Trace trace = new FixPhase.Trace(runId, (phase, attempt, baseline) -> phases.add(phase));
    private final List<String> frozen = new ArrayList<>();
    private final Result pass = new Result(0, "OK");
    private final Result fail = new Result(1, "Regression FAILED NullPointerException");
    private final String test = "tests/Regression.java";
    private final String source = "src/Service.java";

    @BeforeEach void prepare() throws IOException {
        Files.createDirectory(repo.resolve("src"));
        Files.writeString(repo.resolve(source), "original");
        when(agents.red(anyString())).thenReturn(new FixLoop.Regression(test, "frozen", "Regression", "NullPointerException"));
        when(agents.green(anyString())).thenReturn(new FixLoop.Patch(source, "fixed"));
    }

    private FixLoop.Verified run() throws IOException {
        return FixLoop.run(repo, new Roots("src", "tests", "gradle test --tests {test}", ""),
                "Service.java", worker, agents, frozen::add, trace);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logsOutcomesWithRunIdWithoutRepositoryContent(CapturedOutput output) throws IOException {
        var rejected = new Result(1, "FAILED unrelated private-diagnostics");
        when(worker.test(anyString(), anyMap())).thenReturn(pass, rejected, fail, fail, pass, fail, pass, pass);
        run();
        String log = output.getAll();
        for (String event : List.of("BASELINE attempt=1 state=passed exit=0", "RED attempt=1 state=staged",
                "REPRODUCE attempt=1 state=not_reproduced exit=1", "REPRODUCE attempt=2 state=reproduced exit=1",
                "FREEZE_TEST state=completed", "GREEN attempt=1 state=staged", "REGRESSION attempt=1 state=failed exit=1",
                "SUITE attempt=2 state=failed exit=1", "SUITE attempt=3 state=passed exit=0")) {
            assertTrue(log.contains("run=" + runId + " step=" + event), event);
        }
        for (String withheld : List.of("private-diagnostics", "NullPointerException", source, test, "original", "frozen")) {
            assertFalse(log.contains(withheld));
        }
    }

    @Test void bothAgentsSeeExactSourceIncludingLongLinesAndTrailingWhitespace() throws IOException {
        String original = "class Service {\r\n\t// " + "a".repeat(1500) + " end  \r\n}\r\n";
        Files.writeString(repo.resolve(source), original);
        when(worker.test(anyString(), anyMap())).thenReturn(pass, fail, pass, pass);
        run();
        verify(agents).red(contains(original));
        verify(agents).green(contains(original));
    }

    @Test void excludesEntireFilesWithLateCredentialsOrOverBudget() throws IOException {
        Files.writeString(repo.resolve(source), "x".repeat(1400) + " pwd = sensitive");
        Files.writeString(repo.resolve("src/Large.java"), "y".repeat(60001));
        when(worker.test(anyString(), anyMap())).thenReturn(pass);
        assertThrows(IOException.class, this::run);
        assertEquals(FixFailure.NO_SOURCE, trace.failure());
        verifyNoInteractions(agents);
    }

    @Test void retriesBothLoopsAndRestoresOriginalOnEveryRejectedPatch() throws IOException {
        var outcomes = new ArrayDeque<>(List.of(pass, pass, fail, fail, pass, fail, pass, pass));
        when(worker.test(anyString(), anyMap())).thenAnswer(invocation -> {
            Map<String, Path> changes = invocation.getArgument(1);
            if (!changes.isEmpty()) assertEquals("frozen", Files.readString(changes.get(test)));
            return outcomes.remove();
        });
        when(agents.green(anyString())).thenAnswer(invocation -> {
            assertEquals("original", Files.readString(repo.resolve(source)));
            return new FixLoop.Patch(source, "fixed");
        });
        assertEquals(source, run().source());
        assertEquals(List.of(test), frozen);
        assertEquals("fixed", Files.readString(repo.resolve(source)));
        assertTrue(outcomes.isEmpty());
        assertEquals(List.of(FixPhase.BASELINE, FixPhase.RED, FixPhase.REPRODUCE, FixPhase.RED, FixPhase.REPRODUCE,
                FixPhase.GREEN, FixPhase.REGRESSION, FixPhase.GREEN, FixPhase.REGRESSION, FixPhase.SUITE,
                FixPhase.GREEN, FixPhase.REGRESSION, FixPhase.SUITE), phases);
        verify(agents, times(2)).red(anyString());
        verify(agents, times(3)).green(anyString());
        verify(worker, times(3)).test(eq(""), anyMap());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "FAILED WrongException", "cannot find symbol NullPointerException", "no tests found NullPointerException"})
    void unrelatedFailuresNeverReachGreen(String output) throws IOException {
        when(worker.test(anyString(), anyMap())).thenReturn(pass, new Result(1, output));
        assertThrows(IOException.class, this::run);
        assertEquals(FixFailure.NOT_REPRODUCED, trace.failure());
        assertFalse(Files.exists(repo.resolve(test)));
        verify(agents, times(3)).red(anyString());
        verify(agents, never()).green(anyString());
    }

    @Test void baselineFailureDoesNotExcuseFailingSuite() throws IOException {
        when(worker.test(anyString(), anyMap())).thenReturn(fail, fail, pass, fail, pass, fail, pass, fail);
        assertThrows(IOException.class, this::run);
        assertEquals(FixFailure.SUITE_FAILED, trace.failure());
        assertEquals("original", Files.readString(repo.resolve(source)));
        assertEquals(List.of(test), frozen);
    }

    @Test void greenCannotEditFrozenTestOrWorkflows() throws IOException {
        when(worker.test(anyString(), anyMap())).thenReturn(pass, fail);
        when(agents.green(anyString())).thenReturn(new FixLoop.Patch(test, "bypass"),
                new FixLoop.Patch(".github/workflows/build.yml", "bad"), new FixLoop.Patch("../outside.java", "bad"));
        assertThrows(IOException.class, this::run);
        assertEquals(FixFailure.GREEN_REJECTED, trace.failure());
        assertEquals("frozen", Files.readString(repo.resolve(test)));
        verify(worker, times(2)).test(anyString(), anyMap());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../test.py", ".github/workflows/check.java", "/tmp/a.py", "src/../a.py",
            ".env", ".git/config", "foo.pem", "gradlew", "tests\\..\\a.py"})
    void rejectsUnsafeEdits(String path) {
        assertFalse(FixLoop.eligible(path, "."));
    }

    @Test void acceptsRustTestFailureExitCode101() throws IOException {
        var cargoFail = new Result(101, "test regression ... FAILED NullPointerException");
        when(worker.test(anyString(), anyMap())).thenReturn(pass, cargoFail, pass, pass);
        assertEquals(source, run().source());
        assertEquals(List.of(test), frozen);
    }

    @Test void failingRegressionSkipsSuiteAndStopsAfterThreeAttempts() throws IOException {
        when(worker.test(anyString(), anyMap())).thenReturn(pass, fail);
        assertThrows(IOException.class, this::run);
        assertEquals(FixFailure.REGRESSION_FAILED, trace.failure());
        verify(worker).test(eq(""), anyMap());
        verify(agents, times(3)).green(anyString());
    }
}
