package com.meet.redgreen.features.fix;

import com.meet.redgreen.features.sandbox.WorkerSession;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FixDispatcherTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyPublishesAfterVerificationAndRenewedAuthorization(boolean authorized) throws Exception {
        var jobs = mock(FixJobs.class);
        var git = mock(FixGit.class);
        var worker = mock(WorkerSession.class);
        var job = new FixJobs.Job(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 17L, "owner/repo", "main", "HEAD", "Failure");
        var builder = mock(ChatClient.Builder.class, RETURNS_DEEP_STUBS);
        var response = builder.build().prompt().system(anyString()).user(anyString()).call();
        when(response.entity(FixLoop.Regression.class)).thenReturn(
                new FixLoop.Regression("tests/Test.java", "test", "Test", "AssertionError"));
        when(response.entity(FixLoop.Patch.class)).thenReturn(new FixLoop.Patch("src/App.java", "fix"));
        var dispatcher = new FixDispatcher(jobs, git, builder, Path.of("unused"));
        var dirs = new ArrayList<Path>();
        when(git.checkout(eq(job), any())).thenAnswer(call -> {
            Path repo = call.getArgument(1);
            dirs.add(repo);
            Files.createDirectory(repo.resolve("src"));
            Files.writeString(repo.resolve("src/App.java"), "old");
            return "abc";
        });
        when(worker.start(eq(job.run()), eq(job.incident()), eq(job.project()), any()))
                .thenReturn(new WorkerSession.Roots("src", "tests", "gradle test --tests {test}", ""));
        var ok = new WorkerSession.Result(0, "OK");
        when(worker.test(anyString(), anyMap())).thenReturn(ok, new WorkerSession.Result(1, "AssertionError"), ok, ok);
        when(jobs.verified(eq(job), any())).thenReturn(authorized);
        var pull = new FixGit.Pull(33);
        when(git.publish(eq(job), any(), any())).thenReturn(pull);
        dispatcher.execute(job, worker);
        verify(jobs).freeze(job, "tests/Test.java");
        verify(jobs).verified(eq(job), any());
        verify(git, times(authorized ? 1 : 0)).publish(eq(job), any(), any());
        verify(jobs).finish(job, authorized ? pull : null, authorized ? null : "publication authorization");
        assertFalse(Files.exists(dirs.getFirst()));
        assertEquals("redgreen/fix-" + job.run(), job.branch());
    }
}
