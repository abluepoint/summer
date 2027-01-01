package com.abluepoint.summer.sample.development;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Path;
import java.util.*;

import static com.abluepoint.summer.sample.development.AgentRuntime.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CodexConversationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID THREAD = UUID.randomUUID();
    private static final UUID TURN = UUID.randomUUID();
    private static final String TASK = """
            <codex_delegation>
              <source_thread_id>parent-private-id</source_thread_id>
              <input>核对资产台账
            并回报进度</input>
            </codex_delegation>
            """;
    private static final String FEEDBACK = """
            <send_user_message_question_reply>
            [{"questionItemId":"not-for-display","question":"检查哪一项？","answer":"先检查接口"}]
            </send_user_message_question_reply>
            """;
    private static final Map<String,Object> DOT = Map.of("type","functionCallOutput","name","send_message_to_thread",
            "namespace","codex_app","kind","delegation","id","d1","output",TASK);
    private static final Map<String,Object> ANSWER = Map.of("type","agentMessage","id","a","phase","final_answer","text","已完成");
    private static Map<String,Object> user(String id, String value) {
        return Map.of("type","userMessage","id",id,"content",List.of(Map.of("type","text","text",value)));
    }
    private static Map<String,Object> message(String id, String value) {
        return Map.of("type","agentMessage","phase","commentary","id",id,"text",value);
    }
    private static Map<String,Object> command(int index) {
        return Map.of("type","commandExecution","id","command-"+index,"command","secret-argument","status","completed");
    }

    @Test void delegatedTaskAndResponsesAreVisibleInOrderWithoutProtocolOrPrivateFields() {
        var more = new HashMap<>(DOT);
        more.put("isSteer",true);
        more.put("id","d2");
        more.put("output",List.of(Map.of("type","input_text","text",TASK.replace("核对资产台账","补充检查"))));
        var ask = Map.of("type","agentMessage","id","q","delivery","async","phase","final_answer",
                "text","","questions",List.of(Map.of("title","检查哪一项？")));
        var reply = Map.of("type","mcpToolCall","id","r","server","codex_app","tool","send_message_to_thread",
                "status","completed","arguments",Map.of("prompt","接口已核对","threadId","parent-private-id"),
                "result", Map.of("private","unrelated"));
        var items = List.of(DOT, message("s","正在核对"), command(1), ask, user("feedback",FEEDBACK),
                more, reply, user("u","继续处理"), message("done","正在收尾"), ANSWER);
        var turn = read(List.of(DOT,ANSWER), items);
        assertThat(turn.prompt()).isEqualTo("核对资产台账\n并回报进度");
        assertThat(turn.text()).isEqualTo("已完成");
        assertThat(turn.steps()).extracting(StepChanged::kind).containsExactly(
                "commentary","command","question","feedback","dot","dotReply","feedback","commentary");
        assertThat(turn.steps()).extracting(StepChanged::label).contains("先检查接口","检查哪一项？","接口已核对","继续处理");
        assertThat(JSON.writeValueAsString(turn)).contains("\"promptSource\":\"dot\"")
                .doesNotContain("secret-argument","not-for-display","parent-private-id","unrelated","<codex_delegation>");
    }

    @Test void ordinarySteersStayBetweenStepsAndLongToolRunsCannotEvictThem() {
        var start = user("i","开始");
        var feedback = user("f","换个方向");
        var items = new ArrayList<Object>();
        items.add(start);
        items.add(message("first","开始处理"));
        items.add(feedback);
        for (int i=0;i<230;i++) items.add(command(i));
        items.add(message("last","已按反馈调整"));
        items.add(ANSWER);
        var turn = read(List.of(start,feedback,ANSWER),items);
        assertThat(turn.prompt()).isEqualTo("开始");
        assertThat(turn.steps()).hasSize(CodexSteps.LIMIT);
        assertThat(turn.steps()).extracting(StepChanged::stepId).startsWith("first","f").endsWith("command-229","last");
    }

    @Test void earlierVisibleAnswersStayBeforeTheFeedbackThatFollowedThem() {
        var prompt = user("p","检查服务");
        var earlier = Map.of("type","agentMessage","phase","final_answer","id","answer-1","text","已检查服务");
        var steer = user("update","补充接口检查");
        var all = List.of(prompt,earlier,steer,message("progress","正在补充"),ANSWER);
        for (var summary : List.of(List.of(prompt,ANSWER),all)) {
            var turn = read(summary,all);
            assertThat(turn.text()).isEqualTo("已完成");
            assertThat(turn.steps()).extracting(StepChanged::label).containsExactly(
                    "已检查服务","补充接口检查","正在补充");
        }
        assertThat(CodexDesktopPrompt.previewTitle(TASK)).isEqualTo("核对资产台账");
        assertThat(CodexDesktopPrompt.previewTitle(FEEDBACK)).isEqualTo("先检查接口");
        assertThat(CodexDesktopPrompt.previewTitle(TASK.substring(0, 60))).doesNotContain("parent-private-id","<");
    }

    @Test void neverPromoteOrdinaryToolOutputOrHiddenAgentContent() {
        var bad = new HashMap<>(DOT);
        bad.put("kind","toolResult");
        var redacted = Map.of("type","agentMessage","id","hidden","text","restricted",
                "moderation",Map.of("display",Map.of("mode","hide")));
        var async = Map.of("type","agentMessage","id","news","phase","final_answer","delivery","async","text","进度通知");
        var privatePhase = Map.of("type","agentMessage","id","other","phase","internal","text","not public");
        var turn = read(List.of(bad,redacted,async,privatePhase),List.of(bad,redacted,async,privatePhase,
                Map.of("type","reasoning","id","internal","content",List.of("hidden"))));
        assertThat(turn.prompt()).isEmpty();
        assertThat(turn.text()).isEmpty();
        assertThat(turn.steps()).extracting(StepChanged::label).containsExactly("进度通知");
    }

    @Test void outboundMessagesRequireTheCodexToolAndSuccessfulDelivery() {
        var send = new HashMap<String,Object>(Map.of("type","dynamicToolCall","id","reply","status","completed",
                "tool","mcp__codex_app__send_message_to_thread","success",true,
                "arguments",Map.of("prompt","子会话回复","threadId","hidden")));
        assertThat(CodexMessages.step(JSON.valueToTree(send), false)).isEqualTo(
                new StepChanged("reply","dotReply","子会话回复",StepState.SUCCEEDED));
        send.put("success", false);
        assertThat(CodexMessages.step(JSON.valueToTree(send), false)).isNull();
        send.put("success", true);
        send.put("tool", "create_thread");
        send.put("namespace", "codex_app");
        assertThat(CodexMessages.step(JSON.valueToTree(send), false).kind()).isEqualTo("dotTask");
        send.put("tool", "send_message_to_thread");
        send.put("namespace", "other");
        assertThat(CodexMessages.step(JSON.valueToTree(send), false)).isNull();
        send.put("namespace","codex_app");
        send.put("result", Map.of("isError",true));
        assertThat(CodexMessages.step(JSON.valueToTree(send), false)).isNull();
    }

    @Test void runningOperationsKeepTheirFirstPositionAndRecentToolsSurviveLongNarration() {
        var steps = new LinkedHashMap<String,StepChanged>();
        CodexSteps.remember(steps,new StepChanged("cmd","command","运行命令",StepState.RUNNING));
        CodexSteps.remember(steps,new StepChanged("reply","feedback","继续",StepState.SUCCEEDED));
        CodexSteps.remember(steps,new StepChanged("cmd","command","运行命令",StepState.SUCCEEDED));
        assertThat(steps.keySet()).containsExactly("cmd","reply");
        for (int i=0;i<140;i++)
            CodexSteps.remember(steps,new StepChanged("note-"+i,"commentary","进度",StepState.SUCCEEDED));
        CodexSteps.remember(steps,new StepChanged("recent","search","搜索文件",StepState.RUNNING));
        assertThat(steps).hasSize(CodexSteps.LIMIT);
        assertThat(steps.keySet()).startsWith("reply").endsWith("note-139","recent");
    }

    @Test void readsOnlyTheSelectedCommandOutputAcrossPages() {
        var prompt = user("p", "测试");
        var items = new ArrayList<Object>();
        items.add(prompt);
        for (int i = 0; i < 6; i++) items.add(command(i));
        items.add(Map.of("type","commandExecution","id","run","command","printf 'hello'\nTOKEN=hidden-value",
                "status","completed","exitCode",0,"aggregatedOutput","hello\nAuthorization: Bearer hidden-value"));
        items.add(Map.of("type","commandExecution","id","hidden","command","hidden-command",
                "moderation",Map.of("display",Map.of("mode","hide"))));
        var history = history(List.of(prompt, ANSWER), items);
        var detail = history.read(THREAD, null, TURN);
        assertThat(JSON.writeValueAsString(detail)).doesNotContain("hello","secret-argument","hidden-value","hidden-command");
        var previews = detail.withCommands(TURN, null).commands();
        assertThat(previews).hasSize(7);
        assertThat(previews.get("run").command()).contains("printf").doesNotContain("hidden-value");
        assertThat(previews.get("run").output()).isNull();
        var selected = history.read(THREAD, null, TURN, "run").withCommands(TURN, "run");
        assertThat(selected.commands()).containsOnlyKeys("run");
        assertThat(selected.commands().get("run").output()).startsWith("hello\n").doesNotContain("hidden-value");
        assertThat(JSON.writeValueAsString(selected)).doesNotContain("secret-argument","hidden-command","hidden-value");
        assertThatThrownBy(() -> detail.withCommands(UUID.randomUUID(), "run"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(() -> detail.withCommands(TURN, "hidden"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test void liveFailureRetainsOutputWithoutIncludingItInPushes() {
        var event = CodexSteps.from(JSON.valueToTree(Map.of("type","commandExecution","id","failed",
                "command","cat missing","aggregatedOutput","\033[31mfile not found\033[0m", "exitCode",2,
                "status","completed")), false);
        assertThat(event.state()).isEqualTo(StepState.FAILED);
        assertThat(event.shell()).isEqualTo(new ShellCommand("cat missing","file not found",2));
        assertThat(JSON.writeValueAsString(event)).doesNotContain("cat missing","file not found");
        assertThat(event.toString()).doesNotContain("cat missing","file not found");
    }

    private static AgentExecutionSessions.Turn read(List<?> summary, List<?> details) {
        return history(summary, details).read(THREAD,null,TURN).turns().getFirst();
    }

    private static CodexDesktopHistory history(List<?> summary, List<?> details) {
        var thread = Map.of("id",THREAD.toString(),"originator","Codex Desktop","cwd","/project","updatedAt",100);
        return new CodexDesktopHistory(Path.of("/project"), Path.of("/project"), (receive, fault) -> {
            var transport = mock(CodexConnection.class);
            when(transport.send(any(),isNull())).thenAnswer(invocation -> {
                JsonNode request = JSON.valueToTree(invocation.getArgument(0));
                var params = request.path("params");
                var method = request.path("method").asString();
                if ("initialized".equals(method)) return true;
                var result = switch(method) {
                    case "initialize" -> Map.of();
                    case "thread/list" -> Map.of("data",List.of(thread));
                    case "thread/read" -> Map.of("thread",thread);
                    case "thread/turns/list" -> Map.of("data",List.of(Map.of("id",TURN,"items",summary,"status","completed")));
                    case "thread/items/list" -> {
                        if (params.path("cursor").isObject()) {
                            assertThat(params.path("cursor").path("itemId").asString()).isEqualTo("command-5");
                            assertThat(params.path("limit").asInt()).isOne();
                            assertThat(params.path("deferOutput").path("commandExecution").asBoolean(false)).isFalse();
                            yield Map.of("data", List.of(Map.of("turnId",TURN,"item",details.get(7))));
                        }
                        int offset=params.path("cursor").asInt(0);
                        int end=Math.min(offset+7,details.size());
                        var page = new LinkedHashMap<String,Object>();
                        if (end<details.size()) page.put("nextCursor",Integer.toString(end));
                        var items = "desc".equals(params.path("sortDirection").asString()) ? details.reversed() : details;
                        page.put("data",items.subList(offset,end).stream().map(item -> {
                            var node = JSON.valueToTree(item);
                            if (node.has("aggregatedOutput")) {
                                ((tools.jackson.databind.node.ObjectNode)node).remove("aggregatedOutput");
                                return Map.of("turnId",TURN,"item",node,"outputDeferred",true);
                            }
                            return Map.of("turnId",TURN,"item",item);
                        }).toList());
                        yield page;
                    }
                    default -> throw new AssertionError(method);
                };
                receive.accept(JSON.valueToTree(Map.of("id",request.path("id").asInt(),"result",result)));
                return true;
            });
            return transport;
        });
    }
}
