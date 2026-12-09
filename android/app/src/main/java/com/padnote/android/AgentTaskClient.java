package com.padnote.android;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Polling task adapters for direct Hermes and PadNote Bridge v1. */
final class AgentTaskClient {
    interface Factory { AgentTaskClient create(); }
    static final class HttpStatusException extends IllegalStateException {
        final int status;
        HttpStatusException(int status, String message) { super(message); this.status=status; }
    }
    static final class Submission {
        final String remoteTaskId;
        final AgentTaskStore.Status status;
        final String conversationId, parentTaskId;
        final List<AgentTaskStore.Artifact> artifacts;
        final AgentDelivery.Summary delivery;
        final RemoteStatus acceptedStatus;
        Submission(String remoteTaskId, AgentTaskStore.Status status, String conversationId,
                   String parentTaskId) {
            this(remoteTaskId,status,conversationId,parentTaskId,Collections.emptyList(),null);
        }
        Submission(String remoteTaskId, AgentTaskStore.Status status, String conversationId,
                   String parentTaskId,List<AgentTaskStore.Artifact> artifacts,
                   AgentDelivery.Summary delivery) {
            this(remoteTaskId,status,conversationId,parentTaskId,artifacts,delivery,null);
        }
        Submission(String remoteTaskId, AgentTaskStore.Status status, String conversationId,
                   String parentTaskId,List<AgentTaskStore.Artifact> artifacts,
                   AgentDelivery.Summary delivery,RemoteStatus acceptedStatus) {
            this.remoteTaskId = remoteTaskId; this.status = status;
            this.conversationId=conversationId;this.parentTaskId=parentTaskId;
            this.artifacts=Collections.unmodifiableList(new ArrayList<>(artifacts));
            this.delivery=delivery;
            this.acceptedStatus=acceptedStatus;
        }
    }

    static final class RemoteStatus {
        final AgentTaskStore.Status status;
        final String output, error, approvalId, approvalTitle, approvalDescription;
        final String conversationId, parentTaskId, followupReason;
        final String stopDelivery;
        final boolean followupAvailable;
        final List<AgentTaskStore.Artifact> artifacts;
        final AgentDelivery.Summary delivery;
        RemoteStatus(AgentTaskStore.Status status, String output, String error,
                     String approvalId, String approvalTitle, String approvalDescription,
                     List<AgentTaskStore.Artifact> artifacts) {
            this(status,output,error,approvalId,approvalTitle,approvalDescription,artifacts,
                    "","",false,"","");
        }
        RemoteStatus(AgentTaskStore.Status status, String output, String error,
                     String approvalId, String approvalTitle, String approvalDescription,
                     List<AgentTaskStore.Artifact> artifacts, String conversationId,
                     String parentTaskId, boolean followupAvailable, String followupReason) {
            this(status,output,error,approvalId,approvalTitle,approvalDescription,artifacts,
                    conversationId,parentTaskId,followupAvailable,followupReason,"");
        }
        RemoteStatus(AgentTaskStore.Status status, String output, String error,
                     String approvalId, String approvalTitle, String approvalDescription,
                     List<AgentTaskStore.Artifact> artifacts, String conversationId,
                     String parentTaskId, boolean followupAvailable, String followupReason,
                     String stopDelivery) {
            this.status=status;this.output=output;this.error=error;this.approvalId=approvalId;
            this.approvalTitle=approvalTitle;this.approvalDescription=approvalDescription;
            this.conversationId=conversationId;this.parentTaskId=parentTaskId;
            this.followupAvailable=followupAvailable;this.followupReason=followupReason;
            this.stopDelivery=stopDelivery;
            this.artifacts=Collections.unmodifiableList(new ArrayList<>(artifacts));
            this.delivery=null;
        }

        RemoteStatus(AgentTaskStore.Status status, String output, String error,
                     String approvalId, String approvalTitle, String approvalDescription,
                     List<AgentTaskStore.Artifact> artifacts, String conversationId,
                     String parentTaskId, boolean followupAvailable, String followupReason,
                     String stopDelivery, AgentDelivery.Summary delivery) {
            this.status=status;this.output=output;this.error=error;this.approvalId=approvalId;
            this.approvalTitle=approvalTitle;this.approvalDescription=approvalDescription;
            this.conversationId=conversationId;this.parentTaskId=parentTaskId;
            this.followupAvailable=followupAvailable;this.followupReason=followupReason;
            this.stopDelivery=stopDelivery;
            this.artifacts=Collections.unmodifiableList(new ArrayList<>(artifacts));
            this.delivery=delivery;
        }
    }

