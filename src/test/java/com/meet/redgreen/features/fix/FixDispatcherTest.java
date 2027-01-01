package com.meet.redgreen.features.fix;

import com.meet.redgreen.features.sandbox.WorkerSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FixDispatcherTest {
    private ChatResponse tool(String name, String arguments) {
        var call = new AssistantMessage.ToolCall("id", "function", name, arguments);
        var message = AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    @Test void toolsAllowOnlyOneFilePerTurn() {
        var red = new FixAgents.RedTool();
        var green = new FixAgents.GreenTool();
        assertEquals("Staged for validation", red.stageRegression("one", "content", "selector", "failure"));
        assertEquals("Already staged", red.stageRegression("two", "content", "other", "failure"));
        assertEquals("Staged for validation", green.stageSource("one", "content"));
        assertEquals("Already staged", green.stageSource("two", "content"));
    }

    @Test void invokesSourceToolInOneModelCall() {
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenReturn(tool("stageSource", """
                {"path":"src/App.java","content":"fix"}
                """));
        assertEquals(new FixLoop.Patch("src/App.java", "fix"), new FixAgents(ChatClient.create(model)).green("incident"));
        verify(model).call(any(Prompt.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void recordsWorkerDisconnectOrTimeoutWithoutPublishing(boolean expired) throws Exception {
        var jobs = mock(FixJobs.class);
        var git = mock(FixGit.class);
        var worker = mock(WorkerSession.class);
        var job = new FixJobs.Job(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 17L, "owner/repo", "main", "HEAD", "Failure");
        var dispatcher = new FixDispatcher(jobs, git, mock(ChatClient.Builder.class), Path.of("unused"));
        when(worker.start(any(), any(), any(), any())).thenReturn(new WorkerSession.Roots("src", "tests", "", ""));
        when(worker.test(eq(""), anyMap())).thenThrow(new java.io.EOFException("private diagnostics"));
        when(worker.deadlineReached()).thenReturn(expired);
        dispatcher.execute(job, worker);
        verify(jobs).progress(job, FixPhase.BASELINE, null, null);
        verify(jobs).finish(job, null, expired ? FixFailure.TIMEOUT : FixFailure.WORKER);
        verify(git, never()).publish(any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyPublishesAfterVerificationAndRenewedAuthorization(boolean authorized) throws Exception {
        var jobs = mock(FixJobs.class);
        var git = mock(FixGit.class);
        var worker = mock(WorkerSession.class);
        var job = new FixJobs.Job(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 17L, "owner/repo", "main", "HEAD", "Failure");
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenReturn(
                tool("stageRegression", """
                        {"path":"tests/Test.java","content":"test","selector":"Test","expectedFailure":"AssertionError"}
                        """),
                tool("stageSource", """
                        {"path":"src/App.java","content":"fix"}
                        """));
        var builder = ChatClient.builder(model);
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
        verify(jobs).finish(job, authorized ? pull : null, authorized ? null : FixFailure.AUTHORIZATION);
        assertFalse(Files.exists(dirs.getFirst()));
        assertEquals("redgreen/fix-" + job.run(), job.branch());
    }
}
