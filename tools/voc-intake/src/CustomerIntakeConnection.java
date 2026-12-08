import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Dedicated stdio server, reused transport but a fresh ephemeral thread for every analysis. */
final class CustomerIntakeConnection implements ResolutionAgent.Model, AutoCloseable {
    private final Path root;
    private final String prompt;
    private Process process;
    private BufferedWriter writer;
    private BlockingQueue<JsonObject> events;
    private JsonObject threadConfig;
    private final Deque<JsonObject> notifications=new ArrayDeque<>();
    private long sequence;
    private long deadline;
    private int generation;
    private boolean closed;
    private final int timeoutSeconds;
    CustomerIntakeConnection(Path root,String prompt) {this(root,prompt,30);}
    CustomerIntakeConnection(Path root,String prompt,int timeoutSeconds) {
        VocIntake.require(timeoutSeconds>=30&&timeoutSeconds<=90,"AI 응답 대기 시간은 30~90초 범위여야 합니다");
        this.root=root;this.prompt=prompt;this.timeoutSeconds=timeoutSeconds;
    }
    private static JsonObject obj(String... fields) {return ResolutionWorkflow.json(fields);}
    private static String str(JsonObject obj,String key) {return obj.has(key)&&!obj.get(key).isJsonNull()?obj.get(key).getAsString():"";}
    private void send(JsonObject message) throws IOException {writer.write(message.toString());writer.newLine();writer.flush();}
    private JsonObject next() throws Exception {
        long remaining=deadline-System.nanoTime();
        JsonObject message=remaining<=0?null:events.poll(remaining,TimeUnit.NANOSECONDS);
        if(message==null)throw new IOException("접수 AI 응답 시간 초과");
        if(message.has("connection_closed"))throw new IOException("접수 AI 연결 종료");
        if(message.has("method") && message.has("id")) {
            var denied=new JsonObject();denied.add("id",message.get("id"));
            var error=obj("message","Intake tool calls and approvals are disabled");error.addProperty("code",-32601);denied.add("error",error);send(denied);
            throw new IOException("접수 AI 도구 요청 차단");
        }
        return message;
    }
    private JsonObject request(String method,JsonObject params) throws Exception {
        long id=++sequence;var req=obj("method",method);req.addProperty("id",id);req.add("params",params);send(req);
        while(true) {
            var response=next();
            if(response.has("id") && response.get("id").getAsLong()==id) {
                if(response.has("error"))throw new IOException("접수 AI 연결 요청 실패: "+method);
                return response.getAsJsonObject("result");
            }
            if(response.has("method"))notifications.addLast(response);
        }
    }
    private void connect() throws Exception {
        if(process!=null && process.isAlive())return;
        Files.createDirectories(root);VocInboxRunner.noLinks(root);
        var command=new ArrayList<>(List.of("codex","--no-daemon","app-server","--stdio",
            "-c","forced_login_method=\"chatgpt\"","-c","model_provider=\"openai\"",
            "-c","web_search=\"disabled\"","-c","project_doc_max_bytes=0","-c","approval_policy=\"never\""));
        for(String feature:List.of("shell_tool","unified_exec","apps","plugins","hooks","multi_agent","memories","image_generation","view_image"))command.addAll(List.of("--disable",feature));
        var builder=new ProcessBuilder(command).directory(root.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        for(String key:List.of("PATH","HOME","CODEX_HOME","TMPDIR","LANG","LC_ALL"))if(System.getenv(key)!=null)builder.environment().put(key,System.getenv(key));
        process=builder.start();generation++;
        writer=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8));
        var queue=new LinkedBlockingQueue<JsonObject>(4096);events=queue;
        Process current=process;
        Thread.ofPlatform().daemon().name("intake-ai-reader").start(()->{
            try(var reader=new BufferedReader(new InputStreamReader(current.getInputStream(),StandardCharsets.UTF_8))) {
                String line;while((line=reader.readLine())!=null) {
                    if(line.length()>VocIntake.MODEL_OUTPUT_LIMIT || !queue.offer(VocIntake.parseObject(line)))break;
                }
            }catch(Exception ignored) { /* sanitized connection error below */ }
            queue.offer(obj("connection_closed","true"));
        });
        var init=new JsonObject();init.add("clientInfo",obj("name","voc_customer_intake","version","1.0"));
        var capabilities=new JsonObject();capabilities.addProperty("experimentalApi",true);init.add("capabilities",capabilities);
        request("initialize",init);send(obj("method","initialized"));
        var read=new JsonObject();read.addProperty("includeLayers",false);
        JsonObject config=request("config/read",read).getAsJsonObject("config");
        threadConfig=new JsonObject();
        // Config maps merge; an empty mcp_servers object does NOT disable existing servers.
        if(config.has("mcp_servers"))for(String name:config.getAsJsonObject("mcp_servers").keySet())threadConfig.addProperty("mcp_servers."+name+".enabled",false);
        threadConfig.addProperty("web_search","disabled");threadConfig.addProperty("project_doc_max_bytes",0);
        threadConfig.addProperty("model_reasoning_effort","low");
    }
    @Override public synchronized JsonObject decide(JsonObject input) throws Exception {
        if(closed)throw new IOException("접수 AI 연결이 닫혔습니다");
        long start=System.nanoTime();deadline=start+TimeUnit.SECONDS.toNanos(timeoutSeconds);
        Files.createDirectories(root.resolve("model-runs"));
        Path run=Files.createTempDirectory(root.resolve("model-runs"),"turn-");
        VocIntake.writeNew(run.resolve("request.txt"),prompt+"\n"+input);
        boolean success=false;String thread="";
        try {
            connect();
            var params=obj("model",ResolutionAgent.MODEL,"modelProvider","openai","cwd",root.toAbsolutePath().toString(),
                "approvalPolicy","never","sandbox","read-only","baseInstructions",prompt,"developerInstructions","");
            params.addProperty("ephemeral",true);params.add("config",threadConfig.deepCopy());params.add("dynamicTools",new JsonArray());
            thread=str(request("thread/start",params).getAsJsonObject("thread"),"id");
            var turn=obj("threadId",thread,"model",ResolutionAgent.MODEL,"effort","low","summary","none");
            var entries=new JsonArray();entries.add(obj("type","text","text",input.toString()));turn.add("input",entries);
            var started=request("turn/start",turn);String turnId=str(started.getAsJsonObject("turn"),"id");
            String answer=null;
            while(true) {
                var event=notifications.isEmpty()?next():notifications.removeFirst();String method=str(event,"method");
                if(!event.has("params"))continue;
                var data=event.getAsJsonObject("params");
                if(!thread.equals(str(data,"threadId")))continue;
                if(method.equals("item/started") || method.equals("item/completed")) {
                    var item=data.getAsJsonObject("item");String type=str(item,"type");
                    VocIntake.require(Set.of("userMessage","agentMessage","reasoning").contains(type),"접수 모델 도구 사용은 허용되지 않습니다");
                    if(method.equals("item/completed")&&type.equals("agentMessage")) {
                        VocIntake.require(answer==null,"복수 접수 AI 답변");answer=str(item,"text").strip();
                    }
                }
                if(method.equals("turn/completed")) {
                    var completed=data.getAsJsonObject("turn");
                    VocIntake.require(turnId.equals(str(completed,"id"))&&str(completed,"status").equals("completed")&&answer!=null,"접수 AI 완료 확인 실패");
                    if(answer.startsWith("```json\n")&&answer.endsWith("```"))answer=answer.substring(8,answer.length()-3).strip();
                    JsonObject result=VocIntake.parseObject(answer);success=true;
                    VocIntake.writeNew(run.resolve("response.json"),result.toString());return result;
                }
            }
        }finally {
            if(success && !thread.isEmpty()) {
                try {request("thread/unsubscribe",obj("threadId",thread));}catch(Exception ignored){disconnect();}
            }else disconnect();
            var receipt=obj("provider","openai","model",ResolutionAgent.MODEL,"effort","low","transport","CODEX_APP_SERVER_CHATGPT",
                "at",Instant.now().toString(),"input_fingerprint",VocInboxRunner.digest(input));
            receipt.addProperty("duration_ms",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));receipt.addProperty("success",success);receipt.addProperty("connection_generation",generation);
            WorkLifecycle.persist(run.resolve("call-receipt.json"),receipt);
        }
    }
    private void disconnect() {
        notifications.clear();
        if(process!=null){process.descendants().forEach(ProcessHandle::destroy);process.destroy();if(process.isAlive())process.destroyForcibly();process=null;}
    }
    @Override public synchronized void close() {closed=true;disconnect();}
}