    private static final int MAX_JSON = 2 * 1024 * 1024;
    private final AgentHttpTransport http;
    AgentTaskClient() { this(AgentHttpTransport.production()); }
    AgentTaskClient(AgentHttpTransport http) { this.http=http; }

    Submission submit(AgentTaskStore.Task task, AgentConnectionStore.Config connection)
            throws Exception {
        return submit(task,connection,null);
    }

    Submission submit(AgentTaskStore.Task task, AgentConnectionStore.Config connection,
                      AgentHttpTransport.Progress progress) throws Exception {
        requireIdentity(task,connection);
        String requiredCapability=new JSONObject(task.submissionJson).optString("required_capability","");
        if(!requiredCapability.isEmpty()) {
            boolean noteContext = "note_context_bundle".equals(requiredCapability);
            boolean selectionImage = "selection_image_bundle".equals(requiredCapability);
            if(!(noteContext || selectionImage)||
                    connection.transport!=AgentConnectionStore.Transport.BRIDGE||
                    connection.kind==AgentConnectionStore.Kind.BUILTIN_VIDEO||
                    connection.featureMap==null||
                    !Boolean.TRUE.equals(connection.featureMap.get(requiredCapability))||
                    !Boolean.TRUE.equals(connection.featureMap.get("task_bundle"))||
                    !Boolean.TRUE.equals(connection.featureMap.get("run_submission")))
                throw new IllegalStateException(noteContext
                        ? "目标连接不再支持纸面上下文任务包；本次未发送"
                        : "目标连接不再支持选区图片任务包；本次未发送");
        }
        if (connection.kind == AgentConnectionStore.Kind.BUILTIN_VIDEO) {
            if (!VideoTaskClient.isVideoBundle(task) || !connection.capabilities.contains("video_task_submission") ||
                    !connection.capabilities.contains("task_bundle"))
                throw new IllegalStateException("内置视频工作流仅接收已验证的视频任务包");
        } else requireCapability(connection,"run_submission");
        if(connection.kind==AgentConnectionStore.Kind.OPENCLAW)
            throw new IllegalStateException("当前版本尚未实现 OpenClaw 任务适配");
        Map<String,String> headers=new LinkedHashMap<>();
        headers.put("Idempotency-Key",task.clientTaskId);
        AgentHttpTransport.Response response=request("POST",runsRoot(task),connection,
                headers,task.submissionJson.getBytes(StandardCharsets.UTF_8),MAX_JSON,progress);
        if(response.status!=202)throw httpError("提交任务失败",response);
        JSONObject json=new JSONObject(response.utf8());
        String key=task.transport==AgentConnectionStore.Transport.BRIDGE?"task_id":"run_id";
        String remote=required(json,key);
        if(task.transport==AgentConnectionStore.Transport.BRIDGE &&
                !task.instanceId.equals(json.optString("instance_id")))
            throw new IllegalStateException("任务响应来自其他 Agent 实例");
        String conversationId="",parentTaskId="";
        if(task.transport==AgentConnectionStore.Transport.BRIDGE) {
            conversationId=optionalString(json.opt("conversation_id"),512);
            parentTaskId=optionalString(json.opt("parent_task_id"),512);
        }
        AgentTaskStore.Status execution=mapStatus(required(json,"status"));
        List<AgentTaskStore.Artifact> artifacts=parseArtifacts(task,json);
        AgentDelivery.Summary delivery=task.deliveryContractSupported
                ?AgentDelivery.fromServerOrLocal(json.optJSONObject("delivery"),task.expectedOutputs,execution,artifacts)
                :null;
        RemoteStatus accepted=parseAcceptedStatus(task,json,remote,execution,artifacts,delivery,
                conversationId,parentTaskId);
        return new Submission(remote,execution,accepted.conversationId,accepted.parentTaskId,
                artifacts,delivery,accepted);
    }

    RemoteStatus status(AgentTaskStore.Task task,AgentConnectionStore.Config connection)
            throws Exception {
        requireRemote(task,connection); requireCapability(connection,"run_status");
        AgentHttpTransport.Response response=request("GET",runsRoot(task)+"/"+
                AgentConnectionClient.path(task.remoteTaskId),connection,
                Collections.emptyMap(),null,MAX_JSON);
        if(response.status!=200)throw httpError("读取任务状态失败",response);
        JSONObject json=new JSONObject(response.utf8());
        return parseRemoteStatus(task,json);
    }

    RemoteStatus parseRemoteStatus(AgentTaskStore.Task task,JSONObject json) {
        validateRemote(task,json);
        String approvalId="",approvalTitle="",approvalDescription="";
        if(task.transport==AgentConnectionStore.Transport.DIRECT &&
                "waiting_for_approval".equals(json.optString("status",""))) {
            AgentApprovalIdentity.Parsed parsed=AgentApprovalIdentity.parse(json);
            approvalId=parsed.id;approvalTitle=parsed.title;
            approvalDescription=parsed.description;
        } else {
            JSONObject approval=json.optJSONObject("approval");
            if(approval!=null){
                approvalId=approval.optString("approval_id","");
                if(approvalId.length()>256)throw new IllegalStateException("审批请求ID过长");
                approvalTitle=plain(approval.optString("title",approval.optString("tool","需要批准")),160);
                approvalDescription=plain(approval.optString("description",approval.optString("reason",
                        approval.optString("command",""))),1000);
            }
        }
        List<AgentTaskStore.Artifact> artifacts=parseArtifacts(task,json);
        String conversationId="",parentTaskId="",followupReason="电脑助手未提供继续沟通能力信息";
        boolean followupAvailable=false;
        if(task.transport==AgentConnectionStore.Transport.BRIDGE) {
            if(json.has("conversation_id"))conversationId=required(json,"conversation_id");
            if(json.has("parent_task_id"))parentTaskId=json.optString("parent_task_id");
            validateLineage(task,task.remoteTaskId,conversationId,parentTaskId);
            boolean completeFollowupMetadata=json.has("conversation_id")&&json.has("parent_task_id")&&
                    json.has("followup_available")&&json.opt("followup_available") instanceof Boolean&&
                    json.has("followup_reason")&&json.opt("followup_reason") instanceof String;
            if(completeFollowupMetadata) {
                followupAvailable=json.optBoolean("followup_available",false);
                followupReason=plain(json.optString("followup_reason",""),1000);
                if(followupAvailable && (conversationId.isEmpty() || mapStatus(required(json,"status"))!=AgentTaskStore.Status.COMPLETED)) {
                    followupAvailable=false;followupReason="电脑助手返回的追问资格与任务状态不匹配";
                }
            }
        } else followupReason="Hermes 直连暂不支持继续沟通";
        String rawStatus=required(json,"status");
        String stopDelivery="";
        if(task.transport==AgentConnectionStore.Transport.BRIDGE && json.has("stop_delivery")) {
            stopDelivery=required(json,"stop_delivery");
            if(!java.util.Arrays.asList("queued","sending","unknown","confirmed","rejected",
                    "not_sent","superseded").contains(stopDelivery))
                throw new IllegalStateException("Bridge returned invalid stop delivery state");
        }
        String error=plain(json.optString("error",""),4000);
        if(task.transport==AgentConnectionStore.Transport.DIRECT && "unknown".equals(rawStatus)) {
            rawStatus="running";error="任务结果尚未确认，请刷新状态；不要重新提交。";
        } else if(task.transport==AgentConnectionStore.Transport.DIRECT && "queued".equals(rawStatus)) {
            rawStatus="running";error="任务正在排队，尚不代表已开始执行。";
        }
        if(task.transport==AgentConnectionStore.Transport.DIRECT &&
                "waiting_for_approval".equals(required(json,"status"))) {
            AgentApprovalIdentity.Parsed parsed=AgentApprovalIdentity.parse(json);
            if(!parsed.message.isEmpty())error=parsed.message;
        }
        AgentTaskStore.Status executionStatus=mapStatus(rawStatus);
        AgentDelivery.Summary delivery=null;
        if(task.deliveryContractSupported) {
            delivery=AgentDelivery.fromServerOrLocal(json.optJSONObject("delivery"),
                    task.expectedOutputs,executionStatus,artifacts);
        }
        return new RemoteStatus(executionStatus,
                output(json.opt("output")),error,
                approvalId,approvalTitle,approvalDescription,artifacts,conversationId,parentTaskId,
                followupAvailable,followupReason,stopDelivery,delivery);
    }

    /** Parses additive POST response fields without making a valid task receipt disappear. */
    private RemoteStatus parseAcceptedStatus(AgentTaskStore.Task task,JSONObject json,String remote,
                                             AgentTaskStore.Status execution,
                                             List<AgentTaskStore.Artifact> artifacts,
                                             AgentDelivery.Summary delivery,
                                             String responseConversation,String responseParent) {
        String conversation="",parent="",followupReason="电脑助手未提供继续沟通能力信息";
        boolean followupAvailable=false;
        if(task.transport==AgentConnectionStore.Transport.BRIDGE) {
            Object rawConversation=json.opt("conversation_id"),rawParent=json.opt("parent_task_id");
            boolean hasConversationString=rawConversation instanceof String;
            boolean hasParentString=rawParent instanceof String;
            boolean lineageValid=hasConversationString&&hasParentString;
            if(!task.parentTaskId.isEmpty()) {
                // An absent/empty/malformed optional lineage field may be recovered from
                // the immutable local parent binding. Explicit conflicting IDs still fail.
                if((hasParentString&&!responseParent.isEmpty()&&!task.parentTaskId.equals(responseParent))||
                        (hasConversationString&&!responseConversation.isEmpty()&&
                                !task.conversationId.equals(responseConversation)))
                    throw new IllegalStateException("追问响应父任务ID不匹配");
                if(!hasParentString||responseParent.isEmpty()||!hasConversationString||responseConversation.isEmpty()) {
                    lineageValid=false;parent=task.parentTaskId;conversation=task.conversationId;
                } else {
                    validateLineage(task,remote,responseConversation,responseParent);
                    parent=responseParent;conversation=responseConversation;
                }
            } else {
                if((hasParentString&&!responseParent.isEmpty())||
                        (hasConversationString&&!responseConversation.isEmpty()&&!remote.equals(responseConversation)))
                    throw new IllegalStateException("任务响应会话ID不匹配");
                if(!hasParentString||!hasConversationString)lineageValid=false;
                if(lineageValid) {
                    validateLineage(task,remote,responseConversation,responseParent);
                    parent=responseParent;conversation=responseConversation;
                }
            }
            Object rawAvailable=json.opt("followup_available");
            Object rawReason=json.opt("followup_reason");
            boolean complete=json.has("conversation_id")&&json.has("parent_task_id")&&
                    hasConversationString&&hasParentString&&
                    rawAvailable instanceof Boolean&&rawReason instanceof String;
            if(lineageValid&&complete) {
                followupAvailable=(Boolean)rawAvailable;
                followupReason=plain((String)rawReason,1000);
                if(followupAvailable&&(conversation.isEmpty()||execution!=AgentTaskStore.Status.COMPLETED)) {
                    followupAvailable=false;followupReason="电脑助手返回的继续沟通信息不匹配";
                }
            } else followupReason="暂时无法确认是否可以继续沟通";
        } else followupReason="Hermes 直连暂不支持继续沟通";

        String approvalId="",approvalTitle="",approvalDescription="";
        if(execution==AgentTaskStore.Status.WAITING_FOR_APPROVAL) {
            try {
                if(task.transport==AgentConnectionStore.Transport.DIRECT) {
                    AgentApprovalIdentity.Parsed parsed=AgentApprovalIdentity.parse(json);
                    approvalId=parsed.id;approvalTitle=parsed.title;approvalDescription=parsed.description;
                } else {
                    JSONObject approval=json.optJSONObject("approval");
                    if(approval!=null) {
                        approvalId=optionalString(approval.opt("approval_id"),256);
                        approvalTitle=plain(optionalString(approval.opt("title"),160),160);
                        approvalDescription=plain(optionalString(approval.opt("description"),1000),1000);
                    }
                }
            } catch(Exception malformedOptionalApproval) {
                approvalId="";approvalTitle="";approvalDescription="";
            }
        }
        String error=optionalString(json.opt("error"),4000);
        if(task.transport==AgentConnectionStore.Transport.DIRECT&&execution==AgentTaskStore.Status.WAITING_FOR_APPROVAL&&
                error.isEmpty())error="电脑端需要审批";
        String stopDelivery=optionalString(json.opt("stop_delivery"),32);
        if(!java.util.Arrays.asList("queued","sending","unknown","confirmed","rejected",
                "not_sent","superseded").contains(stopDelivery))stopDelivery="";
        return new RemoteStatus(execution,output(json.opt("output")),error,approvalId,approvalTitle,
                approvalDescription,artifacts,conversation,parent,followupAvailable,followupReason,
                stopDelivery,delivery);
    }

    RemoteStatus stop(AgentTaskStore.Task task,AgentConnectionStore.Config connection)throws Exception{
        requireRemote(task,connection);requireCapability(connection,"run_stop");
        Map<String,String> headers=new LinkedHashMap<>();
        if(task.transport==AgentConnectionStore.Transport.BRIDGE)headers.put("X-PadNote-Control-Receipt","1");
        AgentHttpTransport.Response r=request("POST",runsRoot(task)+"/"+AgentConnectionClient.path(task.remoteTaskId)+"/stop",
                connection,headers,"{}".getBytes(StandardCharsets.UTF_8),MAX_JSON);
        if(r.status<200||r.status>=300)throw httpError("停止任务失败",r);
        JSONObject json=new JSONObject(r.utf8());
        if(task.transport==AgentConnectionStore.Transport.BRIDGE)return parseRemoteStatus(task,json);
        validateRemote(task,json);
        return new RemoteStatus(AgentTaskStore.Status.STOPPING,"","","","","",
                Collections.emptyList());
    }

    RemoteStatus approve(AgentTaskStore.Task task,AgentConnectionStore.Config connection,String decision)throws Exception{
        requireRemote(task,connection);requireCapability(connection,"run_approval_response");
        if(task.approvalId.isEmpty())throw new IllegalStateException("当前任务没有可绑定的审批请求");
        if(!"once".equals(decision)&&!"deny".equals(decision))throw new IllegalArgumentException("审批只支持 once 或 deny");
        JSONObject body=task.transport==AgentConnectionStore.Transport.BRIDGE
                ?new JSONObject().put("approval_id",task.approvalId).put("decision",decision)
                :AgentApprovalIdentity.requestBody(task.approvalId,decision);
        Map<String,String> headers=new LinkedHashMap<>();
        if(task.transport==AgentConnectionStore.Transport.BRIDGE)headers.put("X-PadNote-Control-Receipt","1");
        AgentHttpTransport.Response r=request("POST",runsRoot(task)+"/"+AgentConnectionClient.path(task.remoteTaskId)+"/approval",
                connection,headers,body.toString().getBytes(StandardCharsets.UTF_8),MAX_JSON);
        if(r.status<200||r.status>=300)throw httpError("提交审批失败",r);
        JSONObject json=new JSONObject(r.utf8());
        if(task.transport==AgentConnectionStore.Transport.BRIDGE)return parseRemoteStatus(task,json);
        validateRemote(task,json);
        return new RemoteStatus(AgentTaskStore.Status.RUNNING,"","","","","",
                Collections.emptyList());
    }

    URL artifactUrl(AgentTaskStore.Task task,String artifactId)throws Exception{
        if(task.transport!=AgentConnectionStore.Transport.BRIDGE)throw new IllegalStateException("直连任务没有 Bridge 产物接口");
        return new URL(runsRoot(task)+"/"+AgentConnectionClient.path(task.remoteTaskId)+
                "/artifacts/"+AgentConnectionClient.path(artifactId));
    }

    private static List<AgentTaskStore.Artifact> parseArtifacts(AgentTaskStore.Task task,JSONObject json){
        List<AgentTaskStore.Artifact> artifacts=new ArrayList<>();
        JSONArray values=json.optJSONArray("artifacts");
        if(values!=null&&task.transport==AgentConnectionStore.Transport.BRIDGE){
            for(int i=0;i<values.length();i++){JSONObject a=values.optJSONObject(i);if(a==null)continue;
                Object rawId=a.opt("id"),rawName=a.opt("name"),rawMime=a.opt("media_type");
                Object rawSize=a.opt("size_bytes"),rawSha=a.opt("sha256");
                if(!(rawId instanceof String)||!(rawName instanceof String)||!(rawMime instanceof String)||
                        !(rawSize instanceof Byte||rawSize instanceof Short||rawSize instanceof Integer||rawSize instanceof Long)||
                        !(rawSha instanceof String))continue;
                String id=(String)rawId;long size=((Number)rawSize).longValue();String sha=(String)rawSha;
                if(!id.isEmpty()&&size>0&&size<=100L*1024*1024&&sha.matches("[a-fA-F0-9]{64}"))
                    artifacts.add(new AgentTaskStore.Artifact(id,plain((String)rawName,256),
                            (String)rawMime,size,sha.toLowerCase()));
            }
        }
        return artifacts;
    }

    private AgentHttpTransport.Response request(String method,String url,AgentConnectionStore.Config connection,
                                                 Map<String,String> headers,byte[] body,int max)throws Exception{
        return request(method,url,connection,headers,body,max,null);
    }
    private AgentHttpTransport.Response request(String method,String url,AgentConnectionStore.Config connection,
                                                 Map<String,String> headers,byte[] body,int max,
                                                 AgentHttpTransport.Progress progress)throws Exception{
        AgentHttpTransport.Response response=http.execute(new AgentHttpTransport.Request(method,
                new URL(url),connection.token,headers,body,max,connection.certSha256,progress,90000));AgentConnectionClient.rejectRedirect(response);return response;
    }
    private static String runsRoot(AgentTaskStore.Task task)throws Exception{
        String root=task.origin; if(task.transport==AgentConnectionStore.Transport.BRIDGE)
            return root+"/padnote/v1/agents/"+AgentConnectionClient.path(task.instanceId)+"/runs";
        if(root.endsWith("/v1/capabilities"))root=root.substring(0,root.length()-"/capabilities".length());
        return root.endsWith("/v1")?root+"/runs":root+"/v1/runs";
    }
    private static void requireIdentity(AgentTaskStore.Task task,AgentConnectionStore.Config c){
        if(!task.matches(c))throw new IllegalStateException("任务绑定的连接身份已变更，请新建任务后重新确认");
        if(c.token.isEmpty())throw new IllegalStateException("连接令牌不可用");
    }
    private static void requireRemote(AgentTaskStore.Task task,AgentConnectionStore.Config c){requireIdentity(task,c);if(task.remoteTaskId.isEmpty())throw new IllegalStateException("任务尚未取得远端ID");}
    private static void requireCapability(AgentConnectionStore.Config c,String value){if(!c.capabilities.contains(value))throw new IllegalStateException("Agent 未验证能力："+value);}
    private static void validateRemote(AgentTaskStore.Task task,JSONObject j){String key=task.transport==AgentConnectionStore.Transport.BRIDGE?"task_id":"run_id";if(!task.remoteTaskId.equals(j.optString(key)))throw new IllegalStateException("任务状态ID不匹配");if(task.transport==AgentConnectionStore.Transport.BRIDGE&&!task.instanceId.equals(j.optString("instance_id")))throw new IllegalStateException("任务状态来自其他Agent实例");}
    private static void validateLineage(AgentTaskStore.Task task,String remote,String conversation,String parent) {
        if(task.parentTaskId.isEmpty()) {
            if(!parent.isEmpty())throw new IllegalStateException("任务响应包含不匹配的父任务");
            if(!conversation.isEmpty()&&!remote.equals(conversation))throw new IllegalStateException("任务响应会话ID不匹配");
        } else {
            if(parent.isEmpty()||!task.parentTaskId.equals(parent))throw new IllegalStateException("追问响应父任务ID不匹配");
            if(conversation.isEmpty()||!task.conversationId.equals(conversation))throw new IllegalStateException("追问响应会话ID不匹配");
        }
    }
    private static AgentTaskStore.Status mapStatus(String raw){switch(raw){case"completed":return AgentTaskStore.Status.COMPLETED;case"failed":return AgentTaskStore.Status.FAILED;case"cancelled":case"canceled":return AgentTaskStore.Status.CANCELLED;case"interrupted":return AgentTaskStore.Status.INTERRUPTED;case"waiting_for_approval":return AgentTaskStore.Status.WAITING_FOR_APPROVAL;case"stopping":return AgentTaskStore.Status.STOPPING;case"submitting":return AgentTaskStore.Status.SUBMITTING;case"queued":return AgentTaskStore.Status.QUEUED;case"running":return AgentTaskStore.Status.RUNNING;default:throw new IllegalStateException("Agent响应包含未知任务状态");}}
    private static String output(Object value){if(value==null||value==JSONObject.NULL)return"";return plain(value instanceof String?(String)value:String.valueOf(value),128*1024);}
    private static String optionalString(Object value,int max){return value instanceof String?plain((String)value,max):"";}
    private static String plain(String v,int max){if(v==null)return"";String clean=v.replace('\u0000',' ').trim();return clean.length()>max?clean.substring(0,max):clean;}
    private static String required(JSONObject j,String k){String v=j.optString(k,"");if(v.isEmpty())throw new IllegalStateException("Agent响应缺少 "+k);return v;}
    private static IllegalStateException httpError(String prefix,AgentHttpTransport.Response r){String message="";try{JSONObject e=new JSONObject(r.utf8()).optJSONObject("error");if(e!=null)message=plain(e.optString("message",""),500);}catch(Exception ignored){}return new HttpStatusException(r.status,prefix+"（HTTP "+r.status+"）"+(message.isEmpty()?"":"："+message));}
}
